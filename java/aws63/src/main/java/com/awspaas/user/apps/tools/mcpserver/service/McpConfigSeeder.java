package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.engine.BO;
import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bpmn.engine.cache.ProcessDefCache;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.exception.AWSAPIException;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.config.McpBoFields;
import com.awspaas.user.apps.tools.mcpserver.config.McpProcesses;
import com.awspaas.user.apps.tools.mcpserver.config.ModelBoFields;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilitySnapshot;
import com.awspaas.user.apps.tools.mcpserver.repository.McpCapabilityRepository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 运维入口：录入建模工具定义、按时间窗清理建模计划、复位大文本存储开关。
 *
 * <p>必须显式传 {@code confirm}，且只接受预定义动作，不接收任意 BO 名、字段名或 SQL。
 * 清理计划与幂等键表都必须有 {@code before} 时间窗，避免误删正式数据。
 */
public final class McpConfigSeeder {

    public static final String CMD =
            "com.awspaas.user.apps.tools.mcpserver_seed_modeling_tools";

    /**
     * 工具集发布表的维护视图流程定义。
     *
     * <p>🔴 该 id 是「每套环境一个固定值」，6.3GA 与 6.4/7.x 不同，
     * 集中定义在 {@link McpProcesses#TOOLSET}，不要在本类里另写字面量。</p>
     */
    private static final String TOOLSET_PROCESS_DEF_ID = McpProcesses.TOOLSET;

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
        if (user == null || !SDK.getPermAPI().isSystemAdministrator(user.getUID()))
            throw new McpServiceException("FORBIDDEN", "工具定义维护需要管理员会话");
        String action = confirm == null ? "" : confirm.trim();
        if (CONFIRM_CLEAN.equals(action)) {
            return cleanPlans(user, before, createdBy);
        }
        if (CONFIRM_SEED.equals(action)) {
            return seedTools(user);
        }
        if ("SEED_MODEL_IMPACT".equals(action)) {
            ProcessVersions63.requireAdmin(user);
            return seedTools(user,"model.impact");
        }
        if ("SEED_FORM_DESCRIBE".equals(action)) {
            ProcessVersions63.requireAdmin(user);
            return seedTools(user,"form.describe");
        }
        if ("SEED_PROCESS_DESCRIBE".equals(action)) {
            ProcessVersions63.requireAdmin(user);
            return seedTools(user,"process.describe");
        }
        if ("SEED_VERSION_DRAFT".equals(action)) {
            ProcessVersions63.requireAdmin(user);
            return seedTools(user,"process.version.list","process.version.create_draft","model.plan");
        }
        if ("SEED_VERSION_CHECK".equals(action)) {
            FormScripts63.requireDesigner(user);
            return seedTools(user, "process.start.check");
        }
        if ("SEED_SIGNAL_TOOLS".equals(action)) {
            FormScripts63.requireDesigner(user);
            return seedTools(user,"model.plan","process.status.get");
        }
        if ("SEED_BRANCH_TOOLS".equals(action)) {
            FormScripts63.requireDesigner(user);
            return seedTools(user,"model.plan");
        }
        if ("SEED_MULTI_TOOLS".equals(action)) {
            FormScripts63.requireDesigner(user);
            return seedTools(user,"model.plan","task.list.mine","process.status.get","task.claim");
        }
        if ("SEED_COLLABORATION_TOOLS".equals(action)) {
            FormScripts63.requireDesigner(user);
            return seedTools(user,"model.plan","task.list.mine","process.status.get","task.collaborate");
        }
        if ("SEED_RECALL_TOOLS".equals(action)) {
            FormScripts63.requireDesigner(user);
            return seedTools(user, "model.plan", "task.complete", "process.status.get", "task.undo", "process.revoke");
        }
        if ("SEED_RETURN_TOOLS".equals(action)) {
            FormScripts63.requireDesigner(user);
            return seedTools(user, "model.plan", "task.complete", "process.status.get");
        }
        if ("SEED_GRID_DICTIONARY_TOOLS".equals(action)) {
            FormScripts63.requireDesigner(user);
            return seedTools(user, "form.grid_dictionary.configure");
        }
        if ("SEED_GRID_TOOLS".equals(action)) {
            FormScripts63.requireDesigner(user);
            return seedTools(user, "model.plan", "form.source");
        }
        if ("SEED_FORM_EVENT_TOOLS".equals(action)) {
            FormScripts63.requireDesigner(user);
            return seedTools(user, "model.plan");
        }
        if ("SEED_ATTACHMENT_TOOLS".equals(action)) {
            FormScripts63.requireDesigner(user);
            return seedTools(user, "model.plan", "form.attachment.sample");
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
                "必须传 confirm=SEED_MODEL_IMPACT、confirm=SEED_FORM_DESCRIBE、confirm=SEED_PROCESS_DESCRIBE、confirm=SEED_VERSION_DRAFT、confirm=SEED_VERSION_CHECK、confirm=SEED_GRID_DICTIONARY_TOOLS、confirm=SEED_SIGNAL_TOOLS、confirm=SEED_BRANCH_TOOLS、confirm=SEED_MULTI_TOOLS、confirm=SEED_COLLABORATION_TOOLS、confirm=SEED_RECALL_TOOLS、confirm=SEED_RETURN_TOOLS、confirm=SEED_GRID_TOOLS、confirm=SEED_ATTACHMENT_TOOLS、confirm=SEED_FORM_EVENT_TOOLS、confirm=" + CONFIRM_SEED + "、confirm=" + CONFIRM_CLEAN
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

    // Big-text schema writes may precede a failed row update. Check the actual BO limits first.
    static void checkToolText(String field, String value, int limit) {
        if (limit > 0 && value != null && value.length() > limit)
            throw new McpServiceException("TOOL_TEXT_TOO_LONG", field + " 超过工具定义字段长度 " + limit);
    }

    private static void preflightToolText(List<String> selected) {
        BOModel model = BOCache.getInstance().getModelByEntityName(McpBoFields.DEFINITION_BO);
        if (model == null || model.isDeleted()) throw new McpServiceException("MODEL_NOT_FOUND", "缺少工具定义 BO");
        for (BOItemModel field : model.getBoItems()) {
            String name=field.getName();
            if (field.isDeleted() || !"TEXT".equals(field.getColumnType()) ||
                    !(McpBoFields.TOOL_DESCRIPTION.equals(name) || McpBoFields.TOOL_NAME.equals(name) || McpBoFields.ACTION_CODE.equals(name))) continue;
            int limit=Integer.parseInt(String.valueOf(field.getLength()));
            for (ToolSeed seed : seeds()) {
                if (!selected.isEmpty() && !selected.contains(seed.actionCode())) continue;
                String value=McpBoFields.TOOL_DESCRIPTION.equals(name) ? seed.description() :
                        McpBoFields.TOOL_NAME.equals(name) ? seed.toolName() : seed.actionCode();
                checkToolText(name,value,limit);
            }
        }
    }

    private static Map<String,Object> seedTools(UserContext user,String... selectedActions) {
        List<String> selected = java.util.Arrays.asList(selectedActions);
        boolean targeted = !selected.isEmpty();
        preflightToolText(selected);
        // Validate every schema before changing any live definition/release.
        JsonSchemaService schemaValidator = new JsonSchemaService();
        for (ToolSeed seed : seeds()) {
            schemaValidator.parseObjectSchema(seed.inputSchema(), "INPUT_SCHEMA", true);
            schemaValidator.parseObjectSchema(seed.outputSchema(), "OUTPUT_SCHEMA", true);
        }
        List<BO> releases = SDK.getBOAPI()
                .query(McpBoFields.RELEASE_BO, true)
                .addQuery(McpBoFields.RELEASE_STATUS + " =", McpBoFields.STATUS_PUBLISHED)
                .list();
        BO release = releases.isEmpty() ? null : releases.get(0);
        String bindId;
        ProcessInstance instance;
        boolean createdRelease = false;
        if (targeted && release == null) throw new McpServiceException("RELEASE_NOT_FOUND","请先初始化工具集");
        if (release == null) {
            instance = createMaintenanceInstance(user, "MCP 工具集发布");
            BO row = new BO();
            row.set(McpBoFields.RELEASE_VERSION, RELEASE_VERSION);
            row.set(McpBoFields.RELEASE_STATUS, McpBoFields.STATUS_PUBLISHED);
            row.set(McpBoFields.RELEASE_DESCRIPTION, RELEASE_DESCRIPTION);
            row.set(McpBoFields.RELEASE_CHECKSUM, "");
            row.set(McpBoFields.PUBLISHED_BY, user.getUID());
            row.set(McpBoFields.PUBLISHED_AT, Timestamp.from(Instant.now()));
            // 🔴 必须带流程实例：BINDID 就是实例 id，大文本字段依赖它。
            // 早期用随机 UUID 兜底会让「看起来建成功、大文本却写不进」极难排查。
            SDK.getBOAPI().create(McpBoFields.RELEASE_BO, row, instance, user);
            bindId = instance.getId();
            createdRelease = true;
        } else {
            bindId = text(release.getBindId());
            // 已存在发布行：尝试解析它绑定的流程实例。
            //
            // 6.3GA 排障记录：早期在「维护流程不存在」时用随机 UUID 充当 BINDID
            // 建过发布行。这种行看着有 BINDID，但 detailById 查不到实例，
            // 结果大文本仍然写不进去，且报错是 WorkFlowBigText 的 NPE，
            // 完全指不到「BINDID 是假的」这个真实原因。
            //
            // 处置：解析不到实例时，就地用真实维护流程重建该行的实例并回写 BINDID。
            ProcessInstance found = null;
            if (!bindId.isEmpty()) {
                try {
                    found = SDK.getProcessQueryAPI().detailById(bindId);
                } catch (RuntimeException ignored) {
                    // 非流程 BINDID 会抛异常，按「无实例」处理。
                }
            }
            if (found == null && targeted) throw new McpServiceException("RELEASE_NOT_FOUND", "定向发布需要有效维护实例");
            if (found == null) {
                ProcessInstance rebuilt = createMaintenanceInstance(user, "MCP 工具集发布");
                bindId = rebuilt.getId();
                BO patch = new BO();
                patch.setId(text(release.getId()));
                patch.setBindId(bindId);
                SDK.getBOAPI().update(McpBoFields.RELEASE_BO, patch);
                instance = rebuilt;
            } else {
                instance = found;
            }
        }

        List<String> created = new ArrayList<>();
        List<String> updated = new ArrayList<>();
        List<String> skipped = new ArrayList<>();
        for (ToolSeed seed : seeds()) {
            if (targeted && !selected.contains(seed.actionCode())) continue;
            BO existing = SDK.getBOAPI()
                    .query(McpBoFields.DEFINITION_BO, true)
                    .addQuery("BINDID =", bindId)
                    .addQuery(McpBoFields.ACTION_CODE + " =", seed.actionCode())
                    .detail();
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
                    patch.set(McpBoFields.IDEMPOTENT, seed.idempotent() ? "1" : "0");
                    patch.set(McpBoFields.SORT_NO, seed.sortNo());
                    if (seed.actionCode().startsWith("app.")) patch.set(McpBoFields.TIMEOUT_SECONDS, 150);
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
            row.set(McpBoFields.OPEN_WORLD, "0");
            row.set(McpBoFields.PERMISSION_CODE, "");
            row.set(McpBoFields.MAX_PAGE_SIZE, 100);
            row.set(McpBoFields.TIMEOUT_SECONDS, seed.actionCode().startsWith("app.") ? 150 : 20);
            row.set(McpBoFields.SORT_NO, seed.sortNo());
            row.set(McpBoFields.REMARK, "由 seed_modeling_tools 录入");
            try {
                if (instance == null) {
                    row.setBindId(bindId);
                    SDK.getBOAPI().create(McpBoFields.DEFINITION_BO, row, bindId, user.getUID());
                } else {
                    SDK.getBOAPI().create(McpBoFields.DEFINITION_BO, row, instance, user);
                }
            } catch (RuntimeException e) {
                // 6.3GA：大文本字段（INPUT_SCHEMA/OUTPUT_SCHEMA）由平台的
                // WorkFlowBigText 存储，必须绑定流程实例。本应用在 6.3 上没有
                // 维护流程时，写入会在 WorkFlowBigText.setBigText 抛 NPE，
                // 平台原始信息对运维毫无指向性，这里翻译成可操作的说明。
                if (isBigTextStorageFailure(e)) {
                    throw new McpServiceException(
                            "BIGTEXT_REQUIRES_WORKFLOW_VIEW",
                            "工具定义包含大文本字段（INPUT_SCHEMA/OUTPUT_SCHEMA），"
                                    + "平台要求该行绑定流程实例才能写入。6.3GA 上请先为本应用创建"
                                    + "「工具集维护」表单与维护视图（流程），再重新执行本命令。"
                                    + "当前已建好的 BO 模型可直接复用。", e);
                }
                throw e;
            }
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
        if (release != null && (!created.isEmpty() || !updated.isEmpty())) {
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
            if (createdAt instanceof java.util.Date
                    && ((java.util.Date) createdAt).after(cutoff)) {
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
            if (createdAt instanceof java.util.Date
                    && ((java.util.Date) createdAt).after(limit)) {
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

    /**
     * 用维护视图流程 {@link McpProcesses#TOOLSET} 建一个实例，为 BO 记录提供
     * BINDID——大文本字段（JSON Schema 等）依赖它才能落库。
     *
     * <p>🔴 <b>流程 id 分版本</b>：6.3GA 是 {@code obj_f93b4572...}，
     * 6.4/7.x 是 {@code obj_a0002bfa...}。抄错版本的 id 会抛
     * {@code AWSObjectNotFindException: 流程定义未找到}，报错与「id 抄错」毫无字面关联。
     * 统一从 {@link McpProcesses#TOOLSET} 取。</p>
     *
     * <p>仍保留探测：若目标环境确实没建该流程（或 id 未按环境更新），返回 {@code null}，
     * 由调用方退化为「无流程实例直接建行」。此时不含大文本的记录仍可落库，
     * 但含 BIGTEXT 的记录会失败——错误会被翻译成
     * {@code BIGTEXT_REQUIRES_WORKFLOW_VIEW} 提示。</p>
     */
    private static ProcessInstance createMaintenanceInstance(UserContext user, String title) {
        if (TOOLSET_PROCESS_DEF_ID == null || TOOLSET_PROCESS_DEF_ID.isEmpty()) {
            return null;
        }
        if (ProcessDefCache.getInstance().getModel(TOOLSET_PROCESS_DEF_ID) == null) {
            throw new McpServiceException(
                    "TOOLSET_PROCESS_NOT_LOADED",
                    "维护视图流程未加载: " + TOOLSET_PROCESS_DEF_ID
                            + "。请确认该流程已在本应用下建模；"
                            + "若刚新建，需停用/启用应用一次让平台重新扫描。");
        }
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
                "model.list", "model_list", 10, true, true,
                "列出 BO、FORM、PROCESS 和 DW 模型。DW 的 modelId 是子视图 ID。",
                "{\"type\":\"object\",\"properties\":{\"modelType\":{\"type\":\"string\",\"enum\":[\"BO\",\"FORM\",\"PROCESS\",\"DW\"],\"description\":\"模型类型。留空表示三类都列。\"},\"appId\":{\"type\":\"string\",\"description\":\"应用 ID。留空表示全部应用。\"}},\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"count\":{\"type\":\"integer\"},\"models\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"modelType\":{\"type\":\"string\"},\"modelId\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"version\":{\"type\":\"string\"},\"updateTime\":{\"type\":\"string\"},\"appId\":{\"type\":\"string\"},\"categoryName\":{\"type\":\"string\"}}}}},\"required\":[\"count\",\"models\"]}"));
        seeds.add(new ToolSeed(
                "model.discover", "model_discover", 20, true, true,
                "读取模型完整快照与基线摘要。流程返回内容为设计器 define（画布 JSON）的 object 形态，format 为 define-json。",
                "{\"type\":\"object\",\"properties\":{\"modelType\":{\"type\":\"string\",\"enum\":[\"BO\",\"FORM\",\"PROCESS\",\"DW\"]},\"modelId\":{\"type\":\"string\",\"description\":\"模型 ID。BO 也接受实体名。\"}},\"required\":[\"modelType\",\"modelId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"modelType\":{\"type\":\"string\"},\"modelId\":{\"type\":\"string\"},\"modelName\":{\"type\":\"string\"},\"format\":{\"type\":\"string\"},\"version\":{\"type\":\"string\"},\"checksum\":{\"type\":\"string\"},\"content\":{\"type\":\"object\"},\"relatedModels\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"readAt\":{\"type\":\"string\"},\"contentFormatNote\":{\"type\":\"string\"}},\"required\":[\"modelType\",\"modelId\",\"format\",\"checksum\"]}"));
        seeds.add(new ToolSeed(
                "model.impact", "model_impact", 23, true, true,
                "管理员只读查询 BO 或字段在所属应用的变更影响。先查 coverage、fieldExists，区分配置引用与待复核的脚本、事件及自定义来源。",
                "{\"type\":\"object\",\"properties\":{\"boName\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128,\"description\":\"已有 BO 完整实体名，如 BO_EU_F63TIER_MAIN\"},\"fieldName\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":128,\"description\":\"可选单字段名。省略时按整个 BO 查。字段不存在时返回 fieldExists=false，请核对拼写或拟新增列。\"}},\"required\":[\"boName\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"target\":{\"type\":\"object\"},\"forms\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"绑定和间接使用的表单。references 为配置引用，review 为文本线索\"},\"processes\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"相关流程各版本、节点权限、条件、待复核事件及未办结数\"},\"windows\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"直接以目标 BO 为数据源的窗口及相关列和筛选\"},\"review\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"coverage\":{\"type\":\"object\",\"description\":\"扫描范围、未覆盖项和限制，不保证动态依赖完整\"},\"constraints\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"配置中明确匹配的 BO 主外键关联\"},\"summary\":{\"type\":\"object\",\"description\":\"相关对象数、条件和权限条目数、需复核的事件挂载数\"}},\"required\":[\"target\",\"forms\",\"processes\",\"windows\",\"review\",\"coverage\",\"constraints\",\"summary\"]}"));
        seeds.add(new ToolSeed(
                "form.describe", "describe_form", 24, true, true,
                "管理员只读解析 6.3GA PC 表单布局、主子表组件、字典、规则和事件。传 formDefId 或 processDefId，带流程时比较节点权限。",
                "{\"type\":\"object\",\"properties\":{\"formDefId\":{\"type\":\"string\",\"minLength\":1,\"description\":\"表单定义 ID。与流程定义 ID 至少传一项，流程绑定多表单时必填。\"},\"processDefId\":{\"type\":\"string\",\"minLength\":1,\"description\":\"具体流程定义 ID。提供时只对比该版本实际绑定本表单的人工节点。\"}},\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"formDefId\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"appId\":{\"type\":\"string\"},\"categoryName\":{\"type\":\"string\"},\"clientType\":{\"type\":\"string\"},\"checksum\":{\"type\":\"string\"},\"templateChecksum\":{\"type\":\"string\"},\"boChecksums\":{\"type\":\"object\"},\"layout\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"按模板顺序列出主表字段、子表和审批区，行列从 1 起，按各自 table 编号定位\"},\"tables\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"rules\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"scripts\":{\"type\":\"object\",\"properties\":{\"managed\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"clearRules\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"other\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}}}},\"issues\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"process\":{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\"},\"nodes\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"fieldDifferences\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}}}}},\"required\":[\"formDefId\",\"title\",\"appId\",\"clientType\",\"checksum\",\"templateChecksum\",\"boChecksums\",\"layout\",\"tables\",\"rules\",\"scripts\",\"issues\"]}"));
        seeds.add(new ToolSeed(
                "process.describe", "describe_process", 25, true, true,
                "管理员只读解析指定流程版本，返回静态审批路径、办理规则、表单权限、审核菜单、事件和配置问题。修改前先检查 issues、complete 和 truncated。",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\",\"minLength\":1,\"description\":\"具体流程定义 ID，不是流程组或实例 ID\"},\"maxPaths\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":128,\"description\":\"正向路径展开上限，默认 32。截断后仍返回节点与连线。\"}},\"required\":[\"processDefId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\"},\"processName\":{\"type\":\"string\"},\"appId\":{\"type\":\"string\"},\"versionId\":{\"type\":\"string\"},\"versionNo\":{\"type\":\"integer\"},\"versionStatus\":{\"type\":\"integer\"},\"processGroupId\":{\"type\":\"string\"},\"runningProcessDefId\":{\"type\":\"string\"},\"checksum\":{\"type\":\"string\"},\"processEvents\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"nodes\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"任务、网关与信号等待，含路由、表单权限、审核菜单和事件\"},\"flows\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"按 from 和 to 关联节点，order 为同网关出线的优先次序\"},\"issues\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"pathAnalysis\":{\"type\":\"object\",\"properties\":{\"scope\":{\"type\":\"string\"},\"complete\":{\"type\":\"boolean\"},\"truncated\":{\"type\":\"boolean\"},\"maxPaths\":{\"type\":\"integer\"},\"paths\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}}},\"required\":[\"scope\",\"complete\",\"truncated\",\"maxPaths\",\"paths\"]},\"formCatalog\":{\"type\":\"array\",\"items\":{\"type\":\"object\"},\"description\":\"表单与主子表、BO 字段标题对照，仅含设计元数据\"}},\"required\":[\"processDefId\",\"processName\",\"appId\",\"versionId\",\"versionNo\",\"versionStatus\",\"processGroupId\",\"runningProcessDefId\",\"checksum\",\"processEvents\",\"nodes\",\"flows\",\"issues\",\"pathAnalysis\",\"formCatalog\"]}"));
        seeds.add(new ToolSeed(
                "model.plan", "model_plan", 30, false, false,
                "生成模型变更计划并落库，不执行写入。agent 一律用 DRAFT；设计态即可跑实例。",
                "{\"type\":\"object\",\"properties\":{\"modelType\":{\"type\":\"string\",\"enum\":[\"BO\",\"FORM\",\"PROCESS\",\"DW\"]},\"modelId\":{\"type\":\"string\",\"description\":\"BO、FORM、PROCESS 和 DW UPDATE 必填。DW CREATE 可省略。\"},\"operation\":{\"type\":\"string\",\"enum\":[\"CREATE\",\"UPDATE\",\"DELETE\"],\"description\":\"DW 省略时为 CREATE；其他类型省略时为 UPDATE。\"},\"mode\":{\"type\":\"string\",\"enum\":[\"DRAFT\",\"PUBLISH\"],\"default\":\"DRAFT\",\"description\":\"DRAFT=保存为设计态，agent 一律用这个。注意：设计态就能启动并跑完实例（grant→instance.start→task.complete），验证『能否跑通』不需要发布。PUBLISH 仅 PROCESS 可用，会把流程置为运行版、对已授权用户可见可发起且无法转回设计态——是否切换由用户决定，不自行使用。\"},\"desiredContent\":{\"type\":\"object\",\"description\":\"DW 6.3GA：UPDATE 传原 dwViewId 作为 modelId，可只传 columns、rangeField 或 sort。CREATE 可省略 modelId/operation；普通报表 {formId}，流程视图 {processDefId}。可选 title, categoryName, columns[], rangeField, sort:{field,direction}, finishedOnly, instanceIds[]。BO TABLE:{appId,name,title,fields[]}；BO VIEW CREATE:{appId,name,title,categoryName,entityType:VIEW,viewSql}，本地COMMON视图字段从SQL自动推导，UPDATE可只传{viewSql}，不传fields；FORM CREATE:{appId,title,boName,fields[]}；6.3GA FORM UPDATE 使用已有 modelId，desiredContent 可只传 {fields:[{name,title}]} 或 {layoutColumns:2}；clientType 默认 pc，移动端可改字段标题。PROCESS:{appId,title,tasks[]}。tasks 每项 {title,route?,sign?,loopCardinality?,completionCondition?,formId?,branch?}；sign=parallel(并签)|sequential(串签)；branch={type:exclusive|inclusive|parallel,paths:[{label,condition?,tasks[]}]}；condition={scope:BO_DATA|PROCESS_INST_DATA|TASK_INST_DATA|USER_COMMENT,field,op,value,boName}。 6.3GA PC已有表单UPDATE用scriptPatch增量改事件、layoutRows重排。PROCESS tasks[].formPermissions:{readonly:true}整表只读，或{grids:[{boName,add,remove,reference?,saveMainBeforeAdd?,copy?,importExcel?,exportExcel?}]}控制操作；保留fieldPermissions原生字段权限。 人工节点 fieldAccess.editable 列出可编辑的主字段或子表BO名.列名，其余只读，可选 hidden，与 fieldPermissions 互斥。管理员可配 executionListeners，每种事件最多一次。 6.3GA BO fields[].addressPicker 用 type=user 或 dept 配置人员和部门，单选默认，current 为当前账号或所在部门。PROCESS route={type:formUser,field:主表单选人员字段}，从已保存UID取参与者。 6.3GA 本地 BO 的 fields[].attachment 配置附件，默认单文件、每个 10 MiB。 6.3GA 本地 BO fields[].choice 可选静态、基础字典或同应用目录表数据源。\",\"properties\":{\"allowTaskUndo\":{\"type\":\"boolean\",\"description\":\"6.3GA PROCESS CREATE 开启提交人收回已办任务。\"},\"allowProcessRevocation\":{\"type\":\"boolean\",\"description\":\"6.3GA PROCESS CREATE 开启发起人撤销流程，退回填报。\"},\"processListeners\":{\"type\":\"array\",\"minItems\":1,\"maxItems\":3,\"items\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"event\":{\"type\":\"string\",\"enum\":[\"PROCESS_AFTER_RESTART\",\"PROCESS_AFTER_TERMINATE\",\"PROCESS_AFTER_COMPLETE\"]},\"clazz\":{\"type\":\"string\"}},\"required\":[\"event\",\"clazz\"]},\"description\":\"管理员在流程定义上注册的生命周期事件。\"},\"behaviorPatch\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"when\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"field\":{\"type\":\"string\"},\"equals\":{\"type\":\"string\"}},\"required\":[\"field\",\"equals\"]},\"then\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"show\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":40},\"hide\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":40},\"required\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":40},\"readonly\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":40},\"clear\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":40}}},\"else\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"show\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":40},\"hide\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":40},\"required\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":40},\"readonly\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":40},\"clear\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":40}}}},\"required\":[\"when\",\"then\"],\"description\":\"6.3GA PC FORM UPDATE 单独传。when.field 为主表文本或单选下拉，equals 用实际存储值。then/else 按字段名数组配置。显隐、必填和只读生成原生规则，clear 仅在切换分支时清空普通文本框。\"},\"rulePatch\":{\"type\":\"object\",\"properties\":{\"boName\":{\"type\":\"string\"},\"add\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"kind\":{\"type\":\"string\",\"enum\":[\"hide\",\"required\",\"readonly\",\"add\",\"subtract\",\"multiply\",\"sum\"]},\"target\":{\"type\":\"string\"},\"tip\":{\"type\":\"string\"},\"left\":{\"type\":\"string\"},\"right\":{\"type\":\"string\"},\"sourceBo\":{\"type\":\"string\"},\"field\":{\"type\":\"string\"},\"when\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"field\":{\"type\":\"string\"},\"op\":{\"type\":\"string\",\"enum\":[\"=\",\"!=\",\">\",\">=\",\"<\",\"<=\"]},\"value\":{\"type\":\"string\"}},\"additionalProperties\":false,\"required\":[\"field\",\"value\"]},\"minItems\":1,\"maxItems\":10}},\"additionalProperties\":false,\"required\":[\"kind\",\"target\"]},\"minItems\":1,\"maxItems\":40}},\"additionalProperties\":false,\"required\":[\"add\"],\"description\":\"6.3GA PC FORM UPDATE 单独追加规则。boName 默认主表。条件用 when，同行加减乘用 left/right，主表 sum 用 sourceBo/field。\"},\"scriptPatch\":{\"type\":\"object\",\"properties\":{\"upsert\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"},\"action\":{\"type\":\"string\",\"description\":\"FORM load（原生加载）/formSave/auditMenuChange；FIELD change/input/focus/blur/keydown/click；Ajax GRID GridReadyEvent/load/refresh/rowsinserted/rowremoved/saveafter/rowselect等；GRID_FIELD beforeedit/afteredit/cellclick/celleditkeydown。\"},\"code\":{\"type\":\"string\",\"maxLength\":30000},\"target\":{\"type\":\"object\",\"properties\":{\"type\":{\"type\":\"string\",\"enum\":[\"FORM\",\"FIELD\",\"GRID\",\"GRID_FIELD\"]},\"fieldName\":{\"type\":\"string\"},\"boName\":{\"type\":\"string\"}},\"additionalProperties\":false,\"required\":[\"type\"]}},\"additionalProperties\":false,\"required\":[\"id\"]},\"maxItems\":100},\"removeIds\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"maxItems\":100}},\"additionalProperties\":false,\"description\":\"6.3GA PC FORM UPDATE。新脚本需id/action/code，target默认FORM；字段指定fieldName，Ajax子表指定boName，列两者都传。只改code保留原目标，删除用removeIds。formSave同步return false阻止。\"},\"scripts\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"id\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"},\"action\":{\"type\":\"string\",\"description\":\"FORM load（原生加载）/formSave/auditMenuChange；FIELD change/input/focus/blur/keydown/click；Ajax GRID GridReadyEvent/load/refresh/rowsinserted/rowremoved/saveafter/rowselect等；GRID_FIELD beforeedit/afteredit/cellclick/celleditkeydown。\"},\"code\":{\"type\":\"string\",\"maxLength\":30000},\"target\":{\"type\":\"object\",\"properties\":{\"type\":{\"type\":\"string\",\"enum\":[\"FORM\",\"FIELD\",\"GRID\",\"GRID_FIELD\"]},\"fieldName\":{\"type\":\"string\"},\"boName\":{\"type\":\"string\"}},\"additionalProperties\":false,\"required\":[\"type\"]}},\"additionalProperties\":false,\"required\":[\"id\",\"action\",\"code\"]},\"maxItems\":100,\"description\":\"替换全部MCP受管脚本，[]清空受管区，手写脚本保留。与scriptPatch互斥。\"},\"addFields\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":40,\"description\":\"PC FORM UPDATE 新增可显示主表文本、数值或基础字典单选列，同时传完整 layoutRows。\"},\"layoutRows\":{\"type\":\"array\",\"items\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"minItems\":1,\"maxItems\":3},\"description\":\"6.3GA PC FORM UPDATE，二维数组列出全部主表业务字段名，每行1至3个，短行末字段跨列；与layoutColumns互斥。\"},\"tasks\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"signalWait\":{\"type\":\"object\",\"description\":\"6.3GA 主线或第一层排他路径内的信号捕获。仅与 title 并列，关联当前实例，不带表单或人员。\",\"additionalProperties\":false,\"required\":[\"name\"],\"properties\":{\"name\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":100}}},\"menuActions\":{\"type\":\"array\",\"minItems\":1,\"items\":{\"type\":\"string\"},\"description\":\"分流前节点的具名提交菜单，首项默认。USER_COMMENT 用 field 引用同节点菜单名。\"},\"branch\":{\"type\":\"object\",\"description\":\"人工任务完成后分流。排他和包容可在路径内的人工节点再嵌套一层条件网关。parallel 至少两条无条件路径。\",\"required\":[\"paths\"],\"properties\":{\"type\":{\"type\":\"string\",\"enum\":[\"exclusive\",\"inclusive\",\"parallel\"]},\"label\":{\"type\":\"string\"},\"paths\":{\"type\":\"array\",\"minItems\":1,\"items\":{\"type\":\"object\",\"required\":[\"tasks\"],\"properties\":{\"default\":{\"type\":\"boolean\"},\"condition\":{\"type\":\"object\",\"description\":\"BO_DATA 传 boName、field、op 和字符串 value。USER_COMMENT 只需 field 填当前节点菜单名。\",\"required\":[\"field\"],\"properties\":{\"scope\":{\"type\":\"string\"},\"field\":{\"type\":\"string\"},\"fieldTitle\":{\"type\":\"string\"},\"op\":{\"type\":\"string\"},\"value\":{\"type\":\"string\"},\"boName\":{\"type\":\"string\"}}},\"label\":{\"type\":\"string\"},\"tasks\":{\"type\":\"array\",\"minItems\":1,\"items\":{\"type\":\"object\",\"properties\":{\"branch\":{\"type\":\"object\",\"description\":\"排他或包容路径内嵌套一层 exclusive 或 inclusive，与外层使用相同 paths 格式。\"},\"menuActions\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"description\":\"嵌套网关的当前任务审核菜单。\"},\"signalWait\":{\"type\":\"object\",\"description\":\"6.3GA 主线或第一层排他路径内的信号捕获。仅与 title 并列，关联当前实例，不带表单或人员。\",\"additionalProperties\":false,\"required\":[\"name\"],\"properties\":{\"name\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":100}}},\"branchReturn\":{\"type\":\"string\",\"enum\":[\"start\"],\"description\":\"单组并行路径内退回起草，清理其他分支任务与汇聚记录。各节点固定一人。\"}}}}}}}}},\"firstReceive\":{\"type\":\"boolean\",\"description\":\"6.3GA 个人抢先接收，需固定多人并签。\"},\"parallelReturn\":{\"type\":\"string\",\"enum\":[\"start\"],\"description\":\"全员固定并签的退回申请菜单，回到起草节点。\"},\"completionCondition\":{\"type\":\"number\",\"description\":\"并签完成比例 (0,1]。0.01 任一人办完。普通比例需超过阈值或全员完成，四人 50% 需三人。\"},\"collaboration\":{\"type\":\"object\",\"additionalProperties\":false,\"description\":\"6.3GA 人工节点显式配置协办。对象内省略的开关关闭，增减办理人限 parallel。\",\"properties\":{\"transfer\":{\"type\":\"boolean\"},\"addSign\":{\"type\":\"boolean\"},\"manageParticipants\":{\"type\":\"boolean\"}}},\"terminateAction\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"name\":{\"type\":\"string\",\"maxLength\":40}},\"description\":\"6.3GA 人工节点附加终止菜单，默认名称终止。须显式指定动作名和留言。\"},\"returnAction\":{\"type\":\"object\",\"description\":\"6.3GA 顺序人工节点追加退回菜单。空对象退上一步。target 为前序唯一节点标题，默认沿线重审，resume=true 补正后直接回本节点。办理时 outcome 用菜单名，并填 comment。\",\"additionalProperties\":false,\"properties\":{\"name\":{\"type\":\"string\",\"maxLength\":40},\"target\":{\"type\":\"string\"},\"resume\":{\"type\":\"boolean\"}}},\"formPermissions\":{\"type\":\"object\",\"description\":\"6.3GA 节点表单权限，grids 按子表 BO 名定位。copy/importExcel 另需 add=true。\",\"additionalProperties\":false,\"properties\":{\"readonly\":{\"type\":\"boolean\"},\"grids\":{\"type\":\"array\",\"minItems\":1,\"items\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{\"add\":{\"type\":\"boolean\"},\"remove\":{\"type\":\"boolean\"},\"reference\":{\"type\":\"boolean\"},\"saveMainBeforeAdd\":{\"type\":\"boolean\"},\"copy\":{\"type\":\"boolean\"},\"importExcel\":{\"type\":\"boolean\"},\"exportExcel\":{\"type\":\"boolean\"},\"boName\":{\"type\":\"string\"}},\"required\":[\"boName\"]}}}},\"executionListeners\":{\"type\":\"array\",\"maxItems\":5,\"items\":{\"type\":\"object\",\"required\":[\"event\",\"clazz\"],\"additionalProperties\":false,\"properties\":{\"event\":{\"type\":\"string\",\"enum\":[\"TASK_BEFORE_COMPLETE\",\"FORM_GRID_FILTER\",\"FORM_BEFORE_SAVE\",\"TASK_AFTER_UNDO\",\"TASK_AFTER_COMPLETE\"]},\"clazz\":{\"type\":\"string\",\"description\":\"已部署的节点事件 Java 完整类名\"}}}},\"fieldAccess\":{\"type\":\"object\",\"description\":\"使用时列全可编辑字段，其余只读。主字段如 TITLE，子表列如 BO_EU_ITEM.AMOUNT。\",\"required\":[\"editable\"],\"additionalProperties\":false,\"properties\":{\"editable\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"hidden\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}}},\"route\":{\"type\":\"object\",\"description\":\"formUser 用 field，fixedUsers 用 users 数组，claimRole 用 roleId 指定共享角色，须启用角色认领。\"}}}},\"fields\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"addressPicker\":{\"type\":\"object\",\"description\":\"仅 BO 的 TEXT 字段。默认单选，人员存 UID，部门存 DEPTID。可选映射填入同 BO 的其他 TEXT 字段。\",\"required\":[\"type\"],\"additionalProperties\":false,\"properties\":{\"type\":{\"type\":\"string\",\"enum\":[\"user\",\"dept\"]},\"multiple\":{\"type\":\"boolean\"},\"current\":{\"type\":\"boolean\"},\"nameField\":{\"type\":\"string\"},\"deptIdField\":{\"type\":\"string\"},\"deptNameField\":{\"type\":\"string\"}}},\"attachment\":{\"type\":\"object\",\"description\":\"6.3 PC 普通附件，主子表使用相同字段定义。新建默认 1 个，每个 10 MiB，扩展名省略沿用平台限制。已有普通字段不能直接转附件。\",\"additionalProperties\":false,\"properties\":{\"maxFiles\":{\"type\":\"integer\",\"minimum\":1},\"maxSizeMB\":{\"type\":\"integer\",\"minimum\":1},\"extensions\":{\"type\":\"array\",\"minItems\":1,\"items\":{\"type\":\"string\"},\"description\":\"例如 [\\\"pdf\\\",\\\"txt\\\"]，不带点。\"}}},\"choice\":{\"type\":\"object\",\"description\":\"6.3GA PC，默认 select。options、dictKey、sourceBo 三选一。sourceBo 配 codeField、labelField，可选父字段 parent 与目录分类列 parentField。\",\"additionalProperties\":false,\"properties\":{\"dictKey\":{\"type\":\"string\"},\"sourceBo\":{\"type\":\"string\"},\"codeField\":{\"type\":\"string\"},\"labelField\":{\"type\":\"string\"},\"parent\":{\"type\":\"string\"},\"parentField\":{\"type\":\"string\"},\"type\":{\"type\":\"string\",\"enum\":[\"select\",\"radio\",\"checkbox\"]},\"options\":{\"type\":\"array\",\"minItems\":1,\"items\":{\"type\":\"object\",\"required\":[\"code\",\"label\"],\"additionalProperties\":false,\"properties\":{\"code\":{\"type\":\"string\"},\"label\":{\"type\":\"string\"}}}}}}}}},\"insertApproval\":{\"type\":\"object\",\"properties\":{\"afterTaskId\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"uid\":{\"type\":\"string\"},\"amountField\":{\"type\":\"string\",\"description\":\"主表数值字段名\"},\"tiers\":{\"type\":\"array\",\"description\":\"1 至 5 档，下限严格递增，正十进制字符串，最多两位小数，单位与字段相同。\",\"items\":{\"type\":\"object\",\"properties\":{\"minAmount\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"uid\":{\"type\":\"string\"}},\"required\":[\"minAmount\",\"title\",\"uid\"],\"additionalProperties\":false}}},\"description\":\"PROCESS UPDATE DRAFT 单独传。横向单线同表单，后接只读人工任务。固定加审传 title、uid。按金额逐级加审传 amountField、tiers，每档达到下限就依次办理。\",\"additionalProperties\":false,\"required\":[\"afterTaskId\"]},\"updateApprovalTiers\":{\"type\":\"array\",\"description\":\"仅 PROCESS UPDATE DRAFT 独立传入。按现有分级审批任务 ID 修改下限或固定人员，或追加退回申请后重审。省略项保持原值。\",\"items\":{\"type\":\"object\",\"properties\":{\"taskId\":{\"type\":\"string\"},\"minAmount\":{\"type\":\"string\",\"description\":\"同主表字段单位，正十进制字符串，最多两位小数\"},\"uid\":{\"type\":\"string\"},\"returnToStart\":{\"type\":\"boolean\",\"description\":\"仅可传 true，将退回申请菜单追加至现有提交菜单\"}},\"required\":[\"taskId\"],\"additionalProperties\":false}},\"sumFields\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"description\":\"6.3GA DW CREATE 合计列名，仅可见数值字段\"},\"requiredValueField\":{\"type\":\"string\",\"description\":\"DW CREATE 仅保留该可见文本列已填写的记录\"},\"normalEndOnly\":{\"type\":\"boolean\",\"description\":\"DW CREATE 已办结流程视图仅取正常结束实例\"}}}},\"required\":[\"modelType\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"planId\":{\"type\":\"string\"},\"status\":{\"type\":\"string\"},\"modelType\":{\"type\":\"string\"},\"modelId\":{\"type\":\"string\",\"description\":\"BO、FORM、PROCESS 和 DW UPDATE 必填。DW CREATE 可省略。\"},\"operation\":{\"type\":\"string\"},\"baseVersion\":{\"type\":\"string\"},\"baseChecksum\":{\"type\":\"string\"},\"desiredChecksum\":{\"type\":\"string\"},\"changes\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"impact\":{\"type\":\"object\"},\"warnings\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"requiresConfirmation\":{\"type\":\"boolean\"},\"confirmToken\":{\"type\":\"string\"},\"applySupported\":{\"type\":\"boolean\"},\"resolvedContent\":{\"type\":\"object\"},\"joint\":{\"type\":\"object\",\"description\":\"FORM 计划的 Form/BO 联合计划：baseSnapshots/desiredSnapshots/changes(带 modelType)/references/impact。\"}},\"required\":[\"planId\",\"status\"]}"));
        seeds.add(new ToolSeed(
                "model.validate", "model_validate", 40, false, true,
                "重读基线并校验计划。",
                "{\"type\":\"object\",\"properties\":{\"planId\":{\"type\":\"string\",\"description\":\"model.plan 返回的计划 ID。\"}},\"required\":[\"planId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"planId\":{\"type\":\"string\"},\"status\":{\"type\":\"string\"},\"baseChecksum\":{\"type\":\"string\"},\"currentChecksum\":{\"type\":\"string\"},\"errors\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"warnings\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"verifiedAt\":{\"type\":\"string\"}},\"required\":[\"planId\",\"status\"]}"));
        seeds.add(new ToolSeed(
                "model.apply", "model_apply", 50, false, false,
                "按计划写入或删除 FORM/BO/PROCESS；6.3GA DW 可在校验后新建普通报表和流程子视图；FORM 可同时新建 BO，PROCESS 走设计器 define 保存（mode=PUBLISH 时保存后发布为运行版），保存后回读校验。",
                "{\"type\":\"object\",\"properties\":{\"planId\":{\"type\":\"string\",\"description\":\"model.plan 返回的计划 ID。\"},\"confirmToken\":{\"type\":\"string\",\"description\":\"计划要求确认时传 model.plan 返回的令牌。\"}},\"required\":[\"planId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"planId\":{\"type\":\"string\"},\"status\":{\"type\":\"string\"},\"operation\":{\"type\":\"string\"},\"modelType\":{\"type\":\"string\"},\"modelId\":{\"type\":\"string\"},\"saved\":{\"type\":\"boolean\"},\"deleted\":{\"type\":\"boolean\"},\"published\":{\"type\":\"boolean\"},\"boAction\":{\"type\":\"string\"},\"models\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"errors\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"warnings\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"verifiedAt\":{\"type\":\"string\"}},\"required\":[\"planId\",\"status\"]}"));
        seeds.add(new ToolSeed(
                "form.source", "form_source", 55, false, false,
                // DESCRIPTION 列限 128 字符（实测超长会 Data too long 报错）
                "读写 6.3 表单源码(HTML+jQuery)与子表。read/save/add_subgrid/remove_subgrid/set_subgrid_type。",
                "{\"type\":\"object\",\"properties\":{\"action\":{\"type\":\"string\",\"enum\":[\"read\",\"save\",\"add_subgrid\",\"remove_subgrid\",\"set_subgrid_type\"],\"description\":\"read=读源码；save=存源码；add_subgrid=挂子表（默认建成 ajax 子表，即 7.x 的编辑子表）；remove_subgrid=移除子表；set_subgrid_type=把已有子表改为 ajax 子表。\"},\"pageSize\":{\"type\":\"integer\",\"minimum\":0,\"maximum\":500,\"description\":\"add_subgrid 新建 Ajax 子表时指定每页记录数，省略为 0。已有分页不同则拒绝覆盖。\"},\"subBoId\":{\"type\":\"string\",\"description\":\"add_subgrid 时必填：子表 BO 的 modelId。\"},\"subBoName\":{\"type\":\"string\",\"description\":\"add_subgrid：子表实体名，如 BO_EU_XXX_SUB。\"},\"subBoTitle\":{\"type\":\"string\",\"description\":\"add_subgrid：子表标题。\"},\"formItemDefId\":{\"type\":\"string\",\"description\":\"remove_subgrid / set_subgrid_type 时必填：子表 formItem 的 id。\"},\"formDefId\":{\"type\":\"string\",\"description\":\"表单模型 ID。\"},\"clientType\":{\"type\":\"string\",\"enum\":[\"pc\",\"mobile\"],\"description\":\"终端类型，默认 pc。\"},\"content\":{\"type\":\"string\",\"description\":\"action=save 的源码明文。注意：平台 XSS 过滤器会剥离其中的 <script>，要保留脚本请改用 contentBase64。\"},\"contentBase64\":{\"type\":\"string\",\"description\":\"action=save 的源码，Base64(UTF-8) 编码。推荐用这个：可绕过平台 XSS 过滤，完整保留 <script> 标签与 eval 等关键字。\"}},\"required\":[\"action\",\"formDefId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"formDefId\":{\"type\":\"string\"},\"formTitle\":{\"type\":\"string\"},\"categoryName\":{\"type\":\"string\"},\"formItemDefId\":{\"type\":\"string\"},\"templateFileName\":{\"type\":\"string\"},\"clientType\":{\"type\":\"string\"},\"content\":{\"type\":\"string\"},\"saved\":{\"type\":\"boolean\"},\"bytes\":{\"type\":\"integer\"},\"contentFormatNote\":{\"type\":\"string\"}},\"required\":[\"formDefId\"]}"));

        // ---- 运行态：启动实例 / 办理任务 ----
        //
        // 建模只保证"画得出来"，这两个工具负责"跑得起来"：
        // 启动 → 查待办 → 办理 → 回读流转结果。
        seeds.add(new ToolSeed(
                "process.start.check", "check_start_permission", 55, true, true,
                "按流程谱系查发起权限，同时返回具体定义权限、目标状态与当前运行版 ID。",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\"}},\"required\":[\"processDefId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\"},\"uid\":{\"type\":\"string\"},\"canStart\":{\"type\":\"boolean\"},\"versionId\":{\"type\":\"string\"},\"versionNo\":{\"type\":\"integer\"},\"versionStatus\":{\"type\":\"integer\"},\"runningProcessDefId\":{\"type\":\"string\"},\"definitionPermission\":{\"type\":\"boolean\"}},\"required\":[\"canStart\"]}"));
        seeds.add(new ToolSeed(
                "process.version.list", "list_process_versions", 56, true, true,
                "管理员按任一具体流程定义查询版本列表。versionStatus 取 1 运行、0 设计、-1 停用。",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\"}},\"required\":[\"processDefId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"appId\":{\"type\":\"string\"},\"versionId\":{\"type\":\"string\"},\"processGroupId\":{\"type\":\"string\"},\"runningProcessDefId\":{\"type\":\"string\"},\"maxVersionNo\":{\"type\":\"integer\"},\"draftIds\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"versions\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\"},\"versionNo\":{\"type\":\"integer\"},\"versionStatus\":{\"type\":\"integer\"}}}}},\"required\":[\"appId\",\"versionId\",\"processGroupId\",\"runningProcessDefId\",\"maxVersionNo\",\"draftIds\",\"versions\"]}"));
        seeds.add(new ToolSeed(
                "process.version.create_draft", "create_process_draft", 57, false, false,
                "管理员从当前运行版复制草稿。已有草稿时拒绝，绝不发布。建议传上次查询的 expectedMaxVersionNo。",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\"},\"expectedMaxVersionNo\":{\"type\":\"integer\"}},\"required\":[\"processDefId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"appId\":{\"type\":\"string\"},\"versionId\":{\"type\":\"string\"},\"processGroupId\":{\"type\":\"string\"},\"runningProcessDefId\":{\"type\":\"string\"},\"maxVersionNo\":{\"type\":\"integer\"},\"draftIds\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"versions\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\"},\"versionNo\":{\"type\":\"integer\"},\"versionStatus\":{\"type\":\"integer\"}}}},\"draftProcessDefId\":{\"type\":\"string\"},\"verified\":{\"type\":\"boolean\"},\"published\":{\"type\":\"boolean\"}},\"required\":[\"appId\",\"versionId\",\"processGroupId\",\"runningProcessDefId\",\"maxVersionNo\",\"draftIds\",\"versions\",\"draftProcessDefId\",\"verified\",\"published\"]}"));
        seeds.add(new ToolSeed(
                "process.start.grant", "grant_start_permission", 58, false, false,
                "授予流程启动权限。流程发布后必须授权才能启动实例，否则报「没有启动权限」。",
                "{\"type\":\"object\",\"properties\":{\"appId\":{\"type\":\"string\",\"description\":\"应用 ID，如 com.example.app。\"},\"processDefId\":{\"type\":\"string\",\"description\":\"流程定义 ID。\"},\"securityGroupIds\":{\"type\":\"array\",\"items\":{\"type\":\"string\"},\"description\":\"权限组 ID 列表。留空则自动授予「管理员组」。\"},\"categoryName\":{\"type\":\"string\",\"description\":\"权限组分类，默认「系统」。\"}},\"required\":[\"appId\",\"processDefId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\"},\"resourceType\":{\"type\":\"string\"},\"securityGroupIds\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}},\"securityGroups\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"granted\":{\"type\":\"boolean\"},\"verified\":{\"type\":\"boolean\"},\"acList\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}}},\"required\":[\"processDefId\",\"granted\"]}"));
        seeds.add(new ToolSeed(
                "instance.start", "start_process_instance", 60, false, false,
                "启动流程实例并推进到第一个任务。返回实例 ID 与当前待办，可直接接着用 task.complete 办理。",
                "{\"type\":\"object\",\"properties\":{\"processDefId\":{\"type\":\"string\",\"description\":\"已发布的流程定义 ID。\"},\"title\":{\"type\":\"string\",\"description\":\"实例标题，默认取流程名。\"},\"businessKey\":{\"type\":\"string\",\"description\":\"业务主键，便于外部系统反查。\"},\"asUser\":{\"type\":\"string\",\"description\":\"以指定用户身份发起（默认当前登录用户）。测 deptLeader 这类按发起人部门解析的路由时必须换人。\"},\"variables\":{\"type\":\"object\",\"description\":\"流程变量，写入实例上下文。\"}},\"required\":[\"processDefId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"processInstanceId\":{\"type\":\"string\"},\"processDefId\":{\"type\":\"string\"},\"businessKey\":{\"type\":[\"string\",\"null\"]},\"title\":{\"type\":\"string\"},\"starter\":{\"type\":\"string\"},\"state\":{\"type\":\"string\"},\"tasks\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"taskInstanceId\":{\"type\":\"string\"},\"activityDefinitionId\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"target\":{\"type\":\"string\"},\"state\":{\"type\":\"integer\"},\"beginTime\":{\"type\":\"string\"}}}}},\"required\":[\"processInstanceId\",\"tasks\"]}"));
        seeds.add(new ToolSeed(
                "task.list.mine", "list_my_tasks", 65, true, true,
                "列出当前用户的活动待办，可按实例过滤。验证流程停在哪一节点时用。",
                "{\"type\":\"object\",\"properties\":{\"includeClaimable\":{\"type\":\"boolean\",\"description\":\"同时查询当前账号可认领的共享任务，默认关闭。\"},\"includeDelegated\":{\"type\":\"boolean\",\"description\":\"按当前账户同时查询可代理任务，默认关闭。\"},\"processInstanceId\":{\"type\":\"string\",\"description\":\"只看某个流程实例的待办。留空列出全部。\"},\"page\":{\"type\":\"integer\",\"description\":\"页码，从 1 开始。\"},\"pageSize\":{\"type\":\"integer\",\"description\":\"每页条数，默认 20。\"}},\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"total\":{\"type\":\"integer\"},\"page\":{\"type\":\"integer\"},\"pageSize\":{\"type\":\"integer\"},\"items\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"claimType\":{\"type\":\"integer\"},\"claimResourceId\":{\"type\":[\"string\",\"null\"]},\"state\":{\"type\":\"integer\"},\"target\":{\"type\":[\"string\",\"null\"]},\"owner\":{\"type\":[\"string\",\"null\"]},\"delegateUser\":{\"type\":[\"string\",\"null\"]},\"activityType\":{\"type\":[\"string\",\"null\"]},\"controlState\":{\"type\":[\"string\",\"null\"]},\"parentTaskInstanceId\":{\"type\":[\"string\",\"null\"]},\"taskInstanceId\":{\"type\":\"string\"},\"processInstanceId\":{\"type\":\"string\"},\"processDefinitionId\":{\"type\":\"string\"},\"activityDefinitionId\":{\"type\":\"string\"},\"title\":{\"type\":[\"string\",\"null\"]},\"formSummary\":{\"type\":[\"string\",\"null\"]},\"priority\":{\"type\":[\"integer\",\"string\"]},\"read\":{\"type\":\"boolean\"},\"beginTime\":{\"type\":[\"string\",\"null\"]},\"dueTime\":{\"type\":[\"string\",\"null\"]}}}}},\"required\":[\"total\",\"items\"]}"));
        seeds.add(new ToolSeed(
                "task.complete", "complete_task", 70, false, false,
                "按当前节点的审核菜单办理，回读实例与新待办。退回或终止时显式传菜单名 outcome 和非空 comment。",
                "{\"type\":\"object\",\"properties\":{\"taskInstanceId\":{\"type\":\"string\",\"description\":\"task.list.mine 或 instance.start 返回的任务 ID。\"},\"outcome\":{\"type\":\"string\",\"description\":\"当前节点审核菜单名。常规提交可省略，退回或终止须显式传菜单名和非空 comment。\"},\"comment\":{\"type\":\"string\",\"description\":\"审批留言，随任务办理进入审批记录。\"}},\"required\":[\"taskInstanceId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"taskInstanceId\":{\"type\":\"string\"},\"outcome\":{\"type\":\"string\"},\"processInstanceId\":{\"type\":\"string\"},\"state\":{\"type\":\"string\"},\"tasks\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"taskInstanceId\":{\"type\":\"string\"},\"activityDefinitionId\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"target\":{\"type\":\"string\"},\"state\":{\"type\":\"integer\"},\"beginTime\":{\"type\":\"string\"}}}}},\"required\":[\"taskInstanceId\"]}"));
        seeds.add(new ToolSeed(
                "process.status.get", "get_process_status", 72, true, true,
                "查流程实例状态：是否已结束、活动任务数。验证分支走向与办结时用。",
                "{\"type\":\"object\",\"properties\":{\"includeTaskHistory\":{\"type\":\"boolean\",\"description\":\"默认关闭，有实例访问权的管理员可回读最多100条活动任务和最近100条历史任务。信号捕获返回 signalName、correlatedToInstance。\"},\"undoTaskId\":{\"type\":\"string\",\"minLength\":1,\"description\":\"可选，本人已办任务 ID。只读核对 SDK 是否允许收回。\"},\"includeComments\":{\"type\":\"boolean\",\"description\":\"默认 false。具备实例读取权限的系统管理员可按任务 ID 核对正式审批意见，最多 100 条。\"},\"processInstanceId\":{\"type\":\"string\",\"description\":\"instance.start 返回的实例 ID。\"}},\"required\":[\"processInstanceId\"],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"activeTasks\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"activeTasksTruncated\":{\"type\":\"boolean\"},\"taskHistory\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"taskHistoryTruncated\":{\"type\":\"boolean\"},\"undoAllowed\":{\"type\":\"boolean\"},\"undoReason\":{\"type\":\"string\"},\"commentCount\":{\"type\":\"integer\"},\"commentsTruncated\":{\"type\":\"boolean\"},\"comments\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"taskInstanceId\":{\"type\":[\"string\",\"null\"]},\"activityName\":{\"type\":[\"string\",\"null\"]},\"actionName\":{\"type\":[\"string\",\"null\"]},\"message\":{\"type\":[\"string\",\"null\"]},\"departmentName\":{\"type\":[\"string\",\"null\"]},\"createUser\":{\"type\":[\"string\",\"null\"]},\"createDate\":{\"type\":[\"string\",\"null\"]}}}},\"processInstanceId\":{\"type\":\"string\"},\"processDefinitionId\":{\"type\":\"string\"},\"processDefinitionVersionId\":{\"type\":[\"string\",\"null\"]},\"businessKey\":{\"type\":[\"string\",\"null\"]},\"title\":{\"type\":[\"string\",\"null\"]},\"controlState\":{\"type\":[\"string\",\"integer\"]},\"started\":{\"type\":\"boolean\"},\"ended\":{\"type\":\"boolean\"},\"exception\":{\"type\":\"boolean\"},\"overtime\":{\"type\":\"boolean\"},\"createTime\":{\"type\":[\"string\",\"null\"]},\"startTime\":{\"type\":[\"string\",\"null\"]},\"endTime\":{\"type\":[\"string\",\"null\"]},\"activeTaskCount\":{\"type\":\"integer\"},\"trackDiagramType\":{\"type\":[\"string\",\"null\"],\"description\":\"运行时缓存里的跟踪图类型；空串会导致流程跟踪页打不开。\"},\"cachedDefinition\":{\"type\":\"object\",\"description\":\"运行时缓存中的关键定义字段，用于诊断建模与缓存不一致。\"}},\"required\":[\"processInstanceId\",\"ended\",\"activeTaskCount\"]}"));
        seeds.add(new ToolSeed(
                "org.bootstrap", "org_bootstrap", 80, false, false,
                "创建测试用组织架构：公司→部门→角色→用户。deptLeader 等参与者路由依赖组织数据，"
                        + "没有部门主管时任务解析为空、流程会卡住。测试前先跑一次这个工具。已存在的公司/部门会复用。",
                "{\"type\":\"object\",\"properties\":{\"companyName\":{\"type\":\"string\",\"description\":\"公司名，默认「测试公司」。\"},\"deptName\":{\"type\":\"string\",\"description\":\"部门名，默认「财务部」。\"},\"roleName\":{\"type\":\"string\",\"description\":\"角色名，默认「普通员工」。createUser 的 roleId 必须指向真实角色。\"},\"roleCategory\":{\"type\":\"string\",\"description\":\"角色分类，默认「未分类」。\"},\"users\":{\"type\":\"array\",\"description\":\"要创建的用户列表。\",\"items\":{\"type\":\"object\",\"properties\":{\"uid\":{\"type\":\"string\",\"description\":\"账号，如 zhangsan。\"},\"name\":{\"type\":\"string\",\"description\":\"姓名，默认同账号。\"}},\"required\":[\"uid\"]}}},\"required\":[],\"additionalProperties\":false}",
                "{\"type\":\"object\",\"properties\":{\"companyId\":{\"type\":\"string\"},\"deptId\":{\"type\":\"string\"},\"roleId\":{\"type\":\"string\"},\"users\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"steps\":{\"type\":\"array\",\"items\":{\"type\":\"string\"}}},\"required\":[\"companyId\",\"deptId\"]}"));
        seeds.add(new ToolSeed(
                "org.department.create", "org_create_department", 81, false, true,
                "在已有公司下新建部门，可指定上级部门。同一公司、同一上级下的同名启用部门会复用。需要系统管理员会话。",
                "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{"
                        + "\"companyId\":{\"type\":\"string\",\"description\":\"已有公司 ID。\"},"
                        + "\"deptName\":{\"type\":\"string\",\"description\":\"部门名称。\"},"
                        + "\"parentDeptId\":{\"type\":\"string\",\"description\":\"同一公司下的上级部门 ID。省略时创建公司直属部门。\"}},"
                        + "\"required\":[\"companyId\",\"deptName\"]}",
                "{\"type\":\"object\",\"properties\":{"
                        + "\"deptId\":{\"type\":\"string\"},\"deptName\":{\"type\":\"string\"},"
                        + "\"companyId\":{\"type\":\"string\"},\"parentDeptId\":{\"type\":\"string\"},"
                        + "\"created\":{\"type\":\"boolean\"}},\"required\":[\"deptId\",\"deptName\",\"companyId\",\"parentDeptId\",\"created\"]}"));
        seeds.add(new ToolSeed(
                "org.role.create", "org_create_role", 82, false, true,
                "新建角色。同分类下的同名角色会复用，权限组需单独配置。需要系统管理员会话。",
                "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{"
                        + "\"roleName\":{\"type\":\"string\",\"description\":\"角色名称。\"},"
                        + "\"roleCategory\":{\"type\":\"string\",\"description\":\"角色分类，默认未分类。\"}},"
                        + "\"required\":[\"roleName\"]}",
                "{\"type\":\"object\",\"properties\":{"
                        + "\"roleId\":{\"type\":\"string\"},\"roleName\":{\"type\":\"string\"},"
                        + "\"roleCategory\":{\"type\":\"string\"},\"created\":{\"type\":\"boolean\"}},"
                        + "\"required\":[\"roleId\",\"roleName\",\"roleCategory\",\"created\"]}"));
        seeds.add(new ToolSeed(
                "org.user.create", "org_create_user", 83, false, true,
                "在指定部门下新建普通账号并绑定角色，使用平台初始密码。已有账号仅在归属和状态匹配时复用。需要系统管理员会话。",
                "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{"
                        + "\"uid\":{\"type\":\"string\",\"description\":\"新账号的登录名。\"},"
                        + "\"deptId\":{\"type\":\"string\",\"description\":\"已有且启用的部门 ID。\"},"
                        + "\"roleId\":{\"type\":\"string\",\"description\":\"已有角色 ID。\"},"
                        + "\"name\":{\"type\":\"string\",\"description\":\"姓名，新建时默认同账号。\"}},"
                        + "\"required\":[\"uid\",\"deptId\",\"roleId\"]}",
                "{\"type\":\"object\",\"properties\":{"
                        + "\"uid\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"},\"deptId\":{\"type\":\"string\"},"
                        + "\"roleId\":{\"type\":\"string\"},\"created\":{\"type\":\"boolean\"}},"
                        + "\"required\":[\"uid\",\"name\",\"deptId\",\"roleId\",\"created\"]}"));
        seeds.add(new ToolSeed(
                "form.grid_dictionary.configure", "form_configure_grid_dictionary", 56, false, true,
                "6.3GA 同应用本地 BO 网格字典。默认单选回填主表，multiple=true 时需要 targetGrid 与 uniqueField，生成 PC Ajax 子表多行回填和去重脚本。仅限表单使用者均可读的目录。需要管理员。",
                "{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{"
                        + "\"formDefId\":{\"type\":\"string\",\"description\":\"现有表单模型 ID。\"},"
                        + "\"fieldName\":{\"type\":\"string\",\"description\":\"主表上的网格字典触发字段。\"},"
                        + "\"sourceBo\":{\"type\":\"string\",\"description\":\"同应用本地业务 BO 完整表名，例如 BO_EU_CATEGORY。\"},"
                        + "\"title\":{\"type\":\"string\",\"description\":\"字典标题，默认使用触发字段的 BO 标题。\"},"
                        + "\"pageSize\":{\"type\":\"integer\",\"minimum\":1,\"maximum\":50,\"description\":\"每页行数，默认 10。\"},"
                        + "\"multiple\":{\"type\":\"boolean\",\"description\":\"默认 false。true 为 PC 子表多选，写入受管表单事件。\"},"
                        + "\"targetGrid\":{\"type\":\"string\",\"description\":\"多选必填，已绑定的 Ajax 子表 BO 全名。\"},"
                        + "\"uniqueField\":{\"type\":\"string\",\"description\":\"多选必填，已映射的源 TEXT 唯一键，按其子表目标值去重。\"},"
                        + "\"columns\":{\"type\":\"array\",\"minItems\":1,\"maxItems\":30,\"items\":{\"type\":\"object\",\"additionalProperties\":false,\"properties\":{"
                        + "\"source\":{\"type\":\"string\",\"description\":\"源 BO 字段，单选仅 TEXT，多选另支持 NUMBER。\"},"
                        + "\"target\":{\"type\":\"string\",\"description\":\"单选填主表，至少一列回填 fieldName。多选填子表同类型字段，必须映射 uniqueField。省略时只显示。\"},"
                        + "\"title\":{\"type\":\"string\",\"description\":\"显示列名，默认用源字段标题。\"},"
                        + "\"hidden\":{\"type\":\"boolean\",\"description\":\"隐藏网格列，默认 false。\"},"
                        + "\"searchable\":{\"type\":\"boolean\",\"description\":\"显示列默认可模糊搜索，隐藏列默认不可搜索。\"}},\"required\":[\"source\"]}}},"
                        + "\"required\":[\"formDefId\",\"fieldName\",\"sourceBo\",\"columns\"]}",
                "{\"type\":\"object\",\"properties\":{\"formDefId\":{\"type\":\"string\"},\"fieldName\":{\"type\":\"string\"},\"appId\":{\"type\":\"string\"},"
                        + "\"sourceBo\":{\"type\":\"string\"},\"dictionaryId\":{\"type\":\"string\"},\"dictionaryName\":{\"type\":\"string\"},"
                        + "\"multiple\":{\"type\":\"boolean\"},\"targetGrid\":{\"type\":\"string\"},\"uniqueField\":{\"type\":\"string\"},\"scriptsChanged\":{\"type\":\"boolean\"},"
                        + "\"created\":{\"type\":\"boolean\"},\"pageSize\":{\"type\":\"integer\"}},\"required\":[\"dictionaryName\",\"created\"]}"));
        seeds.add(new ToolSeed(
                "form.attachment.sample", "form_attachment_sample", 57, false, false,
                "6.3GA 仅供当前管理员的 MCP 附件样例待办，核对主子表附件归属、大小和 SHA-256。可选生成固定测试文件，不接收文件内容或任意路径。",
                "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"taskInstanceId\"],\"properties\":{\"taskInstanceId\":{\"type\":\"string\",\"minLength\":1},\"uploadSample\":{\"type\":\"boolean\",\"description\":\"默认 false 仅核验，true 仅在附件填报节点生成固定 sdk-note.txt。\"}}}",
                "{\"type\":\"object\",\"required\":[\"uploaded\",\"lineCount\",\"files\"],\"properties\":{\"uploaded\":{\"type\":\"boolean\"},\"lineCount\":{\"type\":\"integer\"},\"files\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"field\":{\"type\":\"string\"},\"name\":{\"type\":\"string\"},\"bytes\":{\"type\":\"integer\"},\"metadataBytes\":{\"type\":\"integer\"},\"sha256\":{\"type\":\"string\"}}}}}}"));
        seeds.add(new ToolSeed(
                "task.undo", "undo_task", 73, false, false,
                "收回本人已办的任务。用原任务 ID、当前唯一待办 ID 和原因，操作会撤掉下游待办。",
                "{\"type\":\"object\",\"required\":[\"taskInstanceId\",\"expectedActiveTaskId\",\"reason\"],\"additionalProperties\":false,\"properties\":{\"taskInstanceId\":{\"type\":\"string\",\"minLength\":1},\"expectedActiveTaskId\":{\"type\":\"string\",\"minLength\":1,\"description\":\"刚核对的当前唯一活动任务 ID，状态变化后拒绝。\"},\"reason\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":200}}}",
                "{\"type\":\"object\",\"required\":[\"processInstanceId\",\"previousActiveTaskId\",\"taskInstanceId\",\"activityDefinitionId\"],\"properties\":{\"processInstanceId\":{\"type\":\"string\",\"minLength\":1},\"previousActiveTaskId\":{\"type\":\"string\",\"minLength\":1},\"taskInstanceId\":{\"type\":\"string\",\"minLength\":1},\"activityDefinitionId\":{\"type\":\"string\",\"minLength\":1}}}"));
        seeds.add(new ToolSeed(
                "process.revoke", "revoke_process", 74, false, false,
                "发起人撤销重填。传实例 ID、唯一活动的人工任务或本实例信号订阅 ID 和原因。独立子流程的联动须由业务事件实现。",
                "{\"type\":\"object\",\"required\":[\"processInstanceId\",\"expectedActiveTaskId\",\"reason\"],\"additionalProperties\":false,\"properties\":{\"processInstanceId\":{\"type\":\"string\",\"minLength\":1},\"expectedActiveTaskId\":{\"type\":\"string\",\"minLength\":1,\"description\":\"刚核对的当前唯一活动任务 ID，状态变化后拒绝。\"},\"reason\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":200}}}",
                "{\"type\":\"object\",\"required\":[\"processInstanceId\",\"previousActiveTaskId\",\"taskInstanceId\",\"activityDefinitionId\"],\"properties\":{\"processInstanceId\":{\"type\":\"string\",\"minLength\":1},\"previousActiveTaskId\":{\"type\":\"string\",\"minLength\":1},\"taskInstanceId\":{\"type\":\"string\",\"minLength\":1},\"activityDefinitionId\":{\"type\":\"string\",\"minLength\":1}}}"));
        seeds.add(new ToolSeed(
                "task.collaborate", "collaborate_task", 75, false, false,
                "6.3GA 本人直接待办的转办、单人加签、加签完毕、收回沟通或并签增减人员。仅限标准地址簿及对应节点权限。",
                "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"operation\",\"taskInstanceId\",\"comment\"],\"properties\":{\"taskInstanceId\":{\"type\":\"string\",\"minLength\":1},\"operation\":{\"type\":\"string\",\"enum\":[\"transfer\",\"addSign\",\"finishSign\",\"takeBackSign\",\"addParticipant\",\"removeParticipant\"]},\"target\":{\"type\":\"string\",\"minLength\":1,\"description\":\"转办、加签、增减并签人员时必填一个目标 UID。完成或收回加签时省略。\"},\"comment\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":200,\"description\":\"原因或意见。平台收回沟通、删除办理人时可能不展示自定义说明。\"}}}",
                "{\"type\":\"object\",\"required\":[\"verified\",\"processInstanceId\",\"operation\",\"nodeTaskCount\"],\"properties\":{\"verified\":{\"type\":\"boolean\"},\"nodeTaskCount\":{\"type\":\"integer\"},\"operation\":{\"type\":\"string\",\"minLength\":1},\"processInstanceId\":{\"type\":\"string\",\"minLength\":1},\"taskInstanceId\":{\"type\":\"string\",\"minLength\":1}}}"));
        seeds.add(new ToolSeed(
                "task.claim", "claim_task", 76, false, false,
                "6.3GA 本人抢先接收个人并签待办，或认领、交回本人所属角色的共享任务。操作不会提交审批意见。",
                "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"operation\",\"taskInstanceId\"],\"properties\":{\"taskInstanceId\":{\"type\":\"string\",\"minLength\":1},\"operation\":{\"type\":\"string\",\"enum\":[\"receive\",\"claim\",\"unclaim\"]}}}",
                "{\"type\":\"object\",\"required\":[\"verified\",\"operation\",\"taskInstanceId\",\"processInstanceId\",\"nodeTaskCount\"],\"properties\":{\"verified\":{\"type\":\"boolean\"},\"operation\":{\"type\":\"string\"},\"taskInstanceId\":{\"type\":\"string\"},\"processInstanceId\":{\"type\":\"string\"},\"nodeTaskCount\":{\"type\":\"integer\"}}}"));
        seeds.addAll(AppLifecycleToolDefinitions.seeds());
        return seeds;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    static final class ToolSeed {

        private final String actionCode;
        private final String toolName;
        private final int sortNo;
        private final boolean readOnly;
        private final boolean idempotent;
        private final String description;
        private final String inputSchema;
        private final String outputSchema;

        ToolSeed(
                String actionCode,
                String toolName,
                int sortNo,
                boolean readOnly,
                boolean idempotent,
                String description,
                String inputSchema,
                String outputSchema) {
            this.actionCode = actionCode;
            this.toolName = toolName;
            this.sortNo = sortNo;
            this.readOnly = readOnly;
            this.idempotent = idempotent;
            this.description = description;
            this.inputSchema = inputSchema;
            this.outputSchema = outputSchema;
        }

        String actionCode() {
            return actionCode;
        }

        String toolName() {
            return toolName;
        }

        int sortNo() {
            return sortNo;
        }

        boolean destructive() {
            return "task.claim".equals(actionCode) || "task.collaborate".equals(actionCode) || "task.undo".equals(actionCode) || "process.revoke".equals(actionCode) || actionCode.startsWith("app.") && !"app.get".equals(actionCode) && !"app.create".equals(actionCode);
        }

        boolean readOnly() {
            return readOnly;
        }

        boolean idempotent() {
            return idempotent;
        }

        String description() {
            return description;
        }

        String inputSchema() {
            return inputSchema;
        }

        String outputSchema() {
            return outputSchema;
        }
    }

    /**
     * 6.3GA：判断异常是否来自大文本（WorkFlowBigText）存储链路。
     */
    private static boolean isBigTextStorageFailure(Throwable error) {
        Throwable cursor = error;
        int guard = 0;
        while (cursor != null && guard++ < 20) {
            String name = cursor.getClass().getName();
            if (name.contains("WorkFlowBigText")) {
                return true;
            }
            for (StackTraceElement frame : cursor.getStackTrace()) {
                if (frame.getClassName().contains("WorkFlowBigText")) {
                    return true;
                }
            }
            if (cursor.getCause() == cursor) {
                break;
            }
            cursor = cursor.getCause();
        }
        return false;
    }

}
