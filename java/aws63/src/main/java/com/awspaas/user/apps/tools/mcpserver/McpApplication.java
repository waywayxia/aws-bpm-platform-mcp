package com.awspaas.user.apps.tools.mcpserver;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.awspaas.user.apps.tools.mcpserver.audit.McpAuditService;
import com.awspaas.user.apps.tools.mcpserver.handler.AppLifecycleHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.AttachmentSampleHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.CheckStartPermissionHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.CompleteTaskHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.RecallHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.FormSourceHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.GridDictionaryHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.GetProcessStatusHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.GrantStartPermissionHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.ListMyTasksHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.McpHandlerRegistry;
import com.awspaas.user.apps.tools.mcpserver.handler.ModelApplyHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.ModelDiscoverHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.ModelListHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.ModelPlanHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.ModelValidateHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.OrgBootstrapHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.OrgCreateHandler;
import com.awspaas.user.apps.tools.mcpserver.handler.StartProcessHandler;
import com.awspaas.user.apps.tools.mcpserver.repository.McpCapabilityRepository;
import com.awspaas.user.apps.tools.mcpserver.security.McpAuthorizationService;
import com.awspaas.user.apps.tools.mcpserver.service.JsonSchemaService;
import com.awspaas.user.apps.tools.mcpserver.service.ModelImpact63;
import com.awspaas.user.apps.tools.mcpserver.service.FormDescribe63;
import com.awspaas.user.apps.tools.mcpserver.service.ProcessDescribe63;
import com.awspaas.user.apps.tools.mcpserver.service.ProcessVersions63;
import com.awspaas.user.apps.tools.mcpserver.service.McpCapabilitiesService;
import com.awspaas.user.apps.tools.mcpserver.service.McpDefinitionService;
import com.awspaas.user.apps.tools.mcpserver.service.McpExecutionService;
import com.awspaas.user.apps.tools.mcpserver.service.McpIdempotencyService;
import com.awspaas.user.apps.tools.mcpserver.service.McpReleaseValidator;
import com.awspaas.user.apps.tools.mcpserver.service.SidBootstrapService;

import java.util.List;

/**
 * 简单依赖装配入口。AWS 普通 Controller 不需要 PluginListener 注册。
 */
public final class McpApplication {

    private static final JsonSchemaService SCHEMAS = new JsonSchemaService();
    private static final McpCapabilityRepository REPOSITORY =
            new McpCapabilityRepository(SCHEMAS);
    private static final McpHandlerRegistry HANDLERS = new McpHandlerRegistry(Compat.listOf(
            new AppLifecycleHandler("app.get"),
            new AppLifecycleHandler("app.create"),
            new AppLifecycleHandler("app.restart"),
            new AppLifecycleHandler("app.distribute"),
            new AppLifecycleHandler("app.package.upload"),
            new AppLifecycleHandler("app.install"),
            new AppLifecycleHandler("app.upgrade"),
            new ModelImpact63(),
            new FormDescribe63(),
            new ProcessDescribe63(),
            new ProcessVersions63(false),
            new ProcessVersions63(true),
            new CheckStartPermissionHandler(),
            new GrantStartPermissionHandler(),
            new StartProcessHandler(),
            new CompleteTaskHandler(),
            new com.awspaas.user.apps.tools.mcpserver.service.TaskCollaboration63(),
            new com.awspaas.user.apps.tools.mcpserver.service.TaskClaim63(),
            new RecallHandler(RecallHandler.UNDO),
            new RecallHandler(RecallHandler.REVOKE),
            new ListMyTasksHandler(),
            new GetProcessStatusHandler(),
            new ModelListHandler(),
            new ModelDiscoverHandler(),
            new ModelPlanHandler(),
            new ModelValidateHandler(),
            new ModelApplyHandler(),
            new FormSourceHandler(),
            new GridDictionaryHandler(),
            new AttachmentSampleHandler(),
            new OrgBootstrapHandler(),
            new OrgCreateHandler(OrgCreateHandler.CREATE_DEPARTMENT),
            new OrgCreateHandler(OrgCreateHandler.CREATE_ROLE),
            new OrgCreateHandler(OrgCreateHandler.CREATE_USER)));
    private static final McpReleaseValidator RELEASE_VALIDATOR =
            new McpReleaseValidator(HANDLERS);
    private static final McpAuthorizationService AUTHORIZATION =
            new McpAuthorizationService();
    private static final McpAuditService AUDIT = new McpAuditService();
    private static final McpIdempotencyService IDEMPOTENCY = new McpIdempotencyService();

    private static final McpCapabilitiesService CAPABILITIES = new McpCapabilitiesService(
            REPOSITORY,
            RELEASE_VALIDATOR,
            AUTHORIZATION);

    private static final McpExecutionService EXECUTION = new McpExecutionService(
            REPOSITORY,
            RELEASE_VALIDATOR,
            HANDLERS,
            SCHEMAS,
            AUTHORIZATION,
            AUDIT,
            IDEMPOTENCY);

    private static final McpDefinitionService DEFINITIONS = new McpDefinitionService(
            REPOSITORY,
            RELEASE_VALIDATOR,
            SCHEMAS);

    private static final SidBootstrapService SID_BOOTSTRAP = new SidBootstrapService();

    private McpApplication() {
    }

    public static void invalidateCapabilities() { REPOSITORY.invalidate(); }

    public static McpCapabilitiesService capabilities() {
        return CAPABILITIES;
    }

    public static McpExecutionService execution() {
        return EXECUTION;
    }


    public static McpDefinitionService definitions() {
        return DEFINITIONS;
    }

    public static SidBootstrapService sidBootstrap() {
        return SID_BOOTSTRAP;
    }
}
