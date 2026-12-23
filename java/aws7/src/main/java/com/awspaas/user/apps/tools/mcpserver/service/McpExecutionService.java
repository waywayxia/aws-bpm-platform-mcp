package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.audit.McpAuditService;
import com.awspaas.user.apps.tools.mcpserver.handler.McpActionHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.McpHandlerRegistry;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilitySnapshot;
import com.awspaas.user.apps.tools.mcpserver.repository.McpCapabilityRepository;
import com.awspaas.user.apps.tools.mcpserver.security.McpAuthorizationService;

import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

public final class McpExecutionService {

    /**
     * 执行工具的线程池。工具 Handler 是同步实现，用一个独立的守护线程池才能对
     * {@code TIMEOUT_SECONDS} 做真正的截止控制；不设上限，超时后立即 cancel。
     */
    private static final ExecutorService TOOL_POOL = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "mcp-tool");
        thread.setDaemon(true);
        return thread;
    });

    private final McpCapabilityRepository repository;
    private final McpReleaseValidator releaseValidator;
    private final McpHandlerRegistry handlers;
    private final JsonSchemaService schemas;
    private final McpAuthorizationService authorization;
    private final McpAuditService audit;
    private final McpIdempotencyService idempotency;

    public McpExecutionService(
            McpCapabilityRepository repository,
            McpReleaseValidator releaseValidator,
            McpHandlerRegistry handlers,
            JsonSchemaService schemas,
            McpAuthorizationService authorization,
            McpAuditService audit,
            McpIdempotencyService idempotency) {
        this.repository = repository;
        this.releaseValidator = releaseValidator;
        this.handlers = handlers;
        this.schemas = schemas;
        this.authorization = authorization;
        this.audit = audit;
        this.idempotency = idempotency;
    }

    public Map<String, Object> execute(UserContext user, McpExecuteCommand command) {
        long started = System.nanoTime();
        McpIdempotencyService.Handle handle = null;
        String appId = null;
        String decision = "FAILED";
        try {
            authorization.requireAuthenticated(user);
            command.validate();

            McpCapabilitySnapshot snapshot = repository.loadPublishedSnapshot();
            releaseValidator.validate(snapshot);
            McpCapabilityDefinition capability = snapshot.findByActionCode(command.actionCode());
            if (capability == null || !capability.enabled()) {
                throw new McpServiceException("ACTION_NOT_AVAILABLE", "该能力未发布或已停用");
            }
            if (!capability.version().equals(command.version())) {
                throw new McpServiceException("VERSION_MISMATCH", "工具版本已变化，请刷新工具列表");
            }

            Map<String, Object> payload = schemas.parsePayload(command.payload());
            schemas.validate(capability.inputSchema(), payload, "INVALID_ARGUMENT", "输入参数");
            if (command.actionCode().startsWith("app.") && payload.get("appId") instanceof String target) {
                appId = AppLifecycleService.validateId(target);
            }
            authorization.requireToolPermission(user, capability);
            authorization.requireManagementScope(user, command.actionCode(), appId);

            // Diagnostic samples must be fresh and their body must not enter the idempotency BO.
            handle = transientDiagnostic(capability.actionCode(),capability.readOnly())
                    ? McpIdempotencyService.Handle.disabled()
                    : idempotency.begin(user, capability.actionCode(), command.requestId(), command.idempotencyKey());
            Map<String, Object> result;
            if (handle.replay() != null) {
                result = handle.replay();
                if (appId != null && !appId.equals(result.get("appId"))) {
                    throw new McpServiceException("APP_REPLAY_MISMATCH", "历史结果与本次目标应用不一致");
                }
            } else {
                try {
                    McpActionHandler handler = handlers.require(capability.actionCode());
                    result = executeWithTimeout(handler, user, capability, payload);
                } catch (RuntimeException exception) {
                    idempotency.fail(handle, errorCode(exception), elapsed(started));
                    throw exception;
                }
                idempotency.complete(handle, result, elapsed(started));
            }

            schemas.validate(capability.outputSchema(), result, "INVALID_OUTPUT", "输出结果");

            decision = Boolean.FALSE.equals(result.get("verified")) ? "UNVERIFIED" : "SUCCESS";
            audit.success(user, command.requestId(), command.actionCode(), snapshot.version(), elapsed(started));
            return result;
        } catch (McpServiceException exception) {
            decision = "REJECTED";
            audit.rejected(
                    user, command.requestId(), command.actionCode(), exception.errorCode(), elapsed(started));
            throw exception;
        } catch (RuntimeException exception) {
            audit.failure(user, command.requestId(), command.actionCode(), elapsed(started), exception);
            throw new McpServiceException("INTERNAL_ERROR", "MCP 后台执行失败", exception);
        } finally {
            if (command != null && command.actionCode() != null && command.actionCode().startsWith("app.")) {
                audit.management(user, command.requestId(), command.actionCode(), appId, decision,
                        handle != null && handle.replay() != null, elapsed(started));
            }
        }
    }

    /**
     * 按工具定义里的 {@code TIMEOUT_SECONDS} 执行 Handler。超时后请求中断并抛
     * {@code TOOL_TIMEOUT}，避免一个慢工具拖住整个请求线程。
     */
    private static Map<String, Object> executeWithTimeout(
            McpActionHandler handler,
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {
        int seconds = Math.max(1, capability.timeoutSeconds());
        Future<Map<String, Object>> future =
                TOOL_POOL.submit(() -> handler.execute(user, capability, payload));
        try {
            return future.get(seconds, TimeUnit.SECONDS);
        } catch (TimeoutException exception) {
            future.cancel(true);
            throw new McpServiceException(
                    "TOOL_TIMEOUT",
                    "工具 " + capability.actionCode() + " 执行超过 " + seconds + " 秒，已请求取消。执行和事务结果未确认，请先回读状态，勿自动重试");
        } catch (InterruptedException exception) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            throw new McpServiceException("INTERNAL_ERROR", "等待工具结果时被中断，已请求取消。请先核对执行结果", exception);
        } catch (ExecutionException exception) {
            Throwable cause = exception.getCause();
            if (cause instanceof RuntimeException runtime) {
                throw runtime;
            }
            throw new McpServiceException("INTERNAL_ERROR", "工具执行失败", cause);
        }
    }

    static boolean transientDiagnostic(String action,boolean readOnly) {
        return readOnly && java.util.Set.of("form.runtime.get","form.grid.list","dw.query","diagnostic.log.files","diagnostic.log.tail","diagnostic.thread.snapshot","diagnostic.transaction.snapshot","diagnostic.process.snapshot","diagnostic.txguard.rules","diagnostic.txguard.errors").contains(action);
    }

    private static String errorCode(RuntimeException exception) {
        if (exception instanceof McpServiceException serviceException) {
            return serviceException.errorCode();
        }
        return "INTERNAL_ERROR";
    }

    private static long elapsed(long started) {
        return (System.nanoTime() - started) / 1_000_000L;
    }

    public record McpExecuteCommand(
            String actionCode,
            String version,
            String requestId,
            String idempotencyKey,
            String payload) {

        void validate() {
            require(actionCode, "actionCode");
            require(version, "version");
            require(requestId, "requestId");
            require(idempotencyKey, "idempotencyKey");
            if (requestId.length() > 128 || idempotencyKey.length() > 128) {
                throw new McpServiceException("INVALID_ARGUMENT", "请求标识超过长度限制");
            }
        }

        private static void require(String value, String field) {
            if (value == null || value.isBlank()) {
                throw new McpServiceException("INVALID_ARGUMENT", field + " 不能为空");
            }
        }
    }
}
