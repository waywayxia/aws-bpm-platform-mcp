package com.awspaas.user.apps.tools.mcpserver.controller;

import com.actionsoft.bpms.commons.mvc.view.ResponseObject;
import com.actionsoft.bpms.server.RequestParams;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.bpms.server.bind.annotation.Controller;
import com.actionsoft.bpms.server.bind.annotation.Mapping;
import com.awspaas.user.apps.tools.mcpserver.McpApplication;
import com.awspaas.user.apps.tools.mcpserver.service.McpConfigSeeder;
import com.awspaas.user.apps.tools.mcpserver.service.McpDefinitionService;
import com.awspaas.user.apps.tools.mcpserver.service.McpExecutionService.McpExecuteCommand;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import com.awspaas.user.apps.tools.mcpserver.service.SidBootstrapService;

import java.util.Map;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 外部 MCP Server 的 AWS cmd 入口。
 *
 * <p>当前部署通过 /r/jd 的普通查询参数调用，因此不需要 action*.xml。
 * 平台从 sid 构造 UserContext，业务代码绝不接受 payload 中的 userId 冒充身份。</p>
 */
@Controller
public class McpController {

    public static final String CAPABILITIES_CMD =
            "com.awspaas.user.apps.tools.mcpserver_capabilities";
    public static final String EXECUTE_CMD =
            "com.awspaas.user.apps.tools.mcpserver_execute";

    private static final Logger LOGGER = Logger.getLogger(McpController.class.getName());

    @Mapping(CAPABILITIES_CMD)
    public String capabilities(UserContext user, RequestParams params) {
        try {
            Map<String, Object> data = McpApplication.capabilities().getCapabilities(user);
            ResponseObject response = ResponseObject.newOkResponse();
            response.setData(data);
            return response.toString();
        } catch (McpServiceException exception) {
            return error(exception);
        } catch (RuntimeException exception) {
            LOGGER.log(Level.SEVERE, "加载 MCP 能力清单失败", exception);
            return error(new McpServiceException(
                    "INTERNAL_ERROR", "加载 MCP 能力清单失败", exception));
        }
    }

    @Mapping(EXECUTE_CMD)
    public String execute(UserContext user, RequestParams params) {
        McpExecuteCommand command = new McpExecuteCommand(
                params.get("actionCode"),
                params.get("version"),
                params.get("requestId"),
                params.get("idempotencyKey"),
                params.get("payload", "{}"));
        try {
            Map<String, Object> data = McpApplication.execution().execute(user, command);
            ResponseObject response = ResponseObject.newOkResponse();
            response.setData(data);
            return response.toString();
        } catch (McpServiceException exception) {
            return error(exception);
        }
    }

    @Mapping(McpConfigSeeder.CMD)
    public String seedModelingTools(UserContext user, RequestParams params) {
        try {
            ResponseObject response = ResponseObject.newOkResponse();
            response.setData(McpConfigSeeder.run(
                user, params.get("confirm"), params.get("before"), params.get("createdBy")));
            return response.toString();
        } catch (McpServiceException exception) {
            return error(exception);
        } catch (RuntimeException exception) {
            LOGGER.log(Level.SEVERE, "MCP 配置操作失败", exception);
            return error(new McpServiceException(
                    "INTERNAL_ERROR", "MCP 配置操作失败", exception));
        }
    }

    /** 工具定义与发布版本的运维入口；外部模型不可调用。 */
    @Mapping(McpDefinitionService.CMD)
    public String manageDefinition(UserContext user, RequestParams params) {
        try {
            ResponseObject response = ResponseObject.newOkResponse();
            response.setData(McpApplication.definitions().run(user, params));
            return response.toString();
        } catch (McpServiceException exception) {
            return error(exception);
        } catch (RuntimeException exception) {
            LOGGER.log(Level.SEVERE, "MCP 工具定义操作失败", exception);
            return error(new McpServiceException(
                    "INTERNAL_ERROR", "MCP 工具定义操作失败", exception));
        }
    }

    /**
     * 无会话 SID 引导入口。MCP Server 用共享密钥换一个后台短时 SID。
     *
     * <p>{@code session = false} 是平台官方支持的匿名入口，风险高于普通 cmd：
     * 必须同时具备 HMAC、时间戳、Nonce、IP 白名单、限流和固定服务账号，
     * 且请求里不接受 uid。默认关闭，见 {@code SidBootstrapService}。
     */
    @Mapping(
            value = SidBootstrapService.CMD,
            session = false,
            noSessionEvaluate = "HMAC-SHA256、时间戳、Nonce、IP 白名单、限流、固定服务账号和审计",
            noSessionReason = "MCP Server 后台没有浏览器 Session")
    public String bootstrapSid(
            String payload,
            String mcpTimestamp,
            String mcpNonce,
            String mcpSignature,
            String clientIp) {
        try {
            ResponseObject response = ResponseObject.newOkResponse();
            response.setData(McpApplication.sidBootstrap().handle(
                    payload, mcpTimestamp, mcpNonce, mcpSignature, clientIp));
            return response.toString();
        } catch (McpServiceException exception) {
            return error(exception);
        } catch (RuntimeException exception) {
            LOGGER.log(Level.SEVERE, "SID 引导失败", exception);
            return error(new McpServiceException(
                    "INTERNAL_ERROR", "SID 引导失败", exception));
        }
    }

    /** 配置 SID 引导参数；必须由管理员会话调用。 */
    @Mapping(SidBootstrapService.CONFIGURE_CMD)
    public String configureSidBootstrap(UserContext user, RequestParams params) {
        try {
            ResponseObject response = ResponseObject.newOkResponse();
            response.setData(McpApplication.sidBootstrap().configure(user, params.asMap()));
            return response.toString();
        } catch (McpServiceException exception) {
            return error(exception);
        } catch (RuntimeException exception) {
            LOGGER.log(Level.SEVERE, "配置 SID 引导失败", exception);
            return error(new McpServiceException(
                    "INTERNAL_ERROR", "配置 SID 引导失败", exception));
        }
    }

    /** Administrator-only environment readback; never returns properties, secrets or session IDs. */
    @Mapping("com.awspaas.user.apps.tools.mcpserver_environment")
    public String environment(UserContext user) {
        if(!com.actionsoft.sdk.local.SDK.getPermAPI().isSystemAdministrator(user.getUID()))return error(new McpServiceException("FORBIDDEN","环境核对需要管理员会话"));
        java.util.Map<String,Object> data=new java.util.LinkedHashMap<>();
        data.put("sdkVersion",com.actionsoft.sdk.local.SDK.getVersion());
        data.put("platformVersion",com.actionsoft.bpms.server.conf.server.AWSServerConf.getVersion());
        data.put("javaVersion",System.getProperty("java.version"));
        data.put("javaHome",System.getProperty("java.home"));
        data.put("appPath",com.actionsoft.sdk.local.SDK.getAppAPI().getAppContext("com.awspaas.user.apps.tools.mcpserver").getPath());
        data.put("sessionUser",user.getUID());
        ResponseObject response=ResponseObject.newOkResponse();response.setData(data);return response.toString();
    }

    private String error(McpServiceException exception) {
        return ResponseObject.newErrResponse(exception.getMessage())
                .errorCode(exception.errorCode())
                .toString();
    }
}
