package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.config.ModelBoFields;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.ModelSnapshotService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 列出可建模对象。
 *
 * <p>只返回模型标识与元数据，不返回完整内容。内容读取请使用 {@code model.discover}。
 */
public final class ModelListHandler implements McpActionHandler {

    public static final String ACTION_CODE = "model.list";

    private static final ModelSnapshotService SNAPSHOTS = new ModelSnapshotService();

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {
        String modelType = text(payload.get("modelType"));
        if("DW".equalsIgnoreCase(modelType))com.awspaas.user.apps.tools.mcpserver.service.Dw7DesignService.requireAdmin(user);
        String appId = text(payload.get("appId"));

        List<Map<String, Object>> models = new ArrayList<>();
        if (modelType.isEmpty()) {
            models.addAll(SNAPSHOTS.list(ModelBoFields.TYPE_BO, appId));
            models.addAll(SNAPSHOTS.list(ModelBoFields.TYPE_FORM, appId));
            models.addAll(SNAPSHOTS.list(ModelBoFields.TYPE_PROCESS, appId));
            if(com.actionsoft.sdk.local.SDK.getPermAPI().isSystemAdministrator(user.getUID()))models.addAll(SNAPSHOTS.list(ModelBoFields.TYPE_DW,appId));
        } else {
            models.addAll(SNAPSHOTS.list(modelType, appId));
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("count", models.size());
        result.put("models", models);
        return result;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
