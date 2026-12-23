package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.ModelApplyService;
import com.awspaas.user.apps.tools.mcpserver.service.ModelSnapshotService;
import com.awspaas.user.apps.tools.mcpserver.service.PlatformCmdClient;

import java.util.Map;

/**
 * 应用建模计划。
 *
 * <p>按 {@code planId} 读取计划，把最小入参展开成设计器载荷，通过设计器命令写入平台
 * 并回读校验。支持 FORM（可同时建 BO）与 BO。写入需要调用方会话，因此本工具不能匿名调用。
 */
public final class ModelApplyHandler implements McpActionHandler {

    public static final String ACTION_CODE = "model.apply";

    private static final ModelApplyService APPLY =
            new ModelApplyService(new ModelSnapshotService(), new PlatformCmdClient());

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {
        return APPLY.apply(user, payload);
    }
}
