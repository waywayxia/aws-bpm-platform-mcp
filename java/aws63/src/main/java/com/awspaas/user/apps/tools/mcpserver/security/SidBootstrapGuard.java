package com.awspaas.user.apps.tools.mcpserver.security;

import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;

/**
 * 无会话 SID 引导入口的签名、防重放、来源和限流校验。
 *
 * <p>签名原文固定为：
 *
 * <pre>
 * cmd + "\n" + timestampEpochSeconds + "\n" + nonce + "\n" + lowercaseHex(sha256(UTF8(payload)))
 * </pre>
 *
 * <p>签名值为 {@code Base64Url(HMAC-SHA256(sharedKey, canonicalText))}，不带 padding。
 * 本类不记录 SID、payload 或密钥。
 */
public final class SidBootstrapGuard {

    /** 时间戳允许的偏移，默认 300 秒。 */
    public static final int DEFAULT_WINDOW_SECONDS = 300;
    /** Nonce 至少保留 10 分钟，覆盖时间窗的两倍。 */
    private static final long NONCE_TTL_MS = 10 * 60 * 1000L;
    private static final Pattern NONCE = Pattern.compile("[A-Za-z0-9_-]{16,128}");

    private final ConcurrentHashMap<String, Long> nonces = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ConcurrentLinkedDeque<Long>> hits =
            new ConcurrentHashMap<>();

    /**
     * 运行时配置。
     *
     * @param enabled       是否启用；默认 false
     * @param secret        HMAC 共享密钥；为空表示未配置
     * @param uid           固定服务账号，绝不来自请求
     * @param allowedIps    允许的来源 IP，精确匹配
     * @param ttlSeconds    返回给调用方的建议有效期
     * @param ratePerMinute 每个来源 IP 每分钟允许的请求数
     * @param windowSeconds 时间戳允许偏移
     */
    public static final class Config {

        private final boolean enabled;
        private final String secret;
        private final String uid;
        private final Set<String> allowedIps;
        private final int ttlSeconds;
        private final int ratePerMinute;
        private final int windowSeconds;

        public Config(
                boolean enabled,
                String secret,
                String uid,
                Set<String> allowedIps,
                int ttlSeconds,
                int ratePerMinute,
                int windowSeconds) {
            this.enabled = enabled;
            this.secret = secret;
            this.uid = uid;
            this.allowedIps = allowedIps;
            this.ttlSeconds = ttlSeconds;
            this.ratePerMinute = ratePerMinute;
            this.windowSeconds = windowSeconds;
        }

        public boolean enabled() {
            return enabled;
        }

        public String secret() {
            return secret;
        }

        public String uid() {
            return uid;
        }

        public Set<String> allowedIps() {
            return allowedIps;
        }

        public int ttlSeconds() {
            return ttlSeconds;
        }

        public int ratePerMinute() {
            return ratePerMinute;
        }

        public int windowSeconds() {
            return windowSeconds;
        }
    }

