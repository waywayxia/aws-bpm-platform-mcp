package com.awspaas.user.apps.tools.mcpserver.security;

import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import java.util.Arrays;

/** A dedicated account can only lose rights here. Never grants a role or issues a session. */
public record AppManagementPolicy(String serviceUid, String actions, String targets) {
    public static AppManagementPolicy configured() {
        return new AppManagementPolicy(System.getenv("MCP_APP_SERVICE_UID"),
                System.getenv("MCP_APP_SERVICE_ACTIONS"), System.getenv("MCP_APP_SERVICE_TARGETS"));
    }

    public void check(String uid, String action, String appId, boolean administrator) {
        boolean management = action.startsWith("app.");
        if (management && !administrator) {
            throw new McpServiceException("FORBIDDEN", "应用管理需要平台系统管理员权限");
        }
        if (serviceUid == null && actions == null && targets == null) return;
        if (serviceUid == null || serviceUid.isBlank() || serviceUid.contains(",") || serviceUid.contains("*")
                || !serviceUid.equals(serviceUid.strip())) {
            if (management) throw new McpServiceException("APP_POLICY_INVALID", "请核对独立应用管理服务账号配置");
            return;
        }
        if (!serviceUid.equalsIgnoreCase(uid)) return;
        if (!management || !includes(actions, action) || !includes(targets, appId)) {
            throw new McpServiceException("APP_SCOPE_DENIED", "操作超出该服务账号的应用管理范围");
        }
    }

    private static boolean includes(String list, String value) {
        return list != null && value != null && !value.isBlank() && !value.contains("*")
                && Arrays.stream(list.split(",")).map(String::strip).anyMatch(value::equals);
    }
}
