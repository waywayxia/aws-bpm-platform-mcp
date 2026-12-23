package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.actionsoft.bpms.bo.engine.BO;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.bpms.server.RequestParams;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.exception.AWSAPIException;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.config.McpBoFields;
import com.awspaas.user.apps.tools.mcpserver.config.McpProcesses;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilitySnapshot;
import com.awspaas.user.apps.tools.mcpserver.repository.McpCapabilityRepository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 工具定义与发布版本的运维入口。
 *
 * <p>只暴露在 cmd 上，不注册成 MCP 工具——外部模型不能给自己改工具定义。所有动作都
 * 通过 {@link #CMD} 调用，由 {@code action} 参数区分：</p>
 *
 * <ul>
 *   <li>{@code define} / {@code update} / {@code enable} / {@code disable}：维护 DRAFT 版本里的单条工具</li>
 *   <li>{@code publish}：校验 → 计算校验和 → 置 PUBLISHED，并把旧发布版置 DISABLED</li>
 *   <li>{@code releases} / {@code release}：查看版本清单与单版详情</li>
 * </ul>
 */
public final class McpDefinitionService {

    public static final String CMD =
            "com.awspaas.user.apps.tools.mcpserver_manage_definition";

    private static final String ACTION_DEFINE = "define";
    private static final String ACTION_UPDATE = "update";
    private static final String ACTION_ENABLE = "enable";
    private static final String ACTION_DISABLE = "disable";
    private static final String ACTION_PUBLISH = "publish";
    private static final String ACTION_RELEASES = "releases";
    private static final String ACTION_RELEASE = "release";
    private static final String ACTION_DELETE = "delete";

    private static final int MAX_RELEASE_ROWS = 200;

    private final McpCapabilityRepository repository;
    private final McpReleaseValidator validator;
    private final JsonSchemaService schemas;

    public McpDefinitionService(
            McpCapabilityRepository repository,
            McpReleaseValidator validator,
            JsonSchemaService schemas) {
        this.repository = repository;
        this.validator = validator;
        this.schemas = schemas;
    }

    public Map<String, Object> run(UserContext user, RequestParams params) {
        if (user == null || !SDK.getPermAPI().isSystemAdministrator(user.getUID()))
            throw new McpServiceException("FORBIDDEN", "工具定义维护需要管理员会话");
        String action = trim(params.get("action")).toLowerCase(Locale.ROOT);
        if (ACTION_DEFINE.equals(action)) {
            return define(user, params);
        }
        if (ACTION_UPDATE.equals(action)) {
            return update(user, params);
        }
        if (ACTION_ENABLE.equals(action)) {
            return toggle(user, params, true);
        }
        if (ACTION_DISABLE.equals(action)) {
            return toggle(user, params, false);
        }
        if (ACTION_PUBLISH.equals(action)) {
            return publish(user, params);
        }
        if (ACTION_RELEASES.equals(action)) {
            return releases();
        }
        if (ACTION_RELEASE.equals(action)) {
            return release(params);
        }
        if (ACTION_DELETE.equals(action)) {
            return delete(user, params);
        }
        throw new McpServiceException(
                "INVALID_ARGUMENT",
                "action 必须是 define、update、enable、disable、publish、releases、release 或 delete");
    }

    // ------------------------------------------------------------ 工具定义

    private Map<String, Object> define(UserContext user, RequestParams params) {
        String version = required(params.get("releaseVersion"), "releaseVersion");
        String actionCode = required(params.get("actionCode"), "actionCode");
        String toolName = required(params.get("toolName"), "toolName");
        String description = required(params.get("description"), "description");
        String inputSchema = required(params.get("inputSchema"), "inputSchema");
        String outputSchema = params.get("outputSchema", "");

        // 先解析一遍，避免把不合法的 Schema 写进 DRAFT 版本。
        schemas.parseObjectSchema(inputSchema, "INPUT_SCHEMA", true);
        schemas.parseObjectSchema(outputSchema, "OUTPUT_SCHEMA", false);

        BO release = requireReleaseForDefine(user, version, params);
        String bindId = text(release.getBindId());
        requireDraft(release, version);
        if (definition(bindId, actionCode) != null) {
            throw new McpServiceException(
                    "DUPLICATE_ACTION_CODE",
                    "版本 " + version + " 下已存在 actionCode: " + actionCode);
        }

        BO row = new BO();
        row.set(McpBoFields.ACTION_CODE, actionCode);
        row.set(McpBoFields.TOOL_NAME, toolName);
        row.set(McpBoFields.TOOL_DESCRIPTION, description);
        row.set(McpBoFields.TOOL_VERSION, params.get("toolVersion", "1"));
        row.set(McpBoFields.ENABLED, flag(params, "enabled", true));
        row.set(McpBoFields.INPUT_SCHEMA, inputSchema);
        row.set(McpBoFields.OUTPUT_SCHEMA, outputSchema);
        row.set(McpBoFields.READ_ONLY, flag(params, "readOnly", false));
        row.set(McpBoFields.DESTRUCTIVE, flag(params, "destructive", false));
        row.set(McpBoFields.IDEMPOTENT, flag(params, "idempotent", false));
        row.set(McpBoFields.OPEN_WORLD, flag(params, "openWorld", false));
        row.set(McpBoFields.PERMISSION_CODE, params.get("permissionCode", ""));
        row.set(McpBoFields.MAX_PAGE_SIZE, number(params, "maxPageSize", 100));
        row.set(McpBoFields.TIMEOUT_SECONDS, number(params, "timeoutSeconds", 20));
        row.set(McpBoFields.SORT_NO, number(params, "sortNo", 0));
        row.set(McpBoFields.REMARK, params.get("remark", "由 manage_definition 录入"));

        SDK.getBOAPI().create(McpBoFields.DEFINITION_BO, row, instance(bindId), user);
        repository.invalidate();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("releaseVersion", version);
        result.put("bindId", bindId);
        result.put("actionCode", actionCode);
        result.put("created", true);
        return result;
    }

    private Map<String, Object> update(UserContext user, RequestParams params) {
        String version = required(params.get("releaseVersion"), "releaseVersion");
        String actionCode = required(params.get("actionCode"), "actionCode");

        BO release = requireRelease(version);
        String bindId = text(release.getBindId());
        requireDraft(release, version);
        BO existing = definition(bindId, actionCode);
        if (existing == null) {
            throw new McpServiceException(
                    "DEFINITION_NOT_FOUND", "版本 " + version + " 下找不到 actionCode: " + actionCode);
        }

        // 只带业务字段 + ID，避免把平台自动字段带进 update 触发空指针。
        BO row = new BO();
        row.setId(existing.getId());
        List<String> changed = new ArrayList<>();
        if (has(params, "toolName")) {
            row.set(McpBoFields.TOOL_NAME, required(params.get("toolName"), "toolName"));
            changed.add("toolName");
        }
        if (has(params, "description")) {
            row.set(McpBoFields.TOOL_DESCRIPTION, required(params.get("description"), "description"));
            changed.add("description");
        }
        if (has(params, "toolVersion")) {
            row.set(McpBoFields.TOOL_VERSION, required(params.get("toolVersion"), "toolVersion"));
            changed.add("toolVersion");
        }
        if (has(params, "inputSchema")) {
            String schema = required(params.get("inputSchema"), "inputSchema");
            schemas.parseObjectSchema(schema, "INPUT_SCHEMA", true);
            row.set(McpBoFields.INPUT_SCHEMA, schema);
            changed.add("inputSchema");
        }
        if (has(params, "outputSchema")) {
            String schema = params.get("outputSchema", "");
            schemas.parseObjectSchema(schema, "OUTPUT_SCHEMA", false);
            row.set(McpBoFields.OUTPUT_SCHEMA, schema);
            changed.add("outputSchema");
        }
        if (has(params, "readOnly")) {
            row.set(McpBoFields.READ_ONLY, flag(params, "readOnly", false));
            changed.add("readOnly");
        }
        if (has(params, "destructive")) {
            row.set(McpBoFields.DESTRUCTIVE, flag(params, "destructive", false));
            changed.add("destructive");
        }
        if (has(params, "idempotent")) {
            row.set(McpBoFields.IDEMPOTENT, flag(params, "idempotent", false));
            changed.add("idempotent");
        }
        if (has(params, "openWorld")) {
            row.set(McpBoFields.OPEN_WORLD, flag(params, "openWorld", false));
            changed.add("openWorld");
        }
        if (has(params, "permissionCode")) {
            row.set(McpBoFields.PERMISSION_CODE, params.get("permissionCode", ""));
            changed.add("permissionCode");
        }
        if (has(params, "maxPageSize")) {
            row.set(McpBoFields.MAX_PAGE_SIZE, number(params, "maxPageSize", 100));
            changed.add("maxPageSize");
        }
        if (has(params, "timeoutSeconds")) {
            row.set(McpBoFields.TIMEOUT_SECONDS, number(params, "timeoutSeconds", 20));
            changed.add("timeoutSeconds");
        }
        if (has(params, "sortNo")) {
            row.set(McpBoFields.SORT_NO, number(params, "sortNo", 0));
            changed.add("sortNo");
        }
        if (changed.isEmpty()) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "update 至少要提供一个可修改字段");
        }

        SDK.getBOAPI().update(McpBoFields.DEFINITION_BO, row);
        repository.invalidate();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("releaseVersion", version);
        result.put("actionCode", actionCode);
        result.put("updated", changed);
        return result;
    }

    private Map<String, Object> toggle(UserContext user, RequestParams params, boolean enabled) {
        String version = required(params.get("releaseVersion"), "releaseVersion");
        String actionCode = required(params.get("actionCode"), "actionCode");

        BO release = requireRelease(version);
        String bindId = text(release.getBindId());
        requireDraft(release, version);
        BO existing = definition(bindId, actionCode);
        if (existing == null) {
            throw new McpServiceException(
                    "DEFINITION_NOT_FOUND", "版本 " + version + " 下找不到 actionCode: " + actionCode);
        }

        BO row = new BO();
        row.setId(existing.getId());
        row.set(McpBoFields.ENABLED, enabled ? "1" : "0");
        SDK.getBOAPI().update(McpBoFields.DEFINITION_BO, row);
        repository.invalidate();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("releaseVersion", version);
        result.put("actionCode", actionCode);
        result.put("enabled", enabled);
        return result;
    }

    // ------------------------------------------------------------ 发布

    /**
     * 发布或重新签署一个版本。
     *
     * <p>DRAFT → 校验 → 算校验和 → PUBLISHED，同时把其它 PUBLISHED 版本置 DISABLED；
     * 已经是 PUBLISHED 的版本再调一次只重算校验和（用于补签历史数据）。</p>
     */
    private Map<String, Object> publish(UserContext user, RequestParams params) {
        String version = required(params.get("releaseVersion"), "releaseVersion");
        BO release = requireRelease(version);

        McpCapabilitySnapshot snapshot = repository.loadSnapshot(release);
        validator.validate(snapshot);
        if (snapshot.capabilities().isEmpty()) {
            throw new McpServiceException("EMPTY_RELEASE", "版本 " + version + " 没有启用的工具");
        }
        String checksum = McpChecksumService.compute(version, snapshot.capabilities());

        // 先把其它发布版置为 DISABLED，再发布本版；重签已发布版本时列表里不会有自己。
        List<String> displaced = demoteOthers(release.getId(), version);

        BO row = new BO();
        row.setId(release.getId());
        row.set(McpBoFields.RELEASE_STATUS, McpBoFields.STATUS_PUBLISHED);
        row.set(McpBoFields.RELEASE_CHECKSUM, checksum);
        row.set(McpBoFields.PUBLISHED_BY, user.getUID());
        row.set(McpBoFields.PUBLISHED_AT, Timestamp.from(Instant.now()));
        if (has(params, "description")) {
            row.set(McpBoFields.RELEASE_DESCRIPTION, params.get("description", ""));
        }
        SDK.getBOAPI().update(McpBoFields.RELEASE_BO, row);
        repository.invalidate();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("releaseVersion", version);
        result.put("status", McpBoFields.STATUS_PUBLISHED);
        result.put("checksum", checksum);
        result.put("toolCount", snapshot.capabilities().size());
        result.put("displaced", displaced);
        return result;
    }

    private List<String> demoteOthers(String releaseId, String version) {
        List<BO> published = SDK.getBOAPI()
                .query(McpBoFields.RELEASE_BO)
                .addQuery(McpBoFields.RELEASE_STATUS + " =", McpBoFields.STATUS_PUBLISHED)
                .listPage(0, MAX_RELEASE_ROWS);
        List<String> displaced = new ArrayList<>();
        for (BO other : published) {
            if (releaseId.equals(other.getId())) {
                continue;
            }
            BO row = new BO();
            row.setId(other.getId());
            row.set(McpBoFields.RELEASE_STATUS, McpBoFields.STATUS_DISABLED);
            SDK.getBOAPI().update(McpBoFields.RELEASE_BO, row);
            displaced.add(text(other.get(McpBoFields.RELEASE_VERSION)));
        }
        return displaced;
    }

    // ------------------------------------------------------------ 查询

    private Map<String, Object> releases() {
        List<BO> rows = SDK.getBOAPI()
                .query(McpBoFields.RELEASE_BO, true)
                .orderByUpdated()
                .desc()
                .listPage(0, MAX_RELEASE_ROWS);
        List<Map<String, Object>> items = new ArrayList<>(rows.size());
        for (BO row : rows) {
            String bindId = text(row.getBindId());
            items.add(releaseView(row, bindId, false));
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("count", items.size());
        result.put("releases", items);
        return result;
    }

    /**
     * 删除一个未发布的版本（DRAFT/DISABLED）：先删子表工具，再删版本行与维护实例。
     */
    private Map<String, Object> delete(UserContext user, RequestParams params) {
        String version = required(params.get("releaseVersion"), "releaseVersion");
        BO release = requireRelease(version);
        String status = text(release.get(McpBoFields.RELEASE_STATUS));
        if (McpBoFields.STATUS_PUBLISHED.equals(status)) {
            throw new McpServiceException(
                    "RELEASE_PUBLISHED", "已发布版本不能删除，请先发布其它版本: " + version);
        }

        String bindId = text(release.getBindId());
        int removedTools = 0;
        for (BO item : repository.listTools(bindId)) {
            String id = text(item.get("ID"));
            if (!id.isEmpty()) {
                SDK.getBOAPI().remove(McpBoFields.DEFINITION_BO, id);
                removedTools++;
            }
        }
        SDK.getBOAPI().remove(McpBoFields.RELEASE_BO, text(release.getId()));
        repository.invalidate();

        boolean removedInstance = false;
        try {
            ProcessInstance instance = SDK.getProcessQueryAPI().detailById(bindId);
            if (instance != null) {
                removedInstance = SDK.getProcessAPI().delete(instance, user);
            }
        } catch (RuntimeException exception) {
            // 实例删不掉不影响版本行已经删除，保留信息供人工处置。
            removedInstance = false;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("releaseVersion", version);
        result.put("removedTools", removedTools);
        result.put("removedInstance", removedInstance);
        return result;
    }

    private Map<String, Object> release(RequestParams params) {        String version = required(params.get("releaseVersion"), "releaseVersion");
        BO row = requireRelease(version);
        String bindId = text(row.getBindId());
        Map<String, Object> detail = releaseView(row, bindId, true);

        List<Map<String, Object>> tools = new ArrayList<>();
        for (BO item : repository.listTools(bindId)) {
            Map<String, Object> tool = new LinkedHashMap<>();
            tool.put("actionCode", text(item.get(McpBoFields.ACTION_CODE)));
            tool.put("toolName", text(item.get(McpBoFields.TOOL_NAME)));
            tool.put("toolVersion", text(item.get(McpBoFields.TOOL_VERSION)));
            tool.put("enabled", bool(item.get(McpBoFields.ENABLED), true));
            tool.put("readOnly", bool(item.get(McpBoFields.READ_ONLY), false));
            tool.put("destructive", bool(item.get(McpBoFields.DESTRUCTIVE), false));
            tool.put("idempotent", bool(item.get(McpBoFields.IDEMPOTENT), false));
            tool.put("sortNo", integer(item.get(McpBoFields.SORT_NO), 0));
            tools.add(tool);
        }
        detail.put("toolCount", tools.size());
        detail.put("tools", tools);
        return detail;
    }

    private Map<String, Object> releaseView(BO row, String bindId, boolean withDescription) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("releaseVersion", text(row.get(McpBoFields.RELEASE_VERSION)));
        view.put("status", text(row.get(McpBoFields.RELEASE_STATUS)));
        view.put("checksum", text(row.get(McpBoFields.RELEASE_CHECKSUM)));
        view.put("publishedBy", text(row.get(McpBoFields.PUBLISHED_BY)));
        view.put("publishedAt", text(row.get(McpBoFields.PUBLISHED_AT)));
        view.put("bindId", bindId);
        if (withDescription) {
            view.put("description", text(row.get(McpBoFields.RELEASE_DESCRIPTION)));
        }
        return view;
    }

    // ------------------------------------------------------------ 内部

    private BO requireRelease(String version) {
        List<BO> rows = SDK.getBOAPI()
                .query(McpBoFields.RELEASE_BO, true)
                .addQuery(McpBoFields.RELEASE_VERSION + " =", version)
                .listPage(0, MAX_RELEASE_ROWS);
        if (rows.isEmpty()) {
            throw new McpServiceException("RELEASE_NOT_FOUND", "找不到发布版本: " + version);
        }
        if (rows.size() > 1) {
            throw new McpServiceException(
                    "DUPLICATE_RELEASE_VERSION", "存在多个同名发布版本: " + version);
        }
        return rows.get(0);
    }

    private BO definition(String bindId, String actionCode) {
        List<BO> rows = SDK.getBOAPI()
                .query(McpBoFields.DEFINITION_BO, true)
                .addQuery("BINDID =", bindId)
                .addQuery(McpBoFields.ACTION_CODE + " =", actionCode)
                .listPage(0, 2);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private ProcessInstance instance(String bindId) {
        ProcessInstance instance = SDK.getProcessQueryAPI().detailById(bindId);
        if (instance == null) {
            throw new McpServiceException(
                    "MAINTENANCE_INSTANCE_MISSING",
                    "发布版本的 BINDID 找不到对应流程实例，无法写入工具定义: " + bindId);
        }
        return instance;
    }

    private void requireDraft(BO release, String version) {
        if (!McpBoFields.STATUS_DRAFT.equals(text(release.get(McpBoFields.RELEASE_STATUS)))) {
            throw new McpServiceException(
                    "RELEASE_NOT_DRAFT", "只有 DRAFT 版本可以修改工具定义: " + version);
        }
    }

    private static String required(String value, String field) {
        if (value == null || Compat.isBlank(value)) {
            throw new McpServiceException("INVALID_ARGUMENT", field + " 不能为空");
        }
        return value.trim();
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    /**
     * 平台对未传的参数返回空串而不是 null，因此「空」等同于「未提供」。
     * 需要清空某个字段时请改为提供新值，或直接在维护视图里改。
     */
    private static boolean has(RequestParams params, String key) {
        String value = params.get(key);
        return value != null && !value.trim().isEmpty();
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String flag(RequestParams params, String key, boolean defaultValue) {
        String value = params.get(key);
        if (value == null || Compat.isBlank(value)) {
            return defaultValue ? "1" : "0";
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        boolean enabled = "1".equals(normalized)
                || "true".equals(normalized)
                || "yes".equals(normalized)
                || "y".equals(normalized);
        return enabled ? "1" : "0";
    }

    private static int number(RequestParams params, String key, int defaultValue) {
        String value = params.get(key);
        if (value == null || Compat.isBlank(value)) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException exception) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", key + " 不是合法整数: " + value, exception);
        }
    }

    private static int integer(Object value, int defaultValue) {
        if (value == null || Compat.isBlank(String.valueOf(value))) {
            return defaultValue;
        }
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (NumberFormatException exception) {
            return defaultValue;
        }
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

    /**
     * 新建一个 DRAFT 版本。发布版本身没有大文本，但它的子表有，所以仍要先建维护实例。
     */
    private void createRelease(UserContext user, String version, String description) {
        try {
            ProcessInstance instance = SDK.getProcessAPI().createBOProcessInstance(
                    McpProcesses.TOOLSET, user.getUID(), "MCP 工具集 " + version);
            BO row = new BO();
            row.set(McpBoFields.RELEASE_VERSION, version);
            row.set(McpBoFields.RELEASE_STATUS, McpBoFields.STATUS_DRAFT);
            row.set(McpBoFields.RELEASE_DESCRIPTION, description);
            row.set(McpBoFields.RELEASE_CHECKSUM, "");
            SDK.getBOAPI().create(McpBoFields.RELEASE_BO, row, instance, user);
        } catch (AWSAPIException exception) {
            throw new McpServiceException(
                    "MAINTENANCE_INSTANCE_FAILED",
                    "无法创建版本维护实例: " + exception.getMessage(), exception);
        }
    }

    /**
     * define 允许隐式新建 DRAFT 版本；版本已存在时直接复用。
     */
    private BO requireReleaseForDefine(UserContext user, String version, RequestParams params) {
        try {
            return requireRelease(version);
        } catch (McpServiceException exception) {
            if (!"RELEASE_NOT_FOUND".equals(exception.errorCode())) {
                throw exception;
            }
            createRelease(user, version, params.get("releaseDescription", ""));
            return requireRelease(version);
        }
    }
}
