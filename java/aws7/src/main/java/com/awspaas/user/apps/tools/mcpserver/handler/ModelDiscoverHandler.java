package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;
import com.awspaas.user.apps.tools.mcpserver.service.ModelSnapshotService;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 读取一个模型的完整快照。
 *
 * <p>流程返回设计器 {@code define}（画布 JSON）——它与
 * {@code CONSOLE_M_PROCESS_DESIGNER_SAVE} 接受的写入表示一致，因此可直接作为
 * {@code model.plan} 的基线。BO 与表单返回平台对象逐属性派生的 JSON（平台没有
 * 为它们提供原生 XML 出口）。
 */
public final class ModelDiscoverHandler implements McpActionHandler {

    public static final String ACTION_CODE = "model.discover";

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
        String modelId = text(payload.get("modelId"));
        // 流程 define 需会话（设计器命令走 HTTP）；BO/FORM 忽略该参数。
        ModelSnapshot snapshot = SNAPSHOTS.discover(modelType, modelId, user.getSessionId());

        Map<String, Object> result = new LinkedHashMap<>(snapshot.toWireValue());
        result.put("contentFormatNote", note(snapshot.format()));
        return result;
    }

    private static String note(String format) {
        if (ModelSnapshotService.FORMAT_PROCESS_DEFINE.equals(format)) {
            return "设计器 define（画布 JSON），与 CONSOLE_M_PROCESS_DESIGNER_SAVE 的写入表示一致";
        }
        if (ModelSnapshotService.FORMAT_BO.equals(format)) {
            return "平台没有 BO 原生 XML 出口，此处为 BOModel 逐属性派生的 JSON";
        }
        if (ModelSnapshotService.FORMAT_FORM.equals(format)) {
            return "平台没有表单原生 XML 出口，此处为 FormModel 逐属性派生的 JSON";
        }
        if("platform-dw-view-json".equals(format))return "7数据视图缓存及JSON配置快照，modelId为子视图ID";
        return "未知格式";
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