    /**
     * 校验一次引导请求。通过时返回，不通过抛 {@link McpServiceException}。
     *
     * @param cmd       固定的 cmd 名，参与签名，防止跨命令重放
     * @param payload   原始 JSON 字符串，参与签名
     * @param timestamp 秒级时间戳
     * @param nonce     16–128 位 URL-safe 随机串
     * @param signature Base64Url(HMAC-SHA256)
     * @param clientIp  调用方声明的来源 IP
     */
    public void verify(
            String cmd,
            String payload,
            String timestamp,
            String nonce,
            String signature,
            String clientIp,
            Config config) {

        if (config == null || !config.enabled()) {
            throw new McpServiceException(
                    "SID_BOOTSTRAP_DISABLED", "SID 引导入口未启用");
        }
        if (blank(config.secret())) {
            throw new McpServiceException(
                    "SID_BOOTSTRAP_NOT_CONFIGURED", "SID 引导密钥未配置");
        }
        if (blank(config.uid())) {
            throw new McpServiceException(
                    "SID_BOOTSTRAP_NOT_CONFIGURED", "SID 引导服务账号未配置");
        }
        if (blank(timestamp) || blank(nonce) || blank(signature)) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "缺少 mcpTimestamp、mcpNonce 或 mcpSignature");
        }
        long epochSeconds;
        try {
            epochSeconds = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            throw new McpServiceException("INVALID_ARGUMENT", "mcpTimestamp 不是秒级整数");
        }
        long now = System.currentTimeMillis() / 1000L;
        int window = config.windowSeconds() > 0
                ? config.windowSeconds() : DEFAULT_WINDOW_SECONDS;
        if (Math.abs(now - epochSeconds) > window) {
            throw new McpServiceException(
                    "SID_BOOTSTRAP_EXPIRED", "请求时间戳超出允许窗口");
        }
        if (!NONCE.matcher(nonce).matches()) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "mcpNonce 必须是 16–128 位 URL-safe 字符串");
        }
        if (!signatureValid(config.secret(), cmd, payload, timestamp, nonce, signature)) {
            throw new McpServiceException(
                    "SID_BOOTSTRAP_BAD_SIGNATURE", "签名校验失败");
        }
        String ip = normalizeIp(clientIp);
        if (!ipAllowed(ip, config.allowedIps())) {
            throw new McpServiceException(
                    "SID_BOOTSTRAP_IP_DENIED", "来源 IP 不在白名单: " + ip);
        }
        checkReplay(nonce);
        checkRate(ip, config.ratePerMinute());
    }

    /** 供测试和调用方生成签名。 */
    public static String sign(
            String secret,
            String cmd,
            String payload,
            String timestamp,
            String nonce) {
        String canonical = cmd + "\n" + timestamp + "\n" + nonce + "\n" + sha256Hex(payload);
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (Exception e) {
            throw new IllegalStateException("无法计算 HMAC-SHA256", e);
        }
    }

    public static String sha256Hex(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(
                    (value == null ? "" : value).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(String.format(Locale.ROOT, "%02x", b));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("无法计算 SHA-256", e);
        }
    }

    private static boolean signatureValid(
            String secret,
            String cmd,
            String payload,
            String timestamp,
            String nonce,
            String signature) {
        String expected = sign(secret, cmd, payload, timestamp, nonce);
        try {
            byte[] left = Base64.getUrlDecoder().decode(expected);
            byte[] right = Base64.getUrlDecoder().decode(signature.trim());
            return MessageDigest.isEqual(left, right);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private void checkReplay(String nonce) {
        long now = System.currentTimeMillis();
        AtomicBoolean replay = new AtomicBoolean(false);
        nonces.compute(nonce, (key, expiresAt) -> {
            if (expiresAt != null && expiresAt > now) {
                replay.set(true);
                return expiresAt;
            }
            return now + NONCE_TTL_MS;
        });
        if (replay.get()) {
            throw new McpServiceException(
                    "SID_BOOTSTRAP_REPLAY", "nonce 已被使用");
        }
        if (nonces.size() > 4096) {
            nonces.entrySet().removeIf(entry -> entry.getValue() <= now);
        }
    }

    private void checkRate(String ip, int perMinute) {
        int limit = perMinute > 0 ? perMinute : 30;
        ConcurrentLinkedDeque<Long> deque =
                hits.computeIfAbsent(ip, key -> new ConcurrentLinkedDeque<>());
        long now = System.currentTimeMillis();
        synchronized (deque) {
            long cutoff = now - 60_000L;
            while (!deque.isEmpty() && deque.peekFirst() < cutoff) {
                deque.pollFirst();
            }
            if (deque.size() >= limit) {
                throw new McpServiceException(
                        "SID_BOOTSTRAP_RATE_LIMITED", "请求过于频繁");
            }
            deque.addLast(now);
        }
        if (hits.size() > 4096) {
            hits.entrySet().removeIf(entry -> entry.getValue().isEmpty());
        }
    }

    private static boolean ipAllowed(String ip, Set<String> allowed) {
        if (allowed == null || allowed.isEmpty()) {
            return false;
        }
        for (String candidate : allowed) {
            String normalized = normalizeIp(candidate);
            if ("*".equals(normalized) || normalized.equals(ip)) {
                return true;
            }
        }
        return false;
    }

    /** 把 IPv6 方括号、IPv4-mapped IPv6 归一化，便于白名单精确匹配。 */
    public static String normalizeIp(String value) {
        String ip = value == null ? "" : value.trim();
        if (ip.startsWith("[") && ip.contains("]")) {
            ip = ip.substring(1, ip.indexOf(']'));
        }
        if (ip.startsWith("::ffff:")) {
            ip = ip.substring("::ffff:".length());
        }
        if ("0:0:0:0:0:0:0:1".equals(ip)) {
            return "::1";
        }
        return ip;
    }

    /** 解析逗号/分号/空白分隔的 IP 列表。 */
    public static Set<String> parseIps(String value) {
        Set<String> result = new LinkedHashSet<>();
        if (blank(value)) {
            return result;
        }
        Arrays.stream(value.split("[,;\\s]+"))
                .map(SidBootstrapGuard::normalizeIp)
                .filter(item -> !item.isEmpty())
                .forEach(result::add);
        return result;
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
