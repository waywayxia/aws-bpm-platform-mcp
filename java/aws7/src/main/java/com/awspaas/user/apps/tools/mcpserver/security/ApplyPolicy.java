package com.awspaas.user.apps.tools.mcpserver.security;

/**
 * apply 的应用白名单。
 *
 * <p>配置来自系统属性 {@code mcp.apply.allowedApps} 或环境变量
 * {@code MCP_APPLY_ALLOWED_APPS}，逗号分隔；{@code *} 表示全部允许。
 * 未配置时保持兼容行为（允许全部），生产环境应显式配置。
 */
public final class ApplyPolicy {

    private ApplyPolicy() {
    }

    public static boolean isAppAllowed(String appId) {
        String configured = System.getProperty("mcp.apply.allowedApps");
        if (configured == null || configured.trim().isEmpty()) {
            configured = System.getenv("MCP_APPLY_ALLOWED_APPS");
        }
        return matches(configured, appId);
    }

    /** 纯函数，便于单测。 */
    static boolean matches(String configured, String appId) {
        if (configured == null || configured.trim().isEmpty()) {
            return true;
        }
        if (appId == null || appId.trim().isEmpty()) {
            return false;
        }
        for (String part : configured.split(",")) {
            String value = part.trim();
            if (value.isEmpty()) {
                continue;
            }
            if ("*".equals(value) || value.equals(appId.trim())) {
                return true;
            }
        }
        return false;
    }
}
