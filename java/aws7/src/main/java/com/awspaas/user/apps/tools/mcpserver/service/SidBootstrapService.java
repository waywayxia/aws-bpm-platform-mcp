package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.commons.session.cache.SessionCache;
import com.actionsoft.bpms.commons.session.model.SessionModel;
import com.actionsoft.bpms.server.SSOUtil;
import com.actionsoft.bpms.server.UserContext;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.security.SidBootstrapGuard;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 无会话的 MCP SID 引导入口。
 *
 * <p>MCP Server 没有浏览器会话，不能长期保存用户 SID。它用共享密钥对请求签名，
 * 换取一个绑定固定服务账号、{@code sessionScope=A} 的短时 SID；SID 不落日志，
 * 用完可调用本服务的 {@code destroy} 立即销毁。
 *
 * <p>配置放在平台进程工作目录下的 {@code conf/mcp-sid-bootstrap.properties}
 * （默认 {@code <AWS_HOME>/bin/conf/}），权限 0600。密钥属于敏感信息，
 * 不写入 App 属性、源码或日志；MCP Server 与平台同机时共享该文件，异地部署时应改用
 * 独立密钥服务。安全边界见 {@code 06-运维排错/反模式红线.md} 的“受控例外”。
 */
public final class SidBootstrapService {

    public static final String CMD =
            "com.awspaas.user.apps.tools.mcpserver_bootstrapSid";
    public static final String CONFIGURE_CMD =
            "com.awspaas.user.apps.tools.mcpserver_configureSidBootstrap";

    /** 配置文件名，相对平台工作目录。 */
    public static final String DEFAULT_CONFIG_PATH = "conf/mcp-sid-bootstrap.properties";

    public static final String KEY_ENABLED = "enabled";
    public static final String KEY_SECRET = "secret";
    public static final String KEY_UID = "uid";
    public static final String KEY_ALLOWED_IPS = "allowedIps";
    public static final String KEY_TTL_SECONDS = "ttlSeconds";
    public static final String KEY_RATE_PER_MINUTE = "ratePerMinute";
    public static final String KEY_WINDOW_SECONDS = "windowSeconds";
    public static final String KEY_ADMIN_UID = "adminUid";

    private static final String DEFAULT_UID = "";
    private static final String DEFAULT_ADMIN_UID = "admin";
    private static final String DEFAULT_ALLOWED_IPS = "127.0.0.1,::1";
    private static final int DEFAULT_TTL_SECONDS = 300;
    private static final int DEFAULT_RATE_PER_MINUTE = 30;
    private static final int DEFAULT_WINDOW_SECONDS = 300;
    private static final int MIN_SECRET_LENGTH = 32;

    private static final Logger LOGGER = Logger.getLogger(SidBootstrapService.class.getName());
    private final SidBootstrapGuard guard = new SidBootstrapGuard();

    /**
     * 处理一次引导请求。payload 只接受 {@code action=mint|destroy}。
     */
    public Map<String, Object> handle(
            String payload,
            String timestamp,
            String nonce,
            String signature,
            String clientIp) {

        // 先验签，再解析不可信 payload。
        Properties properties = loadProperties();
        SidBootstrapGuard.Config config = toConfig(properties);
        guard.verify(CMD, payload, timestamp, nonce, signature, clientIp, config);
        JSONObject request = parse(payload);
        String action = text(request.get("action"), "mint").toLowerCase(Locale.ROOT);
        String ip = SidBootstrapGuard.normalizeIp(clientIp);
        if ("destroy".equals(action)) {
            return destroy(request.getString("targetSid"), config, ip);
        }
        if ("mint".equals(action)) {
            return mint(config, ip);
        }
        throw new McpServiceException(
                "INVALID_ARGUMENT", "action 只支持 mint 或 destroy");
    }

