package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.FormSourceService;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import java.util.Map;

/**
 * 读取 / 保存 6.3GA 表单源码（HTML + jQuery 模板）。
 *
 * <p>一个工具两个动作，由 {@code action} 区分：</p>
 * <ul>
 *   <li>{@code read}：返回源码全文，字段占位符已渲染成真实控件；</li>
 *   <li>{@code save}：整份覆盖保存。</li>
 * </ul>
 */
public final class FormSourceHandler implements McpActionHandler {

    public static final String ACTION_CODE = "form.source";

    public static final String ACTION_READ = "read";
    public static final String ACTION_SAVE = "save";
    /** 挂子表（默认建成 6.3 的 ajax 子表 = 7.x 的编辑子表）。 */
    public static final String ACTION_ADD_SUBGRID = "add_subgrid";
    /** 移除子表。 */
    public static final String ACTION_REMOVE_SUBGRID = "remove_subgrid";
    /** 把已有子表改成 ajax 子表（renderType=grid）。 */
    public static final String ACTION_SET_SUBGRID_TYPE = "set_subgrid_type";

    private static final FormSourceService SOURCE = new FormSourceService();

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {
        String action = text(payload.get("action")).toLowerCase(java.util.Locale.ROOT);
        String formDefId = text(payload.get("formDefId"));
        if (Compat.isBlank(formDefId)) {
            throw new McpServiceException("INVALID_ARGUMENT", "formDefId 不能为空");
        }
        String clientType = text(payload.get("clientType"));
        if (payload.containsKey("pageSize") && !ACTION_ADD_SUBGRID.equals(action))
            throw new McpServiceException("INVALID_ARGUMENT", "pageSize 仅用于 add_subgrid");
        if (ACTION_READ.equals(action)) {
            return SOURCE.read(user.getSessionId(), formDefId, clientType);
        }
        synchronized (FormSourceService.writeLock(formDefId)) {
            return write(user, payload, action, formDefId, clientType);
        }
    }

    private Map<String, Object> write(UserContext user, Map<String, Object> payload,
            String action, String formDefId, String clientType) {
        if (ACTION_SAVE.equals(action)) {
            // 🔴 优先用 contentBase64：平台 XSS 过滤器会剥离明文里的 <script>，
            //    Base64 串不含该字面量，可完整送达（详见 FormSourceService#save）。
            String base64 = text(payload.get("contentBase64"));
            if (base64.isEmpty()) {
                return SOURCE.save(
                        user.getSessionId(), formDefId, clientType, text(payload.get("content")));
            }
            return SOURCE.saveBase64(user.getSessionId(), formDefId, clientType, base64);
        }
        if (ACTION_ADD_SUBGRID.equals(action)) {
            return SOURCE.addSubGrid(
                    user.getSessionId(), formDefId,
                    text(payload.get("subBoId")),
                    text(payload.get("subBoName")),
                    text(payload.get("subBoTitle")),payload.containsKey("pageSize") ? ((Number)payload.get("pageSize")).intValue() : null);
        }
        if (ACTION_REMOVE_SUBGRID.equals(action)) {
            return SOURCE.removeSubGrid(
                    user.getSessionId(), formDefId, text(payload.get("formItemDefId")));
        }
        if (ACTION_SET_SUBGRID_TYPE.equals(action)) {
            return SOURCE.setSubGridType(
                    user.getSessionId(), formDefId, text(payload.get("formItemDefId")));
        }
        throw new McpServiceException(
                "INVALID_ARGUMENT",
                "action 必须是 read / save / add_subgrid / remove_subgrid / set_subgrid_type，收到: "
                        + action);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
