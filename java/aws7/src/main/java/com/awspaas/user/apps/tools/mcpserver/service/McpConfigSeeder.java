package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.engine.BO;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.exception.AWSAPIException;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.config.McpBoFields;
import com.awspaas.user.apps.tools.mcpserver.config.ModelBoFields;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilitySnapshot;
import com.awspaas.user.apps.tools.mcpserver.repository.McpCapabilityRepository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 运维入口：录入建模工具定义、按时间窗清理建模计划、复位大文本存储开关。
 *
 * <p>必须显式传 {@code confirm}，且只接受四个固定值，不接收任意 BO 名、字段名或 SQL。
 * 清理计划与幂等键表都必须有 {@code before} 时间窗，避免误删正式数据。
 */
public final class McpConfigSeeder {

    public static final String CMD =
            "com.awspaas.user.apps.tools.mcpserver_seed_modeling_tools";

    /** 工具集发布表的维护视图流程定义。 */
    private static final String TOOLSET_PROCESS_DEF_ID =
            com.awspaas.user.apps.tools.mcpserver.config.McpProcesses.TOOLSET;

    private static final String CONFIRM_SEED = "SEED_MODELING_TOOLS";
    private static final String CONFIRM_CLEAN = "CLEAN_TEST_PLANS";
    private static final String CONFIRM_RESET_BIGTEXT = "RESET_BIGTEXT_SWITCH";
    private static final String CONFIRM_CLEAN_IDEMPOTENCY = "CLEAN_IDEMPOTENCY";
    private static final String CONFIRM_RESEAL = "RESEAL_RELEASE";

    /** 用于重算发布版校验和。构造器需要 schema 解析器。 */
    private static final McpCapabilityRepository repository =
            new McpCapabilityRepository(new JsonSchemaService());

    private static final String RELEASE_VERSION = "MCP_MODELING_V1";
    private static final String RELEASE_DESCRIPTION = "建模工具：list / discover / plan / validate";

    public static Map<String, Object> run(
            UserContext user, String confirm, String before, String createdBy) {
        if(!SDK.getPermAPI().isSystemAdministrator(user.getUID()))throw new McpServiceException("FORBIDDEN","工具定义维护需要管理员会话");
        String action = confirm == null ? "" : confirm.trim();
        if("SEED_DIAGNOSTIC_TOOLS".equals(action))return seedTools(user,DiagnosticToolSeeds.seeds());
        if ("SEED_START_VERSION_CHECK".equals(action)) return seedTools(user,seeds().stream().filter(seed -> List.of("process.start.check","instance.start").contains(seed.actionCode())).toList());
        if ("SEED_PROCESS_VERSIONS".equals(action)) return seedTools(user,seeds().stream().filter(seed -> seed.actionCode().startsWith("process.version.")).toList());
        if ("SEED_MODEL_IMPACT".equals(action)) return seedTools(user,seeds().stream().filter(seed -> "model.impact".equals(seed.actionCode())).toList());
        if ("SEED_FORM_DESCRIBE".equals(action)) return seedTools(user,seeds().stream().filter(seed -> "form.describe".equals(seed.actionCode())).toList());
        if ("SEED_PROCESS_DESCRIBE".equals(action)) return seedTools(user,seeds().stream().filter(seed -> "process.describe".equals(seed.actionCode())).toList());
        if ("SEED_ASSIGNMENT_TOOLS".equals(action)) return seedTools(user,RuntimeToolSeeds.assignmentSeeds(seeds()));
        if ("SEED_SIGNAL_REVOKE".equals(action)) return seedTools(user,seeds().stream().filter(seed -> "process.revoke".equals(seed.actionCode())).toList());
        if ("SEED_RECALL_TOOLS".equals(action)) return seedTools(user,seeds().stream()
                .filter(seed -> List.of("task.undo","process.revoke","model.plan","process.status.get").contains(seed.actionCode())).toList());
        if("SEED_REVIEW_MENUS".equals(action))return seedTools(user,seeds().stream()
                .filter(seed->List.of("model.plan","task.complete").contains(seed.actionCode())).toList());
        if("SEED_CHOICE7".equals(action))return seedTools(user,seeds().stream().filter(seed->List.of("model.plan","dictionary.create","form.configure.key_dictionary","form.configure.grid_dictionary").contains(seed.actionCode())).toList());
        if("SEED_PROCESS_TOOLS".equals(action))return seedTools(user,seeds().stream().filter(seed->"model.plan".equals(seed.actionCode())).toList());
        if("SEED_ORG_TOOLS".equals(action))return seedTools(user,OrgToolSeeds.seeds());
        if("SEED_RUNTIME_TOOLS".equals(action))return seedTools(user,true);
        if("SEED_DW_TOOLS".equals(action))return seedTools(user,seeds().stream().filter(seed->seed.actionCode().startsWith("model.")).toList());
        if("SEED_DICTIONARY_TOOLS".equals(action))return seedTools(user,DictionaryToolSeeds.seeds());
        if("SEED_FORM_EVENT_TOOLS".equals(action))return seedTools(user,seeds().stream().filter(seed -> "model.plan".equals(seed.actionCode())).toList());
        if("SEED_BO_VIEW_TOOLS".equals(action))return seedTools(user,seeds().stream().filter(seed -> "model.plan".equals(seed.actionCode())).toList());
        if("SEED_FORM_TOOLS".equals(action))return seedTools(user,seeds().stream().filter(seed -> "model.plan".equals(seed.actionCode())).toList());
        if("SEED_APP_TOOLS".equals(action))return seedTools(user,AppLifecycleToolSeeds.seeds());
        if (CONFIRM_CLEAN.equals(action)) {
            return cleanPlans(user, before, createdBy);
        }
        if (CONFIRM_SEED.equals(action)) {
            return seedTools(user);
        }
        if (CONFIRM_RESET_BIGTEXT.equals(action)) {
            return resetBigTextSwitch();
        }
        if (CONFIRM_CLEAN_IDEMPOTENCY.equals(action)) {
            return cleanIdempotency(before);
        }
        if (CONFIRM_RESEAL.equals(action)) {
            return resealRelease();
        }
        throw new McpServiceException(
                "CONFIRMATION_REQUIRED",
                "必须传 confirm=SEED_ASSIGNMENT_TOOLS、confirm=SEED_RECALL_TOOLS、confirm=SEED_REVIEW_MENUS、confirm=SEED_FORM_EVENT_TOOLS、confirm=SEED_BO_VIEW_TOOLS、confirm=SEED_DIAGNOSTIC_TOOLS、confirm=SEED_PROCESS_TOOLS、confirm=SEED_ORG_TOOLS、confirm=SEED_DW_TOOLS、confirm=SEED_DICTIONARY_TOOLS、confirm=SEED_FORM_TOOLS、confirm=SEED_APP_TOOLS、confirm=SEED_RUNTIME_TOOLS、confirm=" + CONFIRM_SEED + "、confirm=" + CONFIRM_CLEAN
                        + "、confirm=" + CONFIRM_RESET_BIGTEXT
                        + "、confirm=" + CONFIRM_CLEAN_IDEMPOTENCY
                        + " 或 confirm=" + CONFIRM_RESEAL);
    }

