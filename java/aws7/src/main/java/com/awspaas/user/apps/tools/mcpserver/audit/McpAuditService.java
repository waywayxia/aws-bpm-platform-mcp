package com.awspaas.user.apps.tools.mcpserver.audit;

import com.actionsoft.bpms.server.UserContext;

import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 首版结构化审计入口。当前写服务端日志；建立审计 BO 后只替换此实现。
 * 不记录 SID、payload、完整响应或密钥。
 */
public final class McpAuditService {

    private static final Logger LOGGER = Logger.getLogger(McpAuditService.class.getName());

    private static final Logger MANAGEMENT = Logger.getLogger(McpAuditService.class.getName() + ".management");

    public void management(UserContext user, String requestId, String action, String appId,
                           String decision, boolean replay, long durationMs) {
        MANAGEMENT.log("SUCCESS".equals(decision) ? Level.INFO : Level.WARNING, () -> String.format(
                "MCP_APP requestId=%s action=%s appId=%s uid=%s decision=%s replay=%s durationMs=%d",
                field(requestId), field(action), field(appId), field(uid(user)), field(decision), replay, durationMs));
    }

    private static String field(String value) {
        return value != null && value.matches("[a-zA-Z0-9_.@-]{1,200}") ? value : "-";
    }

    public void success(
            UserContext user,
            String requestId,
            String actionCode,
            String releaseVersion,
            long durationMs) {
        LOGGER.log(Level.INFO, () -> String.format(
                "MCP success requestId=%s actionCode=%s release=%s uid=%s durationMs=%d",
                safe(requestId), safe(actionCode), safe(releaseVersion), safe(uid(user)), durationMs));
    }

    public void rejected(
            UserContext user,
            String requestId,
            String actionCode,
            String errorCode,
            long durationMs) {
        LOGGER.log(Level.WARNING, () -> String.format(
                "MCP rejected requestId=%s actionCode=%s uid=%s errorCode=%s durationMs=%d",
                safe(requestId), safe(actionCode), safe(uid(user)), safe(errorCode), durationMs));
    }

    public void failure(
            UserContext user,
            String requestId,
            String actionCode,
            long durationMs,
            Throwable error) {
        if (actionCode != null && actionCode.startsWith("app.")) {
            LOGGER.severe("MCP application failure requestId=" + field(requestId) + " action=" + field(actionCode));
            return;
        }
        LOGGER.log(Level.SEVERE, String.format(
                "MCP failed requestId=%s actionCode=%s uid=%s durationMs=%d",
                safe(requestId), safe(actionCode), safe(uid(user)), durationMs), error);
    }

    private static String uid(UserContext user) {
        return user == null ? "anonymous" : user.getUID();
    }

    private static String safe(String value) {
        if (value == null) {
            return "";
        }
        return value.replaceAll("[\\r\\n\\t]", "_").substring(0, Math.min(value.length(), 128));
    }
}
