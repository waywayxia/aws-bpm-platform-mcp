package com.awspaas.user.apps.tools.mcpserver.security;

import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

/** 工具级授权。Handler 内仍必须执行记录级权限校验。 */
public final class McpAuthorizationService {

    public void requireAuthenticated(UserContext user) {
        if (user == null || user.getUID() == null || user.getUID().isBlank()) {
            throw new McpServiceException("UNAUTHENTICATED", "BPM 会话无效或已过期");
        }
    }

    public void requireManagementScope(UserContext user, String action, String appId) {
        boolean admin = action.startsWith("app.") && SDK.getPermAPI().isSystemAdministrator(user.getUID());
        AppManagementPolicy.configured().check(user.getUID(), action, appId, admin);
    }

    public void requireToolPermission(UserContext user, McpCapabilityDefinition capability) {
        requireAuthenticated(user);
        String permissionCode = capability.permissionCode();
        if (permissionCode == null || permissionCode.isBlank()) {
            return;
        }
        if (!SDK.getPermAPI().havingUserInPermission(user.getUID(), permissionCode)) {
            throw new McpServiceException("FORBIDDEN", "当前用户无权调用该 MCP 工具");
        }
    }
}