    // -------------------------------------------------- 补签发布版

    /**
     * 重算当前已发布版本的校验和并回写。
     *
     * <p>用途：直接用 {@code seed_modeling_tools} 或任何手段改了
     * {@code DEFINITION_BO} 的行之后，发布版的 {@code RELEASE_CHECKSUM} 就过期了。
     * {@link McpCapabilityRepository} 加载时会抛 {@code CHECKSUM_MISMATCH}
     * 拒绝服务。本动作按当前实际工具内容重新签署，恢复可用。
     *
     * <p>注意：这是**修复**而非发布。它不改工具内容，只让校验和与内容一致。
     * 若怀疑内容被非预期篡改，应先人工核对再补签。
     */
    private static Map<String, Object> resealRelease() {
        List<BO> releases = SDK.getBOAPI()
                .query(McpBoFields.RELEASE_BO, true)
                .addQuery(McpBoFields.RELEASE_STATUS + " =", McpBoFields.STATUS_PUBLISHED)
                .list();
        if (releases.isEmpty()) {
            throw new McpServiceException(
                    "RELEASE_NOT_FOUND", "没有已发布的版本可补签");
        }
        List<Map<String, Object>> sealed = new ArrayList<>();
        for (BO release : releases) {
            String oldChecksum = text(release.get(McpBoFields.RELEASE_CHECKSUM));
            McpCapabilitySnapshot snapshot = repository.loadSnapshot(release);
            String newChecksum = McpChecksumService.compute(
                    snapshot.version(), snapshot.capabilities());
            BO row = new BO();
            row.setId(text(release.getId()));
            row.set(McpBoFields.RELEASE_CHECKSUM, newChecksum);
            SDK.getBOAPI().update(McpBoFields.RELEASE_BO, row);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("releaseVersion", snapshot.version());
            item.put("toolCount", snapshot.capabilities().size());
            item.put("changed", !newChecksum.equals(oldChecksum));
            item.put("checksum", newChecksum);
            sealed.add(item);
        }
        repository.invalidate();
        com.awspaas.user.apps.tools.mcpserver.McpApplication.invalidateCapabilities();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sealed", sealed);
        return result;
    }

    // -------------------------------------------------- 恢复大文本存储开关

    /**
     * 把 {@code _platform.infra/bigTextInDB} 恢复为 false。
     *
     * <p>该开关为 true 时，大文本直接写入主表列；{@code BO_EU_MCP_MODEL_PLAN.CHANGESJSON}
     * 的物理列容量有限，超过就会报 {@code Data too long for column}。恢复为 false 后，
     * 大文本走 {@code WorkFlowBigText}，需要 bindId + processDefId；计划行创建时会先建
     * 维护视图实例，正好满足这个条件。
     */
    private static Map<String, Object> resetBigTextSwitch() {
        String before = SDK.getAppAPI().getProperty("_platform.infra", "bigTextInDB");
        SDK.getAppAPI().setProperty("_platform.infra", "bigTextInDB", "false");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("before", before);
        result.put("after", SDK.getAppAPI().getProperty("_platform.infra", "bigTextInDB"));
        result.put("note", "大文本已恢复为 WorkFlowBigText 存储，计划行必须绑定维护实例");
        return result;
    }

    // ------------------------------------------------------------ 录入

    private static Map<String,Object> seedTools(UserContext user) { return seedTools(user,false); }

    private static Map<String, Object> seedTools(UserContext user,boolean runtimeOnly) {
        return seedTools(user,runtimeOnly?RuntimeToolSeeds.seeds():seeds());
    }

    static void validateDescription(String description) {
        // Current configuration BO stores DESCRIPTION as TEXT(128); preflight the whole batch.
        if(description==null || description.length()>128)
            throw new McpServiceException("INVALID_ARGUMENT","工具简述最多128字符，详细默认值放inputSchema说明");
    }

    private static Map<String,Object> seedTools(UserContext user,List<ToolSeed> toolSeeds) {
        return seedTools(user, toolSeeds, null);
    }

