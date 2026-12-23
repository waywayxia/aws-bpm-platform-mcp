package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.ModelDiffService;
import com.awspaas.user.apps.tools.mcpserver.service.ModelPlanService;
import com.awspaas.user.apps.tools.mcpserver.service.ModelSnapshotService;

import java.util.Map;

/**
 * 生成建模计划。
 *
 * <p>计划保存到 {@code BO_EU_MCP_MODEL_PLAN}，状态为 {@code PLANNED}。本工具不写入
 * 任何 BO/表单/流程模型。
 */
public final class ModelPlanHandler implements McpActionHandler {

    public static final String ACTION_CODE = "model.plan";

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
        return PLANS.createPlan(user, payload);
    }
}
