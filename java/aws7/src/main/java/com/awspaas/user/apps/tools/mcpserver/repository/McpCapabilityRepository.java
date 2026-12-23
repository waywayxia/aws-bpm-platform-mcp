package com.awspaas.user.apps.tools.mcpserver.repository;

import com.actionsoft.bpms.bo.engine.BO;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.config.McpBoFields;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilitySnapshot;
import com.awspaas.user.apps.tools.mcpserver.service.JsonSchemaService;
import com.awspaas.user.apps.tools.mcpserver.service.McpChecksumService;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 从手工维护的主子 BO 加载当前已发布能力。
 *
 * <p>查询始终分页并设置上限，避免配置错误时无界读取。由于 JSON Schema 通常是
 * 大文本，子表查询显式使用 query(boName, true)。</p>
 */
public final class McpCapabilityRepository {

    private static final int MAX_RELEASE_MATCHES = 2;
    private static final int MAX_TOOLS_PER_RELEASE = 500;

    /**
     * 已发布快照的本地缓存时间。execute 每次都读同一份快照（两次 BO 查询 + 校验和计算），
     * 缓存后按工具调用量摊薄；发布/改定义入口会主动失效。集群各节点各自缓存，最长
     * 30 秒后自然一致。
     */
    private static final long SNAPSHOT_TTL_MS = 30_000L;

    private final JsonSchemaService schemas;
    private volatile McpCapabilitySnapshot cachedSnapshot;
    private volatile long cachedAt;

    public McpCapabilityRepository(JsonSchemaService schemas) {
        this.schemas = schemas;
    }

    /**
     * 读取当前已发布能力。命中 {@link #SNAPSHOT_TTL_MS} 内的缓存直接返回，否则重新加载
     * 并校验校验和。
     */
    public McpCapabilitySnapshot loadPublishedSnapshot() {
        McpCapabilitySnapshot current = cachedSnapshot;
        if (current != null && System.currentTimeMillis() - cachedAt < SNAPSHOT_TTL_MS) {
            return current;
        }
        synchronized (this) {
            if (cachedSnapshot != null
                    && System.currentTimeMillis() - cachedAt < SNAPSHOT_TTL_MS) {
                return cachedSnapshot;
            }
            McpCapabilitySnapshot loaded = loadFreshPublishedSnapshot();
            cachedSnapshot = loaded;
            cachedAt = System.currentTimeMillis();
            return loaded;
        }
    }

    /**
     * 定义或发布变更后调用，让下一次读重新走 DB。
     */
    public synchronized void invalidate() {
        cachedSnapshot = null;
        cachedAt = 0L;
    }

    public McpCapabilitySnapshot loadFreshPublishedSnapshot() {
        List<BO> releases = SDK.getBOAPI()
                .query(McpBoFields.RELEASE_BO)
                .addQuery(McpBoFields.RELEASE_STATUS + " =", McpBoFields.STATUS_PUBLISHED)
                .orderByUpdated()
                .desc()
                .listPage(0, MAX_RELEASE_MATCHES);

        if (releases.isEmpty()) {
            throw new McpServiceException("NO_PUBLISHED_RELEASE", "没有已发布的 MCP 工具集");
        }
        if (releases.size() > 1) {
            throw new McpServiceException(
                    "MULTIPLE_PUBLISHED_RELEASES", "存在多个已发布的 MCP 工具集，请先修正配置");
        }

        McpCapabilitySnapshot snapshot = loadSnapshot(releases.get(0));
        verifyChecksum(snapshot);
        return snapshot;
    }

    /**
     * 按发布记录加载快照，但不比对校验和。发布动作在写回校验和之前需要这一份数据。
     */
    public McpCapabilitySnapshot loadSnapshot(BO release) {
        String bindId = required(release.getBindId(), "发布记录 BINDID");
        String version = required(release.getString(McpBoFields.RELEASE_VERSION), "发布版本");

        List<BO> rows = listTools(bindId);
        if (rows.size() > MAX_TOOLS_PER_RELEASE) {
            throw new McpServiceException(
                    "TOO_MANY_CAPABILITIES", "单个发布版本最多允许 " + MAX_TOOLS_PER_RELEASE + " 个工具");
        }

        List<McpCapabilityDefinition> capabilities = new ArrayList<>();
        for (BO row : rows) {
            if (enabled(row)) {
                capabilities.add(map(row));
            }
        }
        capabilities.sort(Comparator
                .comparingInt(McpCapabilityDefinition::sortNo)
                .thenComparing(McpCapabilityDefinition::toolName));

        return new McpCapabilitySnapshot(
                release.getId(),
                bindId,
                version,
                text(release, McpBoFields.RELEASE_CHECKSUM),
                capabilities);
    }