    static Map<String,Object> seedTools(UserContext user,List<ToolSeed> toolSeeds,McpCapabilitySnapshot expected) {
        JsonSchemaService schemaValidator=new JsonSchemaService();
        for(ToolSeed seed:toolSeeds) {
            validateDescription(seed.description());
            schemaValidator.parseObjectSchema(seed.inputSchema(),"INPUT_SCHEMA",true);
            schemaValidator.parseObjectSchema(seed.outputSchema(),"OUTPUT_SCHEMA",true);
        }
        List<BO> releases = SDK.getBOAPI()
                .query(McpBoFields.RELEASE_BO, true)
                .addQuery(McpBoFields.RELEASE_STATUS + " =", McpBoFields.STATUS_PUBLISHED)
                .list();
        BO release = releases.isEmpty() ? null : releases.get(0);
        if (expected != null && (releases.size()!=1 || !expected.releaseBoId().equals(release.getId())
                || !expected.bindId().equals(release.getBindId()) || !expected.checksum().equals(text(release.get(McpBoFields.RELEASE_CHECKSUM)))))
            throw new McpServiceException("SYNC_STALE", "发布版已改变，请重新预览");
        String bindId;
        ProcessInstance instance;
        boolean createdRelease = false;
        if (release == null) {
            instance = createMaintenanceInstance(user, "MCP 工具集发布");
            BO row = new BO();
            row.set(McpBoFields.RELEASE_VERSION, RELEASE_VERSION);
            row.set(McpBoFields.RELEASE_STATUS, McpBoFields.STATUS_PUBLISHED);
            row.set(McpBoFields.RELEASE_DESCRIPTION, RELEASE_DESCRIPTION);
            row.set(McpBoFields.RELEASE_CHECKSUM, "");
            row.set(McpBoFields.PUBLISHED_BY, user.getUID());
            row.set(McpBoFields.PUBLISHED_AT, Timestamp.from(Instant.now()));
            SDK.getBOAPI().create(McpBoFields.RELEASE_BO, row, instance, user);
            bindId = instance.getId();
            createdRelease = true;
        } else {
            bindId = text(release.getBindId());
            instance = SDK.getProcessQueryAPI().detailById(bindId);
            if (instance == null) {
                throw new McpServiceException(
                        "MAINTENANCE_INSTANCE_MISSING",
                        "已发布版本的 BINDID 找不到对应流程实例，无法写入大文本: " + bindId);
            }
        }

        List<String> created = new ArrayList<>();
        List<String> updated = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (ToolSeed seed : toolSeeds) {
            BO existing = SDK.getBOAPI()
                    .query(McpBoFields.DEFINITION_BO, true)
                    .addQuery("BINDID =", bindId)
                    .addQuery(McpBoFields.ACTION_CODE + " =", seed.actionCode())
                    .detail();
            if (expected != null && ((existing != null) != (expected.findByActionCode(seed.actionCode()) != null)
                    || existing != null && !McpCapabilityRepository.enabled(existing)))
                throw new McpServiceException("SYNC_STALE", "工具状态已改变，请重新预览");
            if (existing != null) {
                if (!sameDefinition(existing, seed)) {
                    BO patch = new BO();
                    patch.setId(text(existing.getId()));
                    // INPUT_SCHEMA 是大文本，update 必须带 bindId + processDefId。
                    patch.setBindId(bindId);
                    patch.setProcessDefId(text(existing.getProcessDefId()).isEmpty()
                            ? TOOLSET_PROCESS_DEF_ID : text(existing.getProcessDefId()));
                    patch.set(McpBoFields.TOOL_NAME, seed.toolName());
                    patch.set(McpBoFields.TOOL_DESCRIPTION, seed.description());
                    patch.set(McpBoFields.INPUT_SCHEMA, seed.inputSchema());
                    patch.set(McpBoFields.OUTPUT_SCHEMA, seed.outputSchema());
                    patch.set(McpBoFields.READ_ONLY, seed.readOnly() ? "1" : "0");
                    patch.set(McpBoFields.DESTRUCTIVE, seed.destructive() ? "1" : "0");
                    patch.set(McpBoFields.OPEN_WORLD, seed.openWorld() ? "1" : "0");
                    if(expected==null && seed.actionCode().startsWith("app."))patch.set(McpBoFields.TIMEOUT_SECONDS,300);
                    patch.set(McpBoFields.IDEMPOTENT, seed.idempotent() ? "1" : "0");
                    patch.set(McpBoFields.SORT_NO, seed.sortNo());
                    SDK.getBOAPI().update(McpBoFields.DEFINITION_BO, patch);
                    updated.add(seed.actionCode());
                } else {
                    skipped.add(seed.actionCode());
                }
                continue;
            }
            BO row = new BO();
            row.set(McpBoFields.ACTION_CODE, seed.actionCode());
            row.set(McpBoFields.TOOL_NAME, seed.toolName());
            row.set(McpBoFields.TOOL_DESCRIPTION, seed.description());
            row.set(McpBoFields.TOOL_VERSION, "1");
            row.set(McpBoFields.ENABLED, "1");
            row.set(McpBoFields.INPUT_SCHEMA, seed.inputSchema());
            row.set(McpBoFields.OUTPUT_SCHEMA, seed.outputSchema());
            row.set(McpBoFields.READ_ONLY, seed.readOnly() ? "1" : "0");
            row.set(McpBoFields.DESTRUCTIVE, seed.destructive() ? "1" : "0");
            row.set(McpBoFields.IDEMPOTENT, seed.idempotent() ? "1" : "0");
            row.set(McpBoFields.OPEN_WORLD, seed.openWorld() ? "1" : "0");
            row.set(McpBoFields.PERMISSION_CODE, "");
            row.set(McpBoFields.MAX_PAGE_SIZE, 100);
            row.set(McpBoFields.TIMEOUT_SECONDS,seed.actionCode().startsWith("app.")?300:20);
            row.set(McpBoFields.SORT_NO, seed.sortNo());
            row.set(McpBoFields.REMARK, "由 seed_modeling_tools 录入");
            SDK.getBOAPI().create(McpBoFields.DEFINITION_BO, row, instance, user);
            created.add(seed.actionCode());
        }

        // 🔴 改了工具行就必须重算发布版校验和。
        //
        // 上面的 updated 分支直接改 DEFINITION_BO 的行，但发布版的 RELEASE_CHECKSUM
        // 仍是旧值。McpCapabilityRepository 加载已发布版时会比对校验和，不一致就抛
        // CHECKSUM_MISMATCH 拒绝加载——即 seeder 改完工具后整个工具集**不可用**，
        // 只能人工补签恢复。这里加载一次快照、重算并回写。
        String resealedChecksum = "";
        // 只有「已存在发布版被改动」才需要补签：新建发布版的校验和本为空，
        // 加载时会跳过比对（见 McpCapabilityRepository.verifyChecksum）。
        if (release != null && (!updated.isEmpty() || !created.isEmpty())) {
            McpCapabilitySnapshot snapshot = repository.loadSnapshot(release);
            resealedChecksum = McpChecksumService.compute(
                    snapshot.version(), snapshot.capabilities());
            BO seal = new BO();
            seal.setId(text(release.getId()));
            seal.set(McpBoFields.RELEASE_CHECKSUM, resealedChecksum);
            SDK.getBOAPI().update(McpBoFields.RELEASE_BO, seal);
            repository.invalidate();
        com.awspaas.user.apps.tools.mcpserver.McpApplication.invalidateCapabilities();
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("bindId", bindId);
        result.put("createdRelease", createdRelease);
        result.put("created", created);
        result.put("updated", updated);
        result.put("skipped", skipped);
        if (!resealedChecksum.isEmpty()) {
            result.put("resealedChecksum", resealedChecksum);
        }
        return result;
    }

    private static boolean sameDefinition(BO row, ToolSeed seed) {
        return text(row.get(McpBoFields.TOOL_NAME)).equals(seed.toolName())
                && text(row.get(McpBoFields.TOOL_DESCRIPTION)).equals(seed.description())
                && text(row.get(McpBoFields.INPUT_SCHEMA)).equals(seed.inputSchema())
                && text(row.get(McpBoFields.OUTPUT_SCHEMA)).equals(seed.outputSchema())
                && ("1".equals(text(row.get(McpBoFields.READ_ONLY))) == seed.readOnly())
                && ("1".equals(text(row.get(McpBoFields.DESTRUCTIVE))) == seed.destructive())
                && ("1".equals(text(row.get(McpBoFields.OPEN_WORLD))) == seed.openWorld())
                && ("1".equals(text(row.get(McpBoFields.IDEMPOTENT))) == seed.idempotent())
                && String.valueOf(seed.sortNo()).equals(text(row.get(McpBoFields.SORT_NO)));
    }

    // ------------------------------------------------------------ 清理

    private static Map<String, Object> cleanPlans(UserContext user, String before, String createdBy) {
        Timestamp cutoff = cutoff(before);
        String creator = createdBy == null ? "" : createdBy.trim();
        List<BO> rows = SDK.getBOAPI().query(ModelBoFields.PLAN_BO, false).list();
        int removedRows = 0;
        int removedInstances = 0;
        int skipped = 0;
        List<String> failed = new ArrayList<>();
        for (BO row : rows) {
            String id = text(row.get("ID"));
            String bindId = text(row.getBindId());
            if (!creator.isEmpty() && !creator.equals(text(row.get("CREATEDBY")))) {
                skipped++;
                continue;
            }
            Object createdAt = row.get("CREATEDATE");
            if (createdAt instanceof java.util.Date created && created.after(cutoff)) {
                skipped++;
                continue;
            }
            try {
                if (!id.isEmpty()) {
                    SDK.getBOAPI().remove(ModelBoFields.PLAN_BO, id);
                    removedRows++;
                }
                if (!bindId.isEmpty()) {
                    ProcessInstance instance = SDK.getProcessQueryAPI().detailById(bindId);
                    if (instance != null && SDK.getProcessAPI().delete(instance, user)) {
                        removedInstances++;
                    }
                }
            } catch (RuntimeException e) {
                failed.add(id + ": " + e.getMessage());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("removedRows", removedRows);
        result.put("removedInstances", removedInstances);
        result.put("skipped", skipped);
        result.put("cutoff", cutoff.toString());
        result.put("createdByFilter", creator.isEmpty() ? "(不限)" : creator);
        result.put("failed", failed);
        return result;
    }

    /** 把 {@code yyyy-MM-dd} 解析为当天 23:59:59 的时间点；未传则拒绝，避免整表清空。 */
    /**
     * 按时间窗清理幂等键表。和计划表一样必须显式传 {@code before=yyyy-MM-dd}。
     */
    private static Map<String, Object> cleanIdempotency(String before) {
        Timestamp limit = cutoff(before);
        List<BO> rows = SDK.getBOAPI().query(McpBoFields.IDEMPOTENCY_BO).list();
        int removed = 0;
        int skipped = 0;
        List<String> failed = new ArrayList<>();
        for (BO row : rows) {
            Object createdAt = row.get("CREATEDATE");
            if (createdAt instanceof java.util.Date date && date.after(limit)) {
                skipped++;
                continue;
            }
            String id = row.getString("ID");
            try {
                SDK.getBOAPI().remove(McpBoFields.IDEMPOTENCY_BO, id);
                removed++;
            } catch (RuntimeException exception) {
                failed.add(id + ": " + exception.getMessage());
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("removedRows", removed);
        result.put("skipped", skipped);
        result.put("cutoff", limit.toString());
        result.put("failed", failed);
        return result;
    }

    private static Timestamp cutoff(String before) {
        String value = before == null ? "" : before.trim();
        if (value.isEmpty()) {
            throw new McpServiceException(
                    "CLEANUP_WINDOW_REQUIRED",
                    "清理计划必须传 before=yyyy-MM-dd，只删除该日期及之前创建的计划");
        }
        try {
            java.text.SimpleDateFormat format = new java.text.SimpleDateFormat("yyyy-MM-dd");
            format.setLenient(false);
            java.util.Calendar calendar = java.util.Calendar.getInstance();
            calendar.setTime(format.parse(value));
            calendar.set(java.util.Calendar.HOUR_OF_DAY, 23);
            calendar.set(java.util.Calendar.MINUTE, 59);
            calendar.set(java.util.Calendar.SECOND, 59);
            return new Timestamp(calendar.getTimeInMillis());
        } catch (java.text.ParseException e) {
            throw new McpServiceException("INVALID_ARGUMENT", "before 必须是 yyyy-MM-dd 格式", e);
        }
    }

    private static ProcessInstance createMaintenanceInstance(UserContext user, String title) {
        try {
            return SDK.getProcessAPI().createBOProcessInstance(
                    TOOLSET_PROCESS_DEF_ID, user.getUID(), title);
        } catch (AWSAPIException e) {
            throw new McpServiceException(
                    "MAINTENANCE_INSTANCE_FAILED",
                    "无法创建工具集维护实例: " + e.getMessage(), e);
        }
    }

    static List<ToolSeed> seeds() {
        List<ToolSeed> seeds = new ArrayList<>();
        seeds.add(new ToolSeed(
                "process.version.list", "list_process_versions", 56, true, true,
                "管理员按具体流程定义 ID 查询同谱系各版及未办结数量。状态 1 运行、0 设计、-1 停用。无运行版时 runningProcessDefId 为空。",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\",\"minLength\":1}},\"required\":[\"processDefId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"appId\":{\"type\":\"string\",\"minLength\":1},\"versionId\":{\"type\":\"string\",\"minLength\":1},\"processGroupId\":{\"type\":\"string\",\"minLength\":1},\"runningProcessDefId\":{\"type\":\"string\"},\"maxVersionNo\":{\"type\":\"integer\"},\"maxMinorVersion\":{\"type\":\"integer\"},\"supportsMinor\":{\"type\":\"boolean\"},\"versions\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\",\"minLength\":1},\"versionNo\":{\"type\":\"integer\"},\"minorVersion\":{\"type\":\"integer\"},\"versionStatus\":{\"type\":\"integer\"},\"unfinishedCount\":{\"type\":\"integer\"},\"countError\":{\"type\":\"string\",\"minLength\":1}},\"required\":[\"processDefId\",\"versionNo\",\"minorVersion\",\"versionStatus\"]}},\"draftIds\":{\"type\":\"array\",\"items\":{\"type\":\"string\",\"minLength\":1}},\"knownUnfinished\":{\"type\":\"integer\"},\"countsComplete\":{\"type\":\"boolean\"}},\"required\":[\"appId\",\"versionId\",\"processGroupId\",\"runningProcessDefId\",\"maxVersionNo\",\"maxMinorVersion\",\"supportsMinor\",\"versions\",\"draftIds\",\"knownUnfinished\",\"countsComplete\"]}"));
        seeds.add(new ToolSeed(
                "process.version.create_draft", "create_process_draft", 57, false, false,
                "管理员从运行版或唯一初始设计版复制草稿，不发布。先查版本列表，传最大主版本号和次版本号（默认 0），increment 默认 major。结果未知先回查，禁止自动重试。",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\",\"minLength\":1},\"expectedMaxVersionNo\":{\"type\":\"integer\"},\"expectedMaxMinorVersion\":{\"type\":\"integer\"},\"increment\":{\"type\":\"string\",\"enum\":[\"major\",\"minor\"]}},\"required\":[\"processDefId\",\"expectedMaxVersionNo\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"appId\":{\"type\":\"string\",\"minLength\":1},\"versionId\":{\"type\":\"string\",\"minLength\":1},\"processGroupId\":{\"type\":\"string\",\"minLength\":1},\"runningProcessDefId\":{\"type\":\"string\"},\"maxVersionNo\":{\"type\":\"integer\"},\"maxMinorVersion\":{\"type\":\"integer\"},\"supportsMinor\":{\"type\":\"boolean\"},\"versions\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\",\"minLength\":1},\"versionNo\":{\"type\":\"integer\"},\"minorVersion\":{\"type\":\"integer\"},\"versionStatus\":{\"type\":\"integer\"},\"unfinishedCount\":{\"type\":\"integer\"},\"countError\":{\"type\":\"string\",\"minLength\":1}},\"required\":[\"processDefId\",\"versionNo\",\"minorVersion\",\"versionStatus\"]}},\"draftIds\":{\"type\":\"array\",\"items\":{\"type\":\"string\",\"minLength\":1}},\"knownUnfinished\":{\"type\":\"integer\"},\"countsComplete\":{\"type\":\"boolean\"},\"draftProcessDefId\":{\"type\":\"string\",\"minLength\":1},\"verified\":{\"type\":\"boolean\"},\"published\":{\"type\":\"boolean\"}},\"required\":[\"appId\",\"versionId\",\"processGroupId\",\"runningProcessDefId\",\"maxVersionNo\",\"maxMinorVersion\",\"supportsMinor\",\"versions\",\"draftIds\",\"knownUnfinished\",\"countsComplete\",\"draftProcessDefId\",\"verified\",\"published\"]}"));
        seeds.add(new ToolSeed(
                "model.impact", "model_impact", 23, true, true,
                "管理员只读查询 BO 或字段在所属应用的变更影响。先查 coverage、fieldExists，区分配置引用与待复核的脚本、事件及自定义来源。",
                "{\"type\":\"object\",\"properties\":{\"boName\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128,\"description\":\"已有 BO 完整实体名，如 BO_EU_S7BUY_DOC\"},\"fieldName\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128,\"description\":\"可选单字段名。省略时按整个 BO 查。字段不存在时返回 fieldExists=false，请核对拼写或拟新增列。\"}},\"required\":[\"boName\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"target\":{\"type\":\"object\"},\"forms\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"绑定和间接使用的表单。references 为配置引用，review 为文本线索\"},\"processes\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"相关流程各版本、节点权限、条件、待复核事件及未办结数\"},\"windows\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"直接以目标 BO 为数据源的窗口及相关列和筛选\"},\"review\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"coverage\":{\"type\":\"object\",\"description\":\"扫描范围、未覆盖项和限制，不保证动态依赖完整\"},\"constraints\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"配置中明确匹配的 BO 主外键关联\"},\"summary\":{\"type\":\"object\",\"description\":\"相关对象数、条件和权限条目数、需复核的事件挂载数\"}},\"required\":[\"target\",\"forms\",\"processes\",\"windows\",\"review\",\"coverage\",\"constraints\",\"summary\"]}"));
        seeds.add(new ToolSeed(
                "form.describe", "describe_form", 24, true, true,
                "管理员只读解析 7 PC 表单布局、主子表、组件、字典映射、规则和事件。提供表单或具体流程定义 ID；带流程时比较节点权限。脚本和 SQL 不执行、不返回原文。",
                """
                {"type":"object","properties":{"formDefId":{"type":"string","minLength":1,"description":"表单定义 ID。两项至少传一项；流程关联多张表单时必填。"},"processDefId":{"type":"string","minLength":1,"description":"流程具体版本 ID，省略时不解析节点权限。"}},"additionalProperties":false}
                """,
                """
                {"type":"object","properties":{"formDefId":{"type":"string"},"appId":{"type":"string"},"title":{"type":"string"},"clientType":{"type":"string"},"checksum":{"type":"string"},"boChecksums":{"type":"object"},"layout":{"type":"array","items":{"type":"object"}},"tables":{"type":"array","items":{"type":"object"}},"rules":{"type":"array","items":{"type":"object"}},"scripts":{"type":"array","items":{"type":"object"}},"bindings":{"type":"array","items":{"type":"object"}},"issues":{"type":"array","items":{"type":"object"}},"process":{"type":"object","properties":{"nodes":{"type":"array","items":{"type":"object"}},"fieldDifferences":{"type":"array","items":{"type":"object"}},"accessVaries":{"type":"boolean"}}}},"required":["formDefId","appId","clientType","checksum","boChecksums","layout","tables","rules","scripts","bindings","issues"]}
                """));
        seeds.add(new ToolSeed(
                "process.describe", "describe_process", 25, true, true,
                "管理员只读解析指定流程版本，返回静态审批路径、办理规则、表单权限、审核菜单、事件和配置问题。修改前先检查 issues、complete 和 truncated。",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\",\"minLength\":1,\"description\":\"具体流程定义 ID，不是流程组或实例 ID\"},\"maxPaths\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":128,\"description\":\"正向路径展开上限，默认 32。截断后仍返回节点与连线。\"}},\"required\":[\"processDefId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\"},\"processName\":{\"type\":\"string\"},\"appId\":{\"type\":\"string\"},\"versionId\":{\"type\":\"string\"},\"versionNo\":{\"type\":\"integer\"},\"minorVersion\":{\"type\":\"integer\"},\"versionStatus\":{\"type\":\"integer\"},\"processGroupId\":{\"type\":\"string\"},\"runningProcessDefId\":{\"type\":\"string\"},\"checksum\":{\"type\":\"string\"},\"processEvents\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"nodes\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"任务、网关与信号等待，含路由、表单权限、审核菜单和事件\"},\"flows\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"按 from 和 to 关联节点，order 为同网关出线的优先次序\"},\"issues\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"pathAnalysis\":{\"type\":\"object\",\"properties\":{\"scope\":{\"type\":\"string\"},\"complete\":{\"type\":\"boolean\"},\"truncated\":{\"type\":\"boolean\"},\"maxPaths\":{\"type\":\"integer\"},\"paths\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}}},\"required\":[\"scope\",\"complete\",\"truncated\",\"maxPaths\",\"paths\"]},\"formCatalog\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"表单与主子表、BO 字段标题对照，仅含设计元数据\"}},\"required\":[\"processDefId\",\"processName\",\"appId\",\"versionId\",\"versionNo\",\"versionStatus\",\"processGroupId\",\"runningProcessDefId\",\"checksum\",\"processEvents\",\"nodes\",\"flows\",\"issues\",\"pathAnalysis\",\"formCatalog\"]}"));
        seeds.add(new ToolSeed(
                "model.list", "model_list", 10, true, true,
                "列出 BO、FORM、PROCESS 模型。",
                """
                {"type":"object","properties":{"modelType":{"type":"string","enum":["BO","FORM","PROCESS","DW"],"description":"模型类型。留空表示三类都列。"},"appId":{"type":"string","description":"应用 ID。留空表示全部应用。"}},"additionalProperties":false}""",
                """
                {"type":"object","properties":{"count":{"type":"integer"},"models":{"type":"array","items":{"type":"object","properties":{"modelType":{"type":"string"},"modelId":{"type":"string"},"name":{"type":"string"},"title":{"type":"string"},"version":{"type":"string"},"updateTime":{"type":"string"},"appId":{"type":"string"},"categoryName":{"type":"string"}}}}},"required":["count","models"]}
                """));
        seeds.add(new ToolSeed(
                "model.discover", "model_discover", 20, true, true,
                "读取模型完整快照与基线摘要。流程返回内容为设计器 define（画布 JSON）的 object 形态，format 为 define-json。",
                """
                {"type":"object","properties":{"modelType":{"type":"string","enum":["BO","FORM","PROCESS","DW"]},"modelId":{"type":"string","description":"模型 ID。BO 也接受实体名。"}},"required":["modelType","modelId"],"additionalProperties":false}""",
                """
                {"type":"object","properties":{"modelType":{"type":"string"},"modelId":{"type":"string"},"modelName":{"type":"string"},"format":{"type":"string"},"version":{"type":"string"},"checksum":{"type":"string"},"content":{"type":"object"},"relatedModels":{"type":"array","items":{"type":"object"}},"readAt":{"type":"string"},"contentFormatNote":{"type":"string"}},"required":["modelType","modelId","format","checksum"]}
                """));
        seeds.add(new ToolSeed(
                "model.plan", "model_plan", 30, false, false,
                "生成 BO、表单、流程和 7 数据视图计划。流程草稿支持 insertApproval 加审、updateApprovalTiers 调档。DW 默认 CREATE。",
                """
                {"type":"object","properties":{"modelType":{"type":"string","enum":["BO","FORM","PROCESS","DW"]},"modelId":{"type":"string","description":"BO/FORM/PROCESS及DW UPDATE必填；DW CREATE可省略，apply返回真实子视图ID。"},"operation":{"type":"string","enum":["CREATE","UPDATE","DELETE"],"description":"DW省略默认CREATE，其余省略默认UPDATE。DW不支持DELETE。"},"mode":{"type":"string","enum":["DRAFT","PUBLISH"],"default":"DRAFT","description":"PUBLISH 仅 PROCESS 可用：保存后发布为运行版。"},"desiredContent":{"type":"object","description":"管理员 PROCESS UPDATE DRAFT 可单独传 insertApproval:{afterTaskId,title,uid} 或 {afterTaskId,amountField,tiers:[{title,uid,minAmount}]}，限横向单线同表单、下游只读。按 taskId 修改 updateApprovalTiers:[{taskId,minAmount?,uid?}]。金额用递增十进制字符串，最多五档，先 validate 再 apply。BO TABLE:{appId,name,title,fields[]}，UPDATE默认保留未提字段；replaceFields=true才显式整表替换。BO VIEW CREATE:{appId,name,categoryName,entityType:VIEW,viewSql}，title默认name，本地COMMON视图字段从SQL推导，UPDATE可只传{viewSql}，不传fields/items。FORM CREATE:{appId,categoryName,title,boName,fields[],grids?}；UPDATE为部分修改，省略字段/子表/布局/脚本/规则默认保留，可不重复appId/title/boName。fields[].type推断组件；已有字段不隐式删改类型/长度。PROCESS:{appId,title,tasks[]}，空应用尚需现有流程骨架或完整elements定义。 tasks每项{title,route?,sign?,loopCardinality?,completionCondition?,firstReceive?,collaboration:{transfer?:boolean,addSign?:boolean,manageParticipants?:boolean}?,formId?,branch?,executionListeners?}；route可用claimRole:{type:claimRole,roleId}，独立等待项为{title,signalWait:{name}}，固定按当前实例关联；流程级executionListeners仅PROCESS_*，节点级TASK/FORM/ACTIVITY_*，每项{event,clazz}；sign=parallel并签|sequential串签；collaboration单人转办/加签，或固定2–100人全员并签sign=parallel单开manageParticipants，初始人数默认按users；不混用比例、角色认领、抢先接收、分支等待、退回；branch={type:exclusive|inclusive|parallel,paths:[{label?,condition?,default?:boolean,tasks[]}]}；exclusive/inclusive最多两层，路径内人工任务再声明branch，不能混用并行嵌套或跨层退回。分流前人工任务可传menuActions:[菜单名,...]，第一项默认，路径condition:{scope:USER_COMMENT,field:本节点菜单名}，办理显式传outcome；申请人起草后的一组parallel或inclusive路径内单人任务可配branchReturn:start，生成退回申请并按本图清理兄弟任务及连线，所有任务限creator或固定单人；排他/包容建议保留一条无条件default:true兜底，最多一条；并行至少两路且不设条件或默认线。condition={scope:BO_DATA|PROCESS_INST_DATA|TASK_INST_DATA|USER_COMMENT,field,fieldTitle?,op,value,boName}。 DW:{formId}普通台账或{processDefId}流程视图；可选columns/rangeField/sort/pageSize/finishedOnly/instanceIds/normalEndOnly/requiredValueField/sumFields；UPDATE仅传columns/rangeField/sort/pageSize/sumFields，省略保留。管理员建模，默认只读；普通表单视图 CREATE 可显式启用 maintenance 和 allowDelete，菜单授权另配。","properties":{"indexes":{"type":"array","description":"7 实体 BO 增量索引：CREATE 随 fields，UPDATE 单独传 indexes，须先 validate，不删旧索引。","minItems":1,"maxItems":8,"items":{"type":"object","additionalProperties":false,"required":["fields"],"properties":{"fields":{"type":"array","minItems":1,"maxItems":8,"items":{"type":"string"}},"unique":{"type":"boolean","default":false},"comment":{"type":"string","maxLength":100}}}},"replaceFields":{"type":"boolean","description":"仅BO UPDATE，默认false保留未提字段。true显式整表替换，会删除未列字段，需审查迁移与确认计划。"},"allowTaskUndo":{"type":"boolean","description":"PROCESS tasks 生成时设置办理人收回开关，省略沿用原值。"},"allowProcessRevocation":{"type":"boolean","description":"PROCESS tasks 生成时设置发起人撤销，省略沿用原值。"},"tasks":{"type":"array","description":"PROCESS 接收节点 route:{type:formUser,field:APPROVER} 按同应用主表单选人员 UID 派发。PROCESS任务和信号等待清单；顺序非首人工任务可选returnAction:{name?:退回修改,target?:前序唯一节点名,resume?:boolean}，指定target默认沿线重审，resume=true须指定target且补正后直送或terminateAction:{name:终止}，不能与commentModels混用；用户任务可配置formPermissions:{readonly?:boolean,grids:[{boName,add?,remove?,reference?,saveMainBeforeAdd?,copy?,importExcel?,exportExcel?}]}控制本节点表单及子表操作。复制和 Excel 默认关闭，复制、导入须显式 add:true，仅非只读 Ajax 子表，readonly=true关闭主表修改和子表增删；字段权限可传 fieldAccess:{editable:[主表列名或子表BO.列名],hidden?:[]}，其余可见只读，不能混用 fieldPermissions。用户任务可配置executionListeners:[{event,clazz}]，等待项为{title,signalWait:{name}}；等待不配formId/route/sign/branch。分支路径内同样支持等待。","items":{"type":"object"}},"executionListeners":{"type":"array","description":"PROCESS局部流程事件注册，[{event:PROCESS_*,clazz:完整类名}]；节点事件放各tasks项内，优先局部挂载。","items":{"type":"object"}},"fields":{"type":"array","description":"FORM 主表或 Ajax 子表附件用 component:File、type:TEXT、length:512，默认单文件 10 MiB。FORM CREATE 单选人员或部门用 addressPicker:{type:user或dept,multiple?:false}，文本字段。BO/FORM业务字段。新建表单绑定已有主BO时须列全业务字段，隐藏项用isDisplay=false；更新按合并后校验。FORM每项{name,title?,type?,component?,required?,readonly?,defaultValue?,length?}。BO新字段需name/type，金额显式length=18,2，默认NUMBER长度128按整数校验；FORM至少name，新增建议明确type或component，省略按BO、模板、文本默认补齐；UPDATE按name保留id，省略字段保留。","items":{"type":"object"}},"layoutColumns":{"type":"integer","minimum":1,"maximum":3,"description":"FORM主表每行列数，省略时新建默认1、更新保留布局；子表独占一行并位于审批记录之前。"},"grids":{"type":"array","description":"FORM子表，每项{boModelId或boName,title?,fields:[{name,title?,readonly?,required?,isDisplay?}],gridSetting?}；绑定已有BO，未提子表保留。显式fields为该子表完整业务列列表，先回读以免遗漏列。","items":{"type":"object"}},"scripts":{"type":"array","description":"FORM完整脚本列表，显式替换全部原生event，[]清空；省略保留。每项{id,action,code,name?,target?}；target省略为FORM。优先用scriptPatch增量修改以保留其它绑定。","items":{"type":"object","properties":{"id":{"type":"string"},"name":{"type":"string"},"action":{"type":"string","description":"原生事件名，服务端按目标组件校验；表单支持5类生命周期，字段和子表按已核对注册表"},"code":{"type":"string","maxLength":30000},"target":{"type":"object","properties":{"type":{"type":"string","enum":["FORM","FIELD","GRID","GRID_FIELD","GRID_BUTTON"]},"fieldName":{"type":"string"},"boName":{"type":"string"},"buttonId":{"type":"string"},"buttonName":{"type":"string"}},"required":["type"],"additionalProperties":false}},"required":["id","action","code"],"additionalProperties":false}},"rules":{"type":"object","description":"FORM原生声明规则对象，支持displayRule/modifyRule/requiredRule/submitRule/calcRule数组。省略保留，{}清空；常量字段条件依赖默认补齐，复杂公式依赖需显式提供原生fields。"},"formId":{"type":"string","description":"DW来源表单，流程多表单时明确指定"},"processDefId":{"type":"string","description":"DW流程视图来源定义"},"viewType":{"type":"string","enum":["REPORT","PROCESS"]},"columns":{"type":"array","items":{"type":"string"},"description":"DW可见基础字段名，默认文本/数字/日期列及创建时间"},"rangeField":{"type":"string","description":"DW默认唯一数字列，空串明确关闭；UPDATE省略保留"},"sort":{"type":"object","properties":{"field":{"type":"string"},"direction":{"type":"string","enum":["asc","desc"]}},"additionalProperties":false},"pageSize":{"type":"integer","minimum":1,"maximum":100,"description":"DW默认15；UPDATE省略保留"},"finishedOnly":{"type":"boolean","description":"仅流程视图，默认true"},"maintenance":{"type":"boolean","description":"DW CREATE 普通视图新增和编辑，默认关闭"},"allowDelete":{"type":"boolean","description":"DW CREATE 维护视图允许删除，默认关闭"},"normalEndOnly":{"type":"boolean","description":"DW CREATE 已办结流程仅取正常结束"},"requiredValueField":{"type":"string","description":"DW CREATE 可见文本列非空"},"sumFields":{"type":"array","items":{"type":"string"},"description":"DW CREATE/UPDATE 可见数值列当页小计与总计，指定时整体替换合计列"},"instanceIds":{"type":"array","items":{"type":"string"},"description":"可选测试实例UUID范围，省略不限；不是访问授权"},"scriptPatch":{"type":"object","description":"FORM安全增量事件更新，和scripts互斥；{upsert:[{id,code?,name?,action?,target?}],removeIds:[]}。新增需action/code，默认FORM；已有id仅改code/name保留全部原绑定；重绑须明确action和target。target FIELD:{type:FIELD,fieldName}；GRID:{type:GRID,boName}；GRID_FIELD另传fieldName；GRID_BUTTON传boName及buttonId或buttonName。未提脚本/事件/未知扩展保留，空patch不清空。","properties":{"upsert":{"type":"array","items":{"type":"object","properties":{"id":{"type":"string"},"name":{"type":"string"},"action":{"type":"string","description":"原生事件名，服务端按目标组件校验；表单支持5类生命周期，字段和子表按已核对注册表"},"code":{"type":"string","maxLength":30000},"target":{"type":"object","properties":{"type":{"type":"string","enum":["FORM","FIELD","GRID","GRID_FIELD","GRID_BUTTON"]},"fieldName":{"type":"string"},"boName":{"type":"string"},"buttonId":{"type":"string"},"buttonName":{"type":"string"}},"required":["type"],"additionalProperties":false}},"required":["id"],"additionalProperties":false}},"removeIds":{"type":"array","items":{"type":"string"}}},"additionalProperties":false},"insertApproval":{"type":"object","properties":{"afterTaskId":{"type":"string","minLength":1},"title":{"type":"string","minLength":1},"uid":{"type":"string","minLength":1},"amountField":{"type":"string","minLength":1},"tiers":{"type":"array","minItems":1,"maxItems":5,"items":{"type":"object","properties":{"title":{"type":"string","minLength":1},"uid":{"type":"string","minLength":1},"minAmount":{"type":"string","minLength":1,"description":"正十进制字符串，最多两位小数，且不超过 BO 精度"}},"required":["title","uid","minAmount"],"additionalProperties":false}}},"required":["afterTaskId"],"additionalProperties":false},"updateApprovalTiers":{"type":"array","minItems":1,"maxItems":5,"items":{"type":"object","properties":{"taskId":{"type":"string","minLength":1},"minAmount":{"type":"string","minLength":1,"description":"正十进制字符串，最多两位小数，且不超过 BO 精度"},"uid":{"type":"string","minLength":1}},"required":["taskId"],"additionalProperties":false}},"layoutRows":{"type":"array","description":"FORM显式PC行布局，[[{field:字段名,span:1至24}],[{grid:子表BO名,span:24}]]；span默认24，每行合计不超过24。全部业务字段及子表各出现一次，子表独占行。与layoutColumns互斥；移动端按顺序单列。暂不重排已有页签/分组容器。","items":{"type":"array","items":{"type":"object","properties":{"field":{"type":"string"},"grid":{"type":"string"},"span":{"type":"integer","minimum":1,"maximum":24}},"additionalProperties":false}}}}}},"required":["modelType"],"additionalProperties":false}""",
                """
                {"type":"object","properties":{"planId":{"type":"string"},"status":{"type":"string"},"modelType":{"type":"string"},"modelId":{"type":"string"},"operation":{"type":"string"},"baseVersion":{"type":"string"},"baseChecksum":{"type":"string"},"desiredChecksum":{"type":"string"},"changes":{"type":"array","items":{"type":"object"}},"impact":{"type":"object"},"warnings":{"type":"array","items":{"type":"string"}},"requiresConfirmation":{"type":"boolean"},"confirmToken":{"type":"string"},"applySupported":{"type":"boolean"},"joint":{"type":"object","description":"FORM 计划的 Form/BO 联合计划：baseSnapshots/desiredSnapshots/changes(带 modelType)/references/impact。"},"resolvedContent":{"type":"object","description":"流程加审返回新增节点和档位，调档返回变化明细。DW返回完整默认配置或before/target"}},"required":["planId","status"]}"""));
        seeds.add(new ToolSeed(
                "model.validate", "model_validate", 40, false, true,
                "重读模型基线并校验计划；DW同时核对来源BO字段、窗口基线和同名占用，DW需管理员。",
                """
                {"type":"object","properties":{"planId":{"type":"string","description":"model.plan 返回的计划 ID。"}},"required":["planId"],"additionalProperties":false}
                """,
                """
                {"type":"object","properties":{"planId":{"type":"string"},"status":{"type":"string"},"baseChecksum":{"type":"string"},"currentChecksum":{"type":"string"},"errors":{"type":"array","items":{"type":"string"}},"warnings":{"type":"array","items":{"type":"string"}},"verifiedAt":{"type":"string"}},"required":["planId","status"]}
                """));
        seeds.add(new ToolSeed(
                "model.apply", "model_apply", 50, false, false,
                "按计划写入或删除 FORM/BO/PROCESS；FORM 可同时新建 BO，PROCESS 走设计器 define 保存（mode=PUBLISH 时保存后发布为运行版），保存后回读校验。",
                """
                {"type":"object","properties":{"planId":{"type":"string","description":"model.plan 返回的计划 ID。"},"confirmToken":{"type":"string","description":"计划要求确认时传 model.plan 返回的令牌。"}},"required":["planId"],"additionalProperties":false}
                """,
                """
                {"type":"object","properties":{"planId":{"type":"string"},"status":{"type":"string"},"operation":{"type":"string"},"modelType":{"type":"string"},"modelId":{"type":"string"},"saved":{"type":"boolean"},"deleted":{"type":"boolean"},"published":{"type":"boolean"},"boAction":{"type":"string"},"models":{"type":"array","items":{"type":"object"}},"errors":{"type":"array","items":{"type":"string"}},"warnings":{"type":"array","items":{"type":"string"}},"verifiedAt":{"type":"string"}},"required":["planId","status"]}
                """));
        // ---- 运行态：启动实例 / 办理任务 ----
        //
        // 建模只保证"画得出来"，这两个工具负责"跑得起来"：
        // 启动 → 查待办 → 办理 → 回读流转结果。
        seeds.add(new ToolSeed(
                "process.start.check", "check_start_permission", 55, true, true,
                "检查当前账户的启动权限。canStart 为权限结果，有权限时另看 SDK 选版 sdkProcessDefId 和 versionMatched。",
                """
                {"type":"object","properties":{"processDefId":{"type":"string"}},"required":["processDefId"],"additionalProperties":false}
                """,
                """
                {"type":"object","properties":{"processDefId":{"type":"string"},"uid":{"type":"string"},"canStart":{"type":"boolean"},"sdkProcessDefId":{"type":"string"},"versionMatched":{"type":"boolean"},"versionError":{"type":"string"}},"required":["canStart"]}
                """));
        seeds.add(new ToolSeed(
                "process.start.grant", "grant_start_permission", 58, false, false,
                "授予流程启动权限。流程发布后必须授权才能启动实例，否则报「没有启动权限」。",
                """
                {"type":"object","properties":{"appId":{"type":"string","description":"应用 ID，如 com.example.app。"},"processDefId":{"type":"string","description":"流程定义 ID。"},"securityGroupIds":{"type":"array","items":{"type":"string"},"description":"权限组 ID 列表。留空则自动授予「管理员组」。"},"categoryName":{"type":"string","description":"权限组分类，默认「系统」。"}},"required":["appId","processDefId"],"additionalProperties":false}
                """,
                """
                {"type":"object","properties":{"processDefId":{"type":"string"},"resourceType":{"type":"string"},"securityGroupIds":{"type":"array","items":{"type":"string"}},"securityGroups":{"type":"array","items":{"type":"object"}},"granted":{"type":"boolean"},"verified":{"type":"boolean"},"acList":{"type":"array","items":{"type":"object"}}},"required":["processDefId","granted"]}
                """));
        seeds.addAll(RuntimeToolSeeds.seeds());
        seeds.addAll(RecallToolSeeds.seeds());
        seeds.addAll(AppLifecycleToolSeeds.seeds());
        seeds.addAll(DictionaryToolSeeds.seeds());
        seeds.addAll(OrgToolSeeds.seeds());
        seeds.addAll(DiagnosticToolSeeds.seeds());
        seeds.addAll(BusinessToolSeeds.seeds());
        seeds.add(new ToolSeed(
                "org.bootstrap", "org_bootstrap", 80, false, false,
                "创建测试用组织架构：公司→部门→角色→用户。deptLeader 等参与者路由依赖组织数据，"
                        + "没有部门主管时任务解析为空、流程会卡住。测试前先跑一次这个工具。已存在的公司/部门会复用。",
                """
                {"type":"object","properties":{"companyName":{"type":"string","description":"公司名，默认「测试公司」。"},"deptName":{"type":"string","description":"部门名，默认「财务部」。"},"roleName":{"type":"string","description":"角色名，默认「普通员工」。createUser 的 roleId 必须指向真实角色。"},"roleCategory":{"type":"string","description":"角色分类，默认「未分类」。"},"users":{"type":"array","description":"要创建的用户列表。","items":{"type":"object","properties":{"uid":{"type":"string","description":"账号，如 zhangsan。"},"name":{"type":"string","description":"姓名，默认同账号。"}},"required":["uid"]}}},"required":[],"additionalProperties":false}
                """,
                """
                {"type":"object","properties":{"companyId":{"type":"string"},"deptId":{"type":"string"},"roleId":{"type":"string"},"users":{"type":"array","items":{"type":"object"}},"steps":{"type":"array","items":{"type":"string"}}},"required":["companyId","deptId"]}
                """));
        return seeds;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    record ToolSeed(
            String actionCode,
            String toolName,
            int sortNo,
            boolean readOnly,
            boolean idempotent,
            String description,
            String inputSchema,
            String outputSchema) {
        boolean destructive(){return Set.of("task.claim","task.collaborate","form.grid.remove").contains(actionCode) || actionCode.startsWith("app.") && !Set.of("app.get","app.create","app.plugin_listener.get").contains(actionCode);}
        boolean openWorld(){return Set.of("app.restart","app.distribute","app.install","app.upgrade","app.plugin_listener.set").contains(actionCode);}
    }
}
