package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 诊断用：查询当前用户对某流程是否具备启动权限。
 *
 * <p>存在的意义：{@code createProcessInstance} 在无权限时只回一句
 * 「流程定义[xxx]没有启动权限」，不说是哪个环节判的。本 Handler 把
 * 判定拆开返回，便于定位是「权限没配」还是「会话上下文不完整」。
 */
public final class CheckStartPermissionHandler implements McpActionHandler {

    public static final String ACTION_CODE = "process.start.check";

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {
        String processDefId = text(payload.get("processDefId"));
        if (processDefId.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "缺少 processDefId");
        }
        boolean allowed;
        try {
            allowed = SDK.getPermAPI()
                    .havingStartProcessPermission(user.getUID(), processDefId);
        } catch (Exception e) {
            throw new McpServiceException(
                    "PERM_CHECK_FAILED", "权限查询失败: " + e.getMessage());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("processDefId", processDefId);
        result.put("uid", user.getUID());
        result.put("canStart", allowed);
        // Keep native permission and SDK selection separate. Never infer authorization from version state.
        if (allowed) {
            try {
                String selected=StartProcessHandler.resolve(processDefId);
                result.put("sdkProcessDefId",selected);
                result.put("versionMatched",processDefId.equals(selected));
            } catch (McpServiceException e) {
                result.put("versionMatched",false);
                result.put("versionError",e.errorCode());
            }
        }
        return result;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