    /**
     * 写入引导配置。必须由后台管理员会话调用，不接受无会话调用。
     *
     * <p>配置文件权限固定为 0600；密钥为空时保留原值。
     */
    public Map<String, Object> configure(UserContext user, Map<String, String> params) {
        if (user == null || user.getUID() == null) {
            throw new McpServiceException("FORBIDDEN", "配置 SID 引导需要管理员会话");
        }
        Properties existing = loadProperties();
        String adminUid = firstNonEmpty(existing.getProperty(KEY_ADMIN_UID), DEFAULT_ADMIN_UID);
        if (!adminUid.equals(user.getUID()) || !com.actionsoft.sdk.local.SDK.getPermAPI().isSystemAdministrator(user.getUID())) {
            throw new McpServiceException(
                    "FORBIDDEN", "只有 " + adminUid + " 可以配置 SID 引导");
        }
        if (!"SET_SID_BOOTSTRAP".equals(text(params.get("confirm"), ""))) {
            throw new McpServiceException(
                    "CONFIRMATION_REQUIRED", "必须传 confirm=SET_SID_BOOTSTRAP");
        }

        String secret = text(params.get("secret"), "");
        if (secret.isEmpty()) {
            secret = text(existing.getProperty(KEY_SECRET), "");
        }
        if (secret.length() < MIN_SECRET_LENGTH) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "secret 至少 " + MIN_SECRET_LENGTH + " 位");
        }
        String uid = firstNonEmpty(text(params.get("uid"), ""), DEFAULT_UID);
        String allowedIps = firstNonEmpty(
                text(params.get("allowedIps"), ""), DEFAULT_ALLOWED_IPS);
        int ttl = boundedInt(params.get("ttlSeconds"), DEFAULT_TTL_SECONDS, 60, 3600);
        int rate = boundedInt(params.get("ratePerMinute"), DEFAULT_RATE_PER_MINUTE, 1, 600);
        int window = boundedInt(params.get("windowSeconds"), DEFAULT_WINDOW_SECONDS, 30, 900);
        boolean enabled = "true".equalsIgnoreCase(text(params.get("enabled"), "false"));
        if (enabled) requireBusinessAccount(uid);

        Properties updated = new Properties();
        updated.setProperty(KEY_ENABLED, Boolean.toString(enabled));
        updated.setProperty(KEY_SECRET, secret);
        updated.setProperty(KEY_UID, uid);
        updated.setProperty(KEY_ALLOWED_IPS, allowedIps);
        updated.setProperty(KEY_TTL_SECONDS, Integer.toString(ttl));
        updated.setProperty(KEY_RATE_PER_MINUTE, Integer.toString(rate));
        updated.setProperty(KEY_WINDOW_SECONDS, Integer.toString(window));
        updated.setProperty(KEY_ADMIN_UID, adminUid);
        Path path = configPath();
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            try (OutputStream out = Files.newOutputStream(path)) {
                updated.store(out, "MCP SID bootstrap config; keep 0600, never commit");
            }
            restrict(path);
        } catch (IOException e) {
            throw new McpServiceException(
                    "INTERNAL_ERROR", "写入 SID 引导配置失败: " + path, e);
        }

        LOGGER.log(Level.INFO, () -> String.format(
                "MCP SID bootstrap configured path=%s enabled=%s uid=%s ips=%s ttl=%d rate=%d by=%s",
                path, enabled, uid, allowedIps, ttl, rate, user.getUID()));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("enabled", enabled);
        result.put("uid", uid);
        result.put("allowedIps", allowedIps);
        result.put("ttlSeconds", ttl);
        result.put("ratePerMinute", rate);
        result.put("windowSeconds", window);
        result.put("configPath", path.toString());
        result.put("secret", "********");
        return result;
    }

    private static void requireBusinessAccount(String uid) {
        if (uid == null || uid.trim().isEmpty() || "admin".equalsIgnoreCase(uid.trim())
                || com.actionsoft.sdk.local.SDK.getPermAPI().isSystemAdministrator(uid)) {
            throw new McpServiceException("FORBIDDEN", "需明确配置独立的普通业务账号");
        }
    }

    private Map<String, Object> mint(SidBootstrapGuard.Config config, String ip) {
        requireBusinessAccount(config.uid());
        String scope = "";
        String sid;
        try {
            // 参数顺序（7.1 GA 反编译确认）：
            // sessionScope, uid, deviceLang, ip, deviceType, sdk, extParams, sessionId
            sid = new SSOUtil().registerClientSessionNoPassword(
                    scope, config.uid(), "cn", ip, "pc", true, null, null);
        } catch (RuntimeException e) {
            throw new McpServiceException(
                    "SID_BOOTSTRAP_FAILED", "生成 SID 失败: " + safeMessage(e), e);
        }
        if (sid == null || sid.isEmpty()) {
            throw new McpServiceException("SID_BOOTSTRAP_FAILED", "平台未返回 SID");
        }

        long expiresAt = System.currentTimeMillis() + config.ttlSeconds() * 1000L;
        SessionModel model = SessionCache.getModel(sid);
        if (model != null) {
            model.setSdk(true);
            model.setCloseTime(expiresAt);
            SessionCache.putModel(model);
        }

        LOGGER.log(Level.INFO, () -> String.format(
                "MCP SID bootstrap minted uid=%s ip=%s ttl=%ds",
                config.uid(), ip, config.ttlSeconds()));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sid", sid);
        result.put("uid", config.uid());
        result.put("scope", scope.isEmpty() ? "default" : scope);
        result.put("ttlSeconds", config.ttlSeconds());
        result.put("expiresAt", Instant.ofEpochMilli(expiresAt).toString());
        return result;
    }

    private Map<String, Object> destroy(
            String targetSid, SidBootstrapGuard.Config config, String ip) {
        String sid = text(targetSid, "");
        if (!sid.matches("[A-Za-z0-9-]{16,64}")) {
            throw new McpServiceException("INVALID_ARGUMENT", "targetSid 格式不合法");
        }
        SessionModel model = SessionCache.getModel(sid);
        if (model != null && !config.uid().equals(model.getUid())) {
            throw new McpServiceException(
                    "FORBIDDEN", "只能销毁本服务账号生成的 SID");
        }
        boolean destroyed;
        try {
            destroyed = new SSOUtil().destroySession(sid);
        } catch (RuntimeException e) {
            throw new McpServiceException(
                    "SID_BOOTSTRAP_FAILED", "销毁 SID 失败: " + safeMessage(e), e);
        }
        SessionCache.removeModel(sid);
        LOGGER.log(Level.INFO, () -> String.format(
                "MCP SID bootstrap destroyed uid=%s ip=%s result=%s",
                config.uid(), ip, destroyed));
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("destroyed", destroyed);
        result.put("uid", config.uid());
        return result;
    }

    private SidBootstrapGuard.Config toConfig(Properties properties) {
        boolean enabled = Boolean.parseBoolean(
                text(properties.getProperty(KEY_ENABLED), "false"));
        String secret = text(properties.getProperty(KEY_SECRET), "");
        String uid = firstNonEmpty(properties.getProperty(KEY_UID), DEFAULT_UID);
        String ips = firstNonEmpty(
                properties.getProperty(KEY_ALLOWED_IPS), DEFAULT_ALLOWED_IPS);
        int ttl = boundedInt(
                properties.getProperty(KEY_TTL_SECONDS), DEFAULT_TTL_SECONDS, 60, 3600);
        int rate = boundedInt(
                properties.getProperty(KEY_RATE_PER_MINUTE), DEFAULT_RATE_PER_MINUTE, 1, 600);
        int window = boundedInt(
                properties.getProperty(KEY_WINDOW_SECONDS), DEFAULT_WINDOW_SECONDS, 30, 900);
        Set<String> allowedIps = SidBootstrapGuard.parseIps(ips);
        return new SidBootstrapGuard.Config(enabled, secret, uid, allowedIps, ttl, rate, window);
    }

    private Properties loadProperties() {
        Properties properties = new Properties();
        Path path = configPath();
        if (!Files.isRegularFile(path)) {
            return properties;
        }
        try (InputStream in = Files.newInputStream(path)) {
            properties.load(in);
        } catch (IOException e) {
            LOGGER.log(Level.WARNING, "读取 SID 引导配置失败: " + path, e);
        }
        return properties;
    }

    /** 允许用系统属性 {@code mcp.sid.bootstrap.config} 覆盖默认路径。 */
    private static Path configPath() {
        String override = System.getProperty("mcp.sid.bootstrap.config");
        if (override == null || override.trim().isEmpty()) {
            override = System.getenv("MCP_SID_BOOTSTRAP_CONFIG");
        }
        if (override == null || override.trim().isEmpty()) {
            return Paths.get(DEFAULT_CONFIG_PATH).toAbsolutePath();
        }
        return Paths.get(override.trim()).toAbsolutePath();
    }

    private static void restrict(Path path) {
        try {
            Files.setPosixFilePermissions(path,
                    PosixFilePermissions.fromString("rw-------"));
        } catch (IOException | UnsupportedOperationException e) {
            LOGGER.log(Level.WARNING, "无法把 SID 引导配置权限设为 0600: " + path, e);
        }
    }

    private static JSONObject parse(String payload) {
        if (payload == null || payload.trim().isEmpty()) {
            return new JSONObject(true);
        }
        try {
            JSONObject object = JSON.parseObject(payload);
            return object == null ? new JSONObject(true) : object;
        } catch (RuntimeException e) {
            throw new McpServiceException("INVALID_ARGUMENT", "payload 不是合法 JSON 对象");
        }
    }

    private static int boundedInt(String value, int fallback, int min, int max) {
        try {
            int parsed = Integer.parseInt(text(value, "").trim());
            return Math.max(min, Math.min(max, parsed));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.trim().isEmpty()) {
                return value.trim();
            }
        }
        return "";
    }

    private static String text(Object value, String fallback) {
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    private static String safeMessage(Throwable error) {
        String message = error.getMessage();
        if (message == null) {
            return error.getClass().getSimpleName();
        }
        return message.length() > 200 ? message.substring(0, 200) : message;
    }
}
