package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.actionsoft.bpms.bo.engine.BO;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.config.McpBoFields;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 幂等键落库。
 *
 * <p>每个 {@code idempotencyKey} 在 {@code BO_EU_MCP_IDEMPOTENCY} 里占一行，查询键是
 * {@code KEYHASH = SHA-256(uid|actionCode|idempotencyKey)}。</p>
 *
 * <p>{@code BINDID} 用独立 UUID 而不是 KEYHASH：平台的 BINDID 列宽有限，直接放 64 位
 * 十六进制会报「长度超长」。</p>
 *
 * <p>语义：</p>
 * <ul>
 *   <li>第一次请求：写 RUNNING → 执行 → 写 DONE（响应小于 {@link #MAX_STORED_RESPONSE}
 *       时把 JSON 一起存下，可以直接重放）</li>
 *   <li>同键再来且已 DONE：能重放就返回原响应，不能重放（响应太大）则抛
 *       {@code DUPLICATE_REQUEST}，附带原 requestId 与响应摘要</li>
 *   <li>同键再来且仍 RUNNING 且在租约期内：抛 {@code REQUEST_IN_PROGRESS}</li>
 *   <li>同键再来但上次失败或租约已过期：允许重新占用并执行</li>
 * </ul>
 *
 * <p>表不存在时整体降级为「不去重」，只记一条告警，不阻塞工具调用——部署顺序上可以先
 * 上代码、后建表。降级状态持续 {@link #UNAVAILABLE_BACKOFF_MS}，到期后重试探测。</p>
 */
public final class McpIdempotencyService {

    private static final Logger LOGGER = Logger.getLogger(McpIdempotencyService.class.getName());

    /** 响应正文超过这个长度就不入库，避免撞上普通 TEXT 的容量。 */
    private static final int MAX_STORED_RESPONSE = 3800;

    /** RUNNING 状态的租约：超过这个时间视为上一次执行已经死掉，允许重试。 */
    private static final long LEASE_MILLIS = 5 * 60 * 1000L;

    /** 表不可用后的退避时间，避免每次调用都去撞一次异常。 */
    private static final long UNAVAILABLE_BACKOFF_MS = 60 * 1000L;

    private volatile long unavailableUntil = 0L;

    public Handle begin(
            UserContext user, String actionCode, String requestId, String idempotencyKey) {
        if (unavailable()) {
            return Handle.disabled();
        }

        String keyHash = hash(user.getUID() + "|" + actionCode + "|" + idempotencyKey);
        try {
            BO existing = find(keyHash);
            if (existing != null) {
                return reuse(keyHash, requestId, user.getUID(), existing);
            }
            String bindId = UUID.randomUUID().toString();
            BO row = new BO();
            row.set(McpBoFields.KEY_HASH, keyHash);
            row.set(McpBoFields.ACTION_CODE, actionCode);
            row.set(McpBoFields.REQUEST_ID, requestId);
            row.set(McpBoFields.OPERATOR, user.getUID());
            row.set(McpBoFields.EXEC_STATUS, McpBoFields.EXEC_RUNNING);
            SDK.getBOAPI().create(McpBoFields.IDEMPOTENCY_BO, row, bindId, user.getUID());
            return Handle.active(keyHash, bindId);
        } catch (McpServiceException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            degrade(exception);
            return Handle.disabled();
        }
    }

    public void complete(Handle handle, Map<String, Object> result, long elapsedMs) {
        if (!handle.active()) {
            return;
        }
        try {
            String json = com.alibaba.fastjson.JSON.toJSONString(result);
            boolean stored = json.length() <= MAX_STORED_RESPONSE;

            BO row = new BO();
            row.set(McpBoFields.EXEC_STATUS, McpBoFields.EXEC_DONE);
            row.set(McpBoFields.RESPONSE_STORED, stored ? "1" : "0");
            row.set(McpBoFields.RESPONSE_JSON, stored ? json : "");
            row.set(McpBoFields.RESPONSE_DIGEST, hash(json));
            row.set(McpBoFields.ELAPSED_MS, elapsedMs);
            row.set(McpBoFields.ERROR_CODE, "");
            row.setBindId(handle.bindId());
            SDK.getBOAPI().updateByBindId(McpBoFields.IDEMPOTENCY_BO, row);
        } catch (RuntimeException exception) {
            degrade(exception);
        }
    }

    public void fail(Handle handle, String errorCode, long elapsedMs) {
        if (!handle.active()) {
            return;
        }
        try {
            BO row = new BO();
            row.set(McpBoFields.EXEC_STATUS, McpBoFields.EXEC_FAILED);
            row.set(McpBoFields.ERROR_CODE, errorCode);
            row.set(McpBoFields.ELAPSED_MS, elapsedMs);
            row.set(McpBoFields.RESPONSE_STORED, "0");
            row.setBindId(handle.bindId());
            SDK.getBOAPI().updateByBindId(McpBoFields.IDEMPOTENCY_BO, row);
        } catch (RuntimeException exception) {
            degrade(exception);
        }
    }

    // ------------------------------------------------------------ 内部

    private Handle reuse(String keyHash, String requestId, String uid, BO existing) {
        String bindId = text(existing.getBindId());
        String status = text(existing.get(McpBoFields.EXEC_STATUS));
        String previousRequestId = text(existing.get(McpBoFields.REQUEST_ID));

        if (McpBoFields.EXEC_DONE.equals(status)) {
            if ("1".equals(text(existing.get(McpBoFields.RESPONSE_STORED)))) {
                Map<String, Object> replay = parse(text(existing.get(McpBoFields.RESPONSE_JSON)));
                if (replay != null) {
                    return Handle.replay(keyHash, bindId, replay);
                }
            }
            throw new McpServiceException(
                    "DUPLICATE_REQUEST",
                    "该幂等键已于之前的请求执行成功（requestId=" + previousRequestId
                            + "，响应摘要 " + text(existing.get(McpBoFields.RESPONSE_DIGEST))
                            + "），响应过大未缓存，请使用新的幂等键重试");
        }

        if (McpBoFields.EXEC_RUNNING.equals(status) && withinLease(existing.get("CREATEDATE"))) {
            throw new McpServiceException(
                    "REQUEST_IN_PROGRESS",
                    "该幂等键对应的请求仍在执行（requestId=" + previousRequestId
                            + "），请稍后用同一幂等键重试");
        }

        BO row = new BO();
        row.set(McpBoFields.EXEC_STATUS, McpBoFields.EXEC_RUNNING);
        row.set(McpBoFields.REQUEST_ID, requestId);
        row.set(McpBoFields.OPERATOR, uid);
        row.set(McpBoFields.ERROR_CODE, "");
        row.setBindId(bindId);
        SDK.getBOAPI().updateByBindId(McpBoFields.IDEMPOTENCY_BO, row);
        return Handle.active(keyHash, bindId);
    }

    private BO find(String keyHash) {
        java.util.List<BO> rows = SDK.getBOAPI()
                .query(McpBoFields.IDEMPOTENCY_BO)
                .addQuery(McpBoFields.KEY_HASH + " =", keyHash)
                .listPage(0, 1);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean unavailable() {
        return System.currentTimeMillis() < unavailableUntil;
    }

    private void degrade(RuntimeException exception) {
        unavailableUntil = System.currentTimeMillis() + UNAVAILABLE_BACKOFF_MS;
        LOGGER.log(Level.WARNING,
                "幂等键表不可用，本次调用不做去重；请确认 "
                        + McpBoFields.IDEMPOTENCY_BO + " 已创建并含唯一索引 KEYHASH",
                exception);
    }

    private static boolean withinLease(Object createdAt) {
        if ((createdAt) instanceof Date) {
            Date date = (Date) (createdAt);
            return System.currentTimeMillis() - date.getTime() < LEASE_MILLIS;
        }
        return false;
    }

    private static Map<String, Object> parse(String json) {
        if (json == null || Compat.isBlank(json)) {
            return null;
        }
        try {
            return com.alibaba.fastjson.JSON.parseObject(json);
        } catch (RuntimeException exception) {
            return null;
        }
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String hash(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 不可用", exception);
        }
    }

    /**
     * 一次调用在幂等表里的句柄。
     *
     * <p>{@code replay} 非空表示这是重复请求，直接返回缓存结果，不再执行工具；
     * {@code active=false} 表示幂等表不可用，本次调用按普通请求处理。</p>
     */
    public static final class Handle {

        private final String keyHash;
        private final String bindId;
        private final Map<String, Object> replay;
        private final boolean active;

        private Handle(String keyHash, String bindId, Map<String, Object> replay, boolean active) {
            this.keyHash = keyHash;
            this.bindId = bindId;
            this.replay = replay;
            this.active = active;
        }

        static Handle active(String keyHash, String bindId) {
            return new Handle(keyHash, bindId, null, true);
        }

        static Handle replay(String keyHash, String bindId, Map<String, Object> replay) {
            return new Handle(keyHash, bindId, replay, true);
        }

        static Handle disabled() {
            return new Handle("", "", null, false);
        }

        public String keyHash() {
            return keyHash;
        }

        public String bindId() {
            return bindId;
        }

        public Map<String, Object> replay() {
            return replay;
        }

        public boolean active() {
            return active;
        }
    }
}
