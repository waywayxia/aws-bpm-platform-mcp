package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.ModelDiffService;
import com.awspaas.user.apps.tools.mcpserver.service.ModelPlanService;
import com.awspaas.user.apps.tools.mcpserver.service.ModelSnapshotService;

import java.util.Map;

/**
 * 校验建模计划。
 *
 * <p>重新读取基线并与计划中的摘要比对。基线已变时状态置为 {@code STALE_BASELINE}，
 * 目标内容不合法时置为 {@code FAILED}，否则置为 {@code VALIDATED}。
 */
public final class ModelValidateHandler implements McpActionHandler {

    public static final String ACTION_CODE = "model.validate";

    private static final ModelPlanService PLANS =
            new ModelPlanService(new ModelSnapshotService(), new ModelDiffService());

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {
        return PLANS.validatePlan(user, payload);
    }
}