    /**
     * 读取一个发布版下的全部工具定义（含已停用），按 {@code SORT_NO} 升序，带大文本。
     */
    public List<BO> listTools(String bindId) {
        return SDK.getBOAPI()
                .query(McpBoFields.DEFINITION_BO, true)
                .addQuery("BINDID =", bindId)
                .orderBy(McpBoFields.SORT_NO)
                .asc()
                .listPage(0, MAX_TOOLS_PER_RELEASE + 1);
    }

    /**
     * 发布版内容被改动过就拒绝启动。校验和为空视为历史数据，跳过比对。
     */
    private static void verifyChecksum(McpCapabilitySnapshot snapshot) {
        String expected = snapshot.checksum();
        if (expected == null || expected.isBlank()) {
            return;
        }
        String actual = McpChecksumService.compute(snapshot.version(), snapshot.capabilities());
        if (!expected.equals(actual)) {
            throw new McpServiceException(
                    "CHECKSUM_MISMATCH",
                    "发布版 " + snapshot.version() + " 的内容与发布时记录的校验和不一致，"
                            + "请确认是否有绕过发布流程的直接修改");
        }
    }

    private McpCapabilityDefinition map(BO row) {
        String actionCode = required(text(row, McpBoFields.ACTION_CODE), "ACTION_CODE");
        String toolName = required(text(row, McpBoFields.TOOL_NAME), "TOOL_NAME");
        return new McpCapabilityDefinition(
                row.getId(),
                row.getBindId(),
                actionCode,
                toolName,
                required(text(row, McpBoFields.TOOL_DESCRIPTION), "DESCRIPTION"),
                defaultText(text(row, McpBoFields.TOOL_VERSION), "1"),
                bool(row.get(McpBoFields.ENABLED), true),
                schemas.parseObjectSchema(text(row, McpBoFields.INPUT_SCHEMA), "INPUT_SCHEMA", true),
                schemas.parseObjectSchema(text(row, McpBoFields.OUTPUT_SCHEMA), "OUTPUT_SCHEMA", false),
                bool(row.get(McpBoFields.READ_ONLY), false),
                bool(row.get(McpBoFields.DESTRUCTIVE), true),
                bool(row.get(McpBoFields.IDEMPOTENT), false),
                bool(row.get(McpBoFields.OPEN_WORLD), false),
                text(row, McpBoFields.PERMISSION_CODE),
                positiveInt(row.get(McpBoFields.MAX_PAGE_SIZE), 100),
                positiveInt(row.get(McpBoFields.TIMEOUT_SECONDS), 20),
                integer(row.get(McpBoFields.SORT_NO), 0));
    }

    private static String text(BO row, String field) {
        String value = row.getString(field);
        return value == null ? "" : value.trim();
    }

    private static String required(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new McpServiceException("INVALID_CONFIGURATION", label + " 不能为空");
        }
        return value.trim();
    }

    private static String defaultText(String value, String defaultValue) {
        return value == null || value.isBlank() ? defaultValue : value;
    }

    public static boolean enabled(BO row) {
        return bool(row.get(McpBoFields.ENABLED), true);
    }

    private static boolean bool(Object value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        String normalized = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty()) {
            return defaultValue;
        }
        return "1".equals(normalized)
                || "true".equals(normalized)
                || "yes".equals(normalized)
                || "y".equals(normalized);
    }

    private static int positiveInt(Object value, int defaultValue) {
        int parsed = integer(value, defaultValue);
        return parsed > 0 ? parsed : defaultValue;
    }

    private static int integer(Object value, int defaultValue) {
        if (value == null || String.valueOf(value).isBlank()) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException exception) {
            throw new McpServiceException(
                    "INVALID_CONFIGURATION", "配置值不是合法整数: " + value, exception);
        }
    }
}
