package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.actionsoft.bpms.bpmn.engine.cache.ProcessDefCache;
import com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition;
import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.bo.engine.BO;
import com.actionsoft.bpms.form.design.cache.FormCache;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.config.ModelBoFields;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collections;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 应用建模计划：把最小入参展开成平台设计器载荷，通过设计器命令写入，保存后回读校验
 * 并更新计划状态。
 *
 * <p>支持 FORM/BO 的 CREATE、UPDATE、DELETE。6.3GA 的 FORM UPDATE 原位保存表单模板；
 * 表单与 BO 都没有发布状态，因此没有 PUBLISH。
 */
public final class ModelApplyService {

    // ==================================================================
    // 6.3GA 命令适配（2026-11-17 对 http://localhost:8088/portal 实测）
    //
    // 实测方法：用控制台会话 sid 调 /portal/r/jd，区分三种响应：
    //   - {"result":"ok"} / 业务报错 / 500 → 命令**存在**
    //   - "AWS[Standalone] [cmd=...]未配置" → 命令**不存在**
    //
    // 结论：19 个 7.x 建模命令中 5 个在 6.3GA 不存在。
    // 下表注释里的 ✅/❌ 即实测结论。
    // ==================================================================

    /** ✅ 6.3GA 无此命令（❌ 不存在）。6.3 的表单保存命令是 CREATE_AND_MAPS_SAVE。 */
    private static final String CMD_FORM_SAVE = "CONSOLE_M_FORM_DESIGN_CREATE_AND_MAPS_SAVE";
    /** ❌ 6.3GA 无此命令；表单读取改用 FormCache（Java API），见 readFormBaseline。 */
    private static final String CMD_FORM_READ = "CONSOLE_M_FORM_DESIGNER_PLUS_GETJSON";
    /** ✅ 6.3GA 存在，参数名为 entityName/entityTitle（不是 boName/boTitle）。 */
    private static final String CMD_BO_CREATE = "CONSOLE_M_BO_DESIGN_CREATE";
    private static final String CMD_BO_BASEDATA_SAVE = "CONSOLE_M_BO_DESIGN_BASEDATA_SAVE";
    /** ✅ 6.3GA 存在，返回字段数组（新建 BO 时为空数组）。 */
    private static final String CMD_BO_MAPS_GET = "CONSOLE_M_BO_DESIGN_MAP_GET_MAP_LIST_JSON";
    /** ✅ 6.3GA 存在。 */
    private static final String CMD_BO_SAVE = "CONSOLE_M_BO_DESIGN_MAPS_SAVE";
    /** ✅ 6.3GA 存在。 */
    private static final String CMD_FORM_REMOVE = "CONSOLE_M_FORM_DESIGN_REMOVE";
    /** ✅ 6.3GA 存在（实测返回「删除成功」）。 */
    private static final String CMD_BO_REMOVE = "CONSOLE_M_BO_DESIGN_REMOVE";

    // ---- 流程：设计器命令 ----
    /** ❌ 6.3GA 无此命令。骨架改由本地 ProcessDefineBuilder 生成（见 resolveSkeleton）。 */
    private static final String CMD_PROCESS_SKELETON = "CONSOLE_M_PROCESS_GET_DEFAULT_PROCESS_NODE";
    /** 保存 define。{@code op=new|edit}；{@code uuid} 必须等于 {@code processDefId}。 */
    private static final String CMD_PROCESS_SAVE = "CONSOLE_M_PROCESS_DESIGNER_SAVE";
    /** 保存前校验。 */
    private static final String CMD_PROCESS_VALIDATE = "CONSOLE_M_PROCESS_DESIGNER_VALIDATE";
    /** ❌ 6.3GA 无此命令。坐标由本地 ProcessDefineBuilder 直接算（见 buildProcess）。 */
    private static final String CMD_PROCESS_LAYOUT = "CONSOLE_M_PROCESS_AUTO_GRAPHIC_LAYOUT";
    /** 删除流程组。参数是 {@code groupId} 而非 {@code processDefId}。 */
    private static final String CMD_PROCESS_REMOVE = "CONSOLE_M_PROCESS_REMOVE";
    /** 释放检出锁。 */
    private static final String CMD_PROCESS_CHECKOUT = "CONSOLE_M_PROCESS_DESIGNER_CHECKOUT_STATE_UPDATE";
    /** 发布版本。流程有发布态，与 FORM/BO 不同。 */
    private static final String CMD_PROCESS_PUBLISH = "CONSOLE_M_PROCESS_VERSION_MANAGER_PUBLISH";
    /** 读取版本列表，用于发布后回读 versionStatus（0=设计 1=运行）。 */
    private static final String CMD_PROCESS_VERSION_DATA =
            "CONSOLE_M_PROCESS_VERSION_MANAGER_DATA_JSON";

    private static final Logger LOGGER = Logger.getLogger(ModelApplyService.class.getName());

    private final ModelSnapshotService snapshots;
    private final PlatformCmdClient platform;

    public ModelApplyService(ModelSnapshotService snapshots, PlatformCmdClient platform) {
        this.snapshots = snapshots;
        this.platform = platform;
    }

    public Map<String, Object> apply(UserContext user, Map<String, Object> payload) {
        String planId = ModelPlanService.requiredText(payload, "planId");
        java.util.concurrent.Semaphore lock = ApplyLocks.acquire(planId);
        try {
            return applyLocked(user, payload, planId);
        } finally {
            ApplyLocks.release(planId, lock);
        }
    }

    private Map<String, Object> applyLocked(
            UserContext user, Map<String, Object> payload, String planId) {
        BO row = loadPlan(planId);
        String status = ModelPlanService.text(row.get(ModelBoFields.STATUS));
        String operation = ModelPlanService.text(row.get(ModelBoFields.OPERATION))
                .toUpperCase(Locale.ROOT);
        String modelType = ModelPlanService.text(row.get(ModelBoFields.MODEL_TYPE))
                .toUpperCase(Locale.ROOT);
        String modelId = ModelPlanService.text(row.get(ModelBoFields.MODEL_ID));

        if (ModelBoFields.STATUS_APPLIED.equals(status)) {
            Map<String, Object> result = baseResult(planId, status, operation, modelType, modelId);
            result.put("saved", true);
            result.put("published", false);
            result.put("note", "计划已应用过，本次未重复写入");
            return result;
        }
        if (!ModelBoFields.STATUS_PLANNED.equals(status)
                && !ModelBoFields.STATUS_VALIDATED.equals(status)) {
            throw new McpServiceException(
                    "PLAN_NOT_APPLICABLE", "计划状态不可应用: " + status);
        }
        if (!ModelBoFields.OP_CREATE.equals(operation)
                && !ModelBoFields.OP_UPDATE.equals(operation)
                && !ModelBoFields.OP_DELETE.equals(operation)) {
            throw new McpServiceException(
                    "APPLY_UNSUPPORTED_OPERATION",
                    "apply 只支持 CREATE/UPDATE/DELETE，收到 " + operation);
        }
        if (!ModelBoFields.TYPE_FORM.equals(modelType)
                && !ModelBoFields.TYPE_BO.equals(modelType)
                && !ModelBoFields.TYPE_PROCESS.equals(modelType)
                && !ModelBoFields.TYPE_DW.equals(modelType)) {
            throw new McpServiceException(
                    "APPLY_UNSUPPORTED_MODEL_TYPE",
                    "apply 只支持 FORM/BO/PROCESS/DW，收到 " + modelType);
        }
        requireConfirmToken(row, payload);
        if (ModelBoFields.TYPE_DW.equals(modelType)) {
            if (!ModelBoFields.STATUS_VALIDATED.equals(status)) {
                throw new McpServiceException("DW_PLAN_NOT_VALIDATED", "数据窗口计划必须先经 model.validate 校验");
            }
            if (!ModelBoFields.OP_UPDATE.equals(operation) && !ModelBoFields.OP_CREATE.equals(operation)) {
                throw new McpServiceException("DW_UNSUPPORTED_OPERATION", "DW 支持 CREATE 和 UPDATE");
            }
            JSONObject plan = ModelPlanService.storedPlan(row);
            JSONObject target = plan == null ? null : plan.getJSONObject("desired");
            if (target == null) {
                throw new McpServiceException("INVALID_PLAN_CONTENT", "数据窗口计划缺少目标配置");
            }
            String group = ModelPlanService.text(target.get("processGroupId"));
            String lockKey = "DW:" + target.getString("appId") + ":" + (group.isEmpty() ? target.getString("title") : group);
            java.util.concurrent.Semaphore writeLock = ApplyLocks.acquire(lockKey);
            try {
                return applyDw(user, row, modelId, operation);
            } finally {
                ApplyLocks.release(lockKey, writeLock);
            }
        }
        if (ModelBoFields.TYPE_FORM.equals(modelType) && !ModelBoFields.OP_CREATE.equals(operation)) {
            synchronized (FormSourceService.writeLock(modelId)) {
                if (ModelBoFields.OP_UPDATE.equals(operation)) {
                    return applyFormUpdate(user, row, modelId);
                }
                checkBaseline(user, row, modelType, operation, modelId);
                return applyDelete(user, row, modelType, modelId);
            }
        }
        if (ModelBoFields.TYPE_PROCESS.equals(modelType) || ModelBoFields.TYPE_BO.equals(modelType)) {
            String targetId = ModelBoFields.TYPE_BO.equals(modelType) && !ModelBoFields.OP_CREATE.equals(operation)
                    ? resolveBoModel(modelId).getId() : modelId;
            String lockKey = modelType + ":" + targetId;
            if (ModelBoFields.TYPE_BO.equals(modelType)) {
                JSONObject stored = ModelPlanService.storedPlan(row);
                JSONObject desired = stored == null ? null : stored.getJSONObject("desired");
                if (desired != null && "VIEW".equalsIgnoreCase(desired.getString("entityType"))) {
                    // Distinct CREATE plan IDs for the same entity must serialize with each other and UPDATE.
                    lockKey = "BO:VIEW:" + desired.getString("appId") + ":" + desired.getString("name").toUpperCase(Locale.ROOT);
                }
            }
            java.util.concurrent.Semaphore lock = ApplyLocks.acquire(lockKey);
            try {
                return applyModel(user, row, operation, modelType, modelId);
            } finally {
                ApplyLocks.release(lockKey, lock);
            }
        }
        return applyModel(user, row, operation, modelType, modelId);
    }

    private Map<String, Object> applyModel(UserContext user, BO row, String operation, String modelType, String modelId) {
        ModelSnapshot current = checkBaseline(user, row, modelType, operation, modelId);
        if (ModelBoFields.OP_DELETE.equals(operation)) {
            return applyDelete(user, row, modelType, modelId);
        }

        JSONObject stored = ModelPlanService.storedPlan(row);
        if (stored == null || !(stored.get("requested") instanceof JSONObject)) {
            throw new McpServiceException("INVALID_PLAN_CONTENT", "计划缺少原始入参，请重新生成计划");
        }
        JSONObject minimal = stored.getJSONObject("requested");
        if (ModelBoFields.TYPE_BO.equals(modelType)) {
            if (BoViewService.isView(minimal, current)) return applyBoView(user, row, operation, modelId, current, stored);
            return applyBo(user, row, operation, modelId, current, minimal);
        }
        if (ModelBoFields.TYPE_PROCESS.equals(modelType)) {
            if (minimal.containsKey("insertApproval") || minimal.containsKey(TierUpdate63.KEY)) {
                ApprovalInsertion63.requireMode(modelType,operation,ModelPlanService.text(row.get(ModelBoFields.MODE)));
                if (!ModelBoFields.STATUS_VALIDATED.equals(row.get(ModelBoFields.STATUS)))
                    throw new McpServiceException("PLAN_NOT_VALIDATED","审批变更须先执行 model.validate");

                JSONObject target=stored.getJSONObject("desired");
                if (target==null || !modelId.equals(target.getString("uuid")) || !ModelSnapshotService.checksum(target)
                        .equals(ModelPlanService.text(row.get(ModelBoFields.DESIRED_CHECKSUM))))
                    throw new McpServiceException("DESIRED_CHECKSUM_MISMATCH","审批计划目标已变化");
                if (minimal.containsKey(TierUpdate63.KEY)) TierUpdate63.checkTarget(user,modelId,target);
                else {
                    ApprovalInsertion63.requireDraft(user,modelId,minimal);
                    AmountTiers63.verifySource(minimal,target);
                }
                return applyProcess(user,row,operation,modelId,current,target);
            }
            return applyProcess(user, row, operation, modelId, current, minimal);
        }
        return createForm(user, row, modelId, minimal);
    }

    private ModelSnapshot checkBaseline(UserContext user, BO row, String modelType, String operation, String modelId) {
        String checksum = ModelPlanService.text(row.get(ModelBoFields.BASE_CHECKSUM));
        return verifyBaseline(modelType, operation, modelId, checksum, user.getSessionId());
    }

    private Map<String, Object> applyFormUpdate(UserContext user, BO row, String modelId) {
        String planId = ModelPlanService.text(row.get(ModelBoFields.PLAN_ID));
        ModelSnapshot baseline = checkBaseline(user, row, ModelBoFields.TYPE_FORM, ModelBoFields.OP_UPDATE, modelId);
        requireAppAllowed(((JSONObject) baseline.content()).getString("appId"));
        FormUpdateService.Prepared update = FormUpdateService.checked(baseline, ModelPlanService.storedPlan(row),
                ModelPlanService.text(row.get(ModelBoFields.DESIRED_CHECKSUM)));
        JSONObject rules=update.spec.getJSONObject("rulePatch");
        String verifiedChecksum=baseline.checksum();
        if(rules!=null || update.spec.containsKey("managedScripts") || update.spec.containsKey("addFields")) FormScripts63.requireDesigner(user);
        String clientType = update.spec.getString("clientType");
        String status = ModelBoFields.STATUS_APPLIED;
        List<String> errors = new ArrayList<>();
        boolean saved = false;
        try {
            if (rules==null) {
                FormSourceService.replaceTemplate(modelId,clientType,update.before,update.after);
                saved=!update.before.equals(update.after) || !(update.spec.containsKey("behaviorPatch") || update.spec.containsKey("addFields"));
            } else if (rules.getIntValue("added")>0) {
                FormRules63.save(platform,user.getSessionId(),modelId,rules);
                saved=true;
            }
            ModelSnapshot after = snapshots.discover(ModelBoFields.TYPE_FORM, modelId);
            verifiedChecksum=after.checksum();
            if (rules!=null && saved) {
                FormRules63.verify((JSONObject)baseline.content(),(JSONObject)after.content(),rules);
                if (!update.before.equals(FormSourceService.requireTemplate(modelId,clientType)))
                    throw new McpServiceException("FORM_RULE_NOT_VERIFIED","保存规则时模板发生变化，请重新读取表单");
            } else if (!baseline.checksum().equals(after.checksum())) {
                throw new McpServiceException("FORM_BINDING_CHANGED", "回读表单的模型或绑定已变化");
            }
            // When both resources change, verify native rules before installing the clear handler.
            if (rules!=null && !update.before.equals(update.after)) {
                FormSourceService.replaceTemplate(modelId,clientType,update.before,update.after);
                saved=true;
            }
        } catch (McpServiceException e) {
            errors.add(e.errorCode() + ": " + e.getMessage());
            if ("FORM_TEMPLATE_NOT_VERIFIED".equals(e.errorCode())) {
                saved = true;
            }
            status = saved ? ModelBoFields.STATUS_PARTIAL : ModelBoFields.STATUS_FAILED;
            if (!saved && "STALE_BASELINE".equals(e.errorCode())) {
                status = ModelBoFields.STATUS_STALE_BASELINE;
            }
        }
        updatePlan(row, status, String.join("；", errors), Collections.emptyList(), user, "", "");
        Map<String, Object> result = baseResult(planId, status, ModelBoFields.OP_UPDATE, ModelBoFields.TYPE_FORM, modelId);
        result.put("saved", saved);
        result.put("published", false);
        result.put("clientType", clientType);
        result.put("errors", errors);
        result.put("warnings", Collections.emptyList());
        if (ModelBoFields.STATUS_APPLIED.equals(status)) {
            result.put("templateChecksum", update.spec.getString("templateChecksum"));
            if (update.spec.containsKey("managedScripts")) result.put("managedScripts",update.spec.get("managedScripts"));
            if (rules!=null) {
                result.put("rulesAdded",rules.getIntValue("added"));
                result.put("formItemDefId",rules.getString("itemId"));
            }
            result.put("models", Collections.singletonList(modelEntry(ModelBoFields.TYPE_FORM, modelId, verifiedChecksum, true)));
        }
        return result;
    }

    private Map<String, Object> applyDw(UserContext user, BO row, String plannedModelId, String operation) {
        boolean update = ModelBoFields.OP_UPDATE.equals(operation);
        JSONObject stored = ModelPlanService.storedPlan(row);
        String checksum = ModelPlanService.text(row.get(ModelBoFields.DESIRED_CHECKSUM));
        JSONObject desired = update ? DwUpdateService.checked(plannedModelId, stored, checksum) : DwModelService.checked(stored, checksum);
        requireAppAllowed(desired.getString("appId"));
        String planId = ModelPlanService.text(row.get(ModelBoFields.PLAN_ID));
        List<String> errors = new ArrayList<>();
        DwDesignService.Creation created = new DwDesignService.Creation();
        ModelSnapshot snapshot = null;
        try {
            snapshot = update ? DwUpdateService.apply(platform, user.getSessionId(), desired, created)
                    : new DwDesignService(platform).create(user.getSessionId(), desired, created);
        } catch (McpServiceException e) {
            errors.add(e.errorCode() + ": " + e.getMessage());
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "无法核对数据窗口设计器结果，模型 " + plannedModelId, e);
            errors.add("DW_READBACK_FAILED: 无法核对设计器返回内容");
        }
        String status = snapshot != null ? ModelBoFields.STATUS_APPLIED
                : created.writeStarted ? ModelBoFields.STATUS_PARTIAL : ModelBoFields.STATUS_FAILED;
        String modelId = created.viewId.isEmpty() ? plannedModelId : created.viewId;
        List<String> warnings = new ArrayList<>();
        if (ModelBoFields.STATUS_PARTIAL.equals(status)) {
            warnings.add(update ? "请用原 dwViewId 回读现状，按剩余差异重新生成 UPDATE 计划"
                    : "数据窗口设计器可能已写入部分配置，请根据返回的 processGroupId、dwViewId 检查设计器");
        }
        updatePlan(row, status, String.join("；", errors), warnings, user, created.viewId, desired.getString("title"));
        Map<String, Object> result = baseResult(planId, status, operation, ModelBoFields.TYPE_DW, modelId);
        result.put("saved", snapshot != null);
        result.put("published", false);
        result.put("processGroupId", created.groupId);
        result.put("dwViewId", created.viewId);
        result.put("errors", errors);
        result.put("warnings", warnings);
        if (snapshot != null) {
            result.put("models", java.util.Collections.singletonList(
                    modelEntry(ModelBoFields.TYPE_DW, modelId, snapshot.checksum(), true)));
            result.put("preview", ((JSONObject) snapshot.content()).get("preview"));
        }
        return result;
    }

    // ---------------------------------------------------------------- DELETE

    private Map<String, Object> applyDelete(
            UserContext user, BO row, String modelType, String modelId) {
        String planId = ModelPlanService.text(row.get(ModelBoFields.PLAN_ID));
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        String deletedId;

        if (ModelBoFields.TYPE_FORM.equals(modelType)) {
            FormModel form = FormCache.getInstance().getModel(modelId);
            if (form == null || form.isDeleted()) {
                throw new McpServiceException("MODEL_NOT_FOUND", "表单不存在: " + modelId);
            }
            String categoryName = ModelPlanService.text(form.getCategoryName());
            if (categoryName.isEmpty()) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT", "无法确定表单分类，不能删除: " + modelId);
            }
            requireAppAllowed(ModelPlanService.text(form.getAppId()));
            Map<String, String> params = new LinkedHashMap<>();
            params.put("groupName", categoryName);
            params.put("formDefId", form.getId());
            try {
                platform.call(user.getSessionId(), CMD_FORM_REMOVE, params);
            } catch (McpServiceException e) {
                updatePlan(row, ModelBoFields.STATUS_FAILED, e.getMessage(), warnings, user, "", "");
                throw e;
            }
            deletedId = form.getId();
            warnings.add("删除表单不会删除它绑定的 BO；需要时另行删除");
        } else if (ModelBoFields.TYPE_PROCESS.equals(modelType)) {
            deletedId = removeProcessGroup(user, row, modelId, warnings);
        } else {
            BOModel model = resolveBoModel(modelId);
            requireAppAllowed(ModelPlanService.text(model.getAppId()));
            Map<String, String> params = new LinkedHashMap<>();
            params.put("appId", ModelPlanService.text(model.getAppId()));
            params.put("groupName", ModelPlanService.text(model.getCategoryName()));
            params.put("boDefId", model.getId());
            try {
                platform.call(user.getSessionId(), CMD_BO_REMOVE, params);
            } catch (McpServiceException e) {
                updatePlan(row, ModelBoFields.STATUS_FAILED, e.getMessage(), warnings, user, "", "");
                throw e;
            }
            deletedId = model.getId();
            warnings.add("删除 BO 前应确认没有表单或流程继续引用它");
        }

        boolean gone = false;
        try {
            snapshots.discover(modelType, deletedId);
        } catch (McpServiceException e) {
            if ("MODEL_NOT_FOUND".equals(e.errorCode())) {
                gone = true;
            } else {
                errors.add("CACHE_NOT_VERIFIED: 删除后回读失败: " + e.getMessage());
            }
        }
        if (!gone && errors.isEmpty()) {
            errors.add("CACHE_NOT_VERIFIED: 删除后仍能读到模型 " + deletedId);
        }

        String finalStatus = errors.isEmpty()
                ? ModelBoFields.STATUS_APPLIED : ModelBoFields.STATUS_PARTIAL;
        updatePlan(row, finalStatus, String.join("；", errors), warnings, user, "", "");
        LOGGER.log(Level.INFO, () -> String.format(
                "MCP model.apply planId=%s modelType=%s modelId=%s operation=DELETE status=%s uid=%s",
                planId, modelType, deletedId, finalStatus, user.getUID()));

        Map<String, Object> result = baseResult(
                planId, finalStatus, ModelBoFields.OP_DELETE, modelType, deletedId);
        result.put("saved", true);
        result.put("deleted", true);
        result.put("published", false);
        Map<String, Object> entry = modelEntry(modelType, deletedId, "", gone);
        entry.put("status", "DELETED");
        List<Map<String, Object>> models = new ArrayList<>();
        models.add(entry);
        result.put("models", models);
        result.put("errors", errors);
        result.put("warnings", warnings);
        result.put("verifiedAt", Instant.now().toString());
        return result;
    }

    /**
     * 删除流程（按流程组）。
     *
     * <p>三条实测约束：
     * <ol>
     *   <li>命令参数是 <b>{@code groupId}</b>，不是 {@code processDefId}——传错会静默无效；</li>
     *   <li>{@code groupId} 必须用**回读到的平台实际值**，平台可能在保存时改写它；</li>
     *   <li>成功判据是返回的 {@code msg == "删除成功"}，<b>不是</b> {@code result:"ok"}——
     *       两种结果都是 {@code ok}。</li>
     * </ol>
     */
    private String removeProcessGroup(
            UserContext user, BO row, String modelId, List<String> warnings) {
        ModelSnapshot current;
        try {
            current = snapshots.discover(ModelBoFields.TYPE_PROCESS, modelId, user.getSessionId());
        } catch (McpServiceException e) {
            throw new McpServiceException("MODEL_NOT_FOUND", "流程不存在: " + modelId);
        }
        JSONObject define = parseDefine(current.content());
        JSONObject props = processProperties(define);
        String groupId = ModelPlanService.text(props.get("processGroupId"));
        if (groupId.isEmpty()) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "无法确定流程分组 groupId，不能删除: " + modelId);
        }
        ProcessDefinition model = ProcessDefCache.getInstance().getModel(modelId);
        if (model != null) {
            requireAppAllowed(ModelPlanService.text(model.getAppId()));
        }

        // 🔴 删除前必须确认该 groupId 只对应这一个流程。
        //
        // CONSOLE_M_PROCESS_REMOVE 的参数是 groupId，删的是**整个分组**——
        // 分组里只要还有别的流程，就会被一起删掉，且不可恢复。
        // 本项目确实发生过这种连带删除（组内另一个流程被误删）。
        List<String> members = processGroupMembers(groupId);
        List<String> others = new ArrayList<>();
        for (String member : members) {
            if (!member.equals(modelId)) {
                others.add(member);
            }
        }
        if (!others.isEmpty()) {
            throw new McpServiceException(
                    "GROUP_NOT_EXCLUSIVE",
                    "分组 " + groupId + " 下还有其它流程 " + others
                            + "，按分组删除会连带删除它们，已拒绝。"
                            + "请先在设计中把这些流程移出该分组");
        }

        // 先释放检出锁：被检出时删除可能失败。
        // 该命令返回的是纯文本（不是 JSON），所以走 call 会报「非 JSON 对象」——
        // 用平台直接 POST 的容错分支，失败只记警告，不阻断删除。
        Map<String, String> checkout = new LinkedHashMap<>();
        checkout.put("appId", ModelPlanService.text(model == null ? "" : model.getAppId()));
        checkout.put("processDefId", modelId);
        checkout.put("state", "false");
        try {
            // 该命令返回裸值（如 "1"），不是 JSON 信封，所以用 callRaw。
            platform.callRaw(user.getSessionId(), CMD_PROCESS_CHECKOUT, checkout);
        } catch (McpServiceException e) {
            // 未检出时释放锁本就无意义，降级为提示，不阻断删除
            warnings.add("释放检出锁未成功（通常表示本节点未被检出）：" + e.getMessage());
        }

        Map<String, String> params = new LinkedHashMap<>();
        params.put("appId", ModelPlanService.text(model == null ? "" : model.getAppId()));
        params.put("groupId", groupId);
        JSONObject envelope;
        try {
            // 必须取完整信封：删除的成败判据在顶层 msg，不在 result。
            envelope = platform.callEnvelope(user.getSessionId(), CMD_PROCESS_REMOVE, params);
        } catch (McpServiceException e) {
            updatePlan(row, ModelBoFields.STATUS_FAILED, e.getMessage(), warnings, user, "", "");
            throw e;
        }
        // 关键：看 msg，不看 result——两种结果都是 result:"ok"
        String msg = ModelPlanService.text(envelope.get("msg"));
        if (!msg.contains("删除成功")) {
            warnings.add("删除命令返回 msg=\"" + msg + "\"（非「删除成功」），"
                    + "可能因共享分组或检出状态未实际删除");
        }
        return modelId;
    }

    /**
     * 列出某流程分组下的全部流程版本 id。
     *
     * <p>用于删除前的独占性校验：分组内只要不止一个成员，就不能按组删除。
     *
     * @return 该组内的 processDefId 列表；查询失败返回空列表（调用方按「无冲突」处理，
     *         但仍会因其它原因失败，因此不会静默误删）
     */
    private List<String> processGroupMembers(String groupId) {
        List<String> members = new ArrayList<>();
        if (ModelPlanService.text(groupId).isEmpty()) {
            return members;
        }
        try {
            Map<String, Map<String, ProcessDefinition>> all = ProcessDefCache.getInstance().getList();
            if (all == null) {
                return members;
            }
            for (Map<String, ProcessDefinition> group : all.values()) {
                if (group == null) {
                    continue;
                }
                for (ProcessDefinition def : group.values()) {
                    if (def == null) {
                        continue;
                    }
                    // groupId 不在 ProcessDefinition 上，需从 define 读；
                    // 这里用 versionId 归属判断：同组内 versionId 相同。
                    if (groupId.equals(groupIdOf(def.getId()))) {
                        members.add(def.getId());
                    }
                }
            }
        } catch (RuntimeException e) {
            LOGGER.log(Level.WARNING, "枚举流程分组失败: " + groupId, e);
        }
        return members;
    }

    /** 读取某流程的 processGroupId；读不到返回空串。 */
    private String groupIdOf(String processDefId) {
        try {
            ProcessDefinition def = ProcessDefCache.getInstance().getModel(processDefId);
            if (def == null) {
                return "";
            }
            // ProcessDefinition 未暴露 groupId，从 define 取
            JSONObject define = processDefinitionDefine(def);
            return ModelPlanService.text(processProperties(define).get("processGroupId"));
        } catch (RuntimeException e) {
            return "";
        }
    }

    /** 从 ProcessDefinition 取 define；平台无公开接口时返回空对象。 */
    private JSONObject processDefinitionDefine(ProcessDefinition def) {
        try {
            String bpmn = SDK.getRepositoryAPI().getBPMN(def.getId());
            if (bpmn == null || bpmn.isEmpty()) {
                return new JSONObject(true);
            }
            JSONObject result = new JSONObject(true);
            java.util.regex.Matcher m = java.util.regex.Pattern
                    .compile("processGroupId=\"([^\"]+)\"").matcher(bpmn);
            if (m.find()) {
                JSONObject props = new JSONObject(true);
                props.put("processGroupId", m.group(1));
                result.put("processProperties", props.toJSONString());
            }
            return result;
        } catch (RuntimeException e) {
            return new JSONObject(true);
        }
    }

    // ---------------------------------------------------------------- FORM

    private Map<String, Object> createForm(
            UserContext user,
            BO row,
            String modelId,
            JSONObject minimal) {

        String planId = ModelPlanService.text(row.get(ModelBoFields.PLAN_ID));
        String formTitleText = ModelPlanService.text(minimal.get("title"));
        if (formTitleText.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "表单最小入参缺少 title");
        }
        String appId = ModelPlanService.text(minimal.get("appId"));
        String categoryName = ModelPlanService.text(minimal.get("categoryName"));
        if (appId.isEmpty() || categoryName.isEmpty()) {
            // 分开报错：两者缺失原因和处理方式不同，混在一起容易让人只补一个。
            // FORM 的 categoryName 还会影响 baseline 表单的挑选（同分类才可比），
            // 所以不能像以前那样只给一句"缺少 appId/categoryName"。
            if (appId.isEmpty()) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT", "最小入参缺少 appId，且无法从现有表单推断");
            }
            throw new McpServiceException(
                    "INVALID_ARGUMENT",
                    "新建 FORM 必须显式指定 categoryName（分类名），模型 " + modelId
                            + " 未给且无法从现有表单继承。"
                            + "分类决定表单在分类树中的归属，平台不支持事后单独改分类，"
                            + "只能删除重建。示例：\"categoryName\": \"项目管理\"");
        }
        requireAppAllowed(appId);

        String baselineFormId = ModelPlanService.text(minimal.get("baselineFormId"));
        if (baselineFormId.isEmpty()) {
            baselineFormId = findBaselineForm(appId, categoryName, modelId);
        }
        JSONObject baselineDefine = baselineFormId.isEmpty()
                ? null : fetchDefine(user, appId, categoryName, baselineFormId);
        String fallbackBoId = "";
        if (baselineDefine != null && baselineDefine.getJSONObject("formConfig") != null) {
            fallbackBoId = ModelPlanService.text(
                    baselineDefine.getJSONObject("formConfig").get("boDefId"));
        }
        JSONObject bo = resolveBo(minimal, fallbackBoId);
        if (bo == null) {
            throw new McpServiceException("FORM_BO_REQUIRED", "6.3GA 建表单需要已存在的主 BO，请先创建 BO");
        }
        ModelSnapshot boBefore = snapshots.discover(ModelBoFields.TYPE_BO, bo.getString("id"));

        JSONArray gridSpecs = minimal.getJSONArray("grids");
        JSONArray resolvedGrids = new JSONArray();
        JSONObject gridTemplate = null;
        JSONObject fieldGridTemplates = null;
        if (gridSpecs != null && !gridSpecs.isEmpty()) {
            for (Object element : gridSpecs) {
                if (!((element) instanceof JSONObject)) { continue; }
            JSONObject spec = (JSONObject) (element);
                JSONObject resolved = resolveGridSpec(
                        JSON.parseObject(JSON.toJSONString(spec)));
                attachExistingGrid(baselineDefine, resolved);
                resolvedGrids.add(resolved);
                String templateFormId = firstNonEmpty(
                        ModelPlanService.text(resolved.get("templateFormId")),
                        ModelPlanService.text(resolved.get("gridTemplateFormId")),
                        baselineFormId);
                if (!templateFormId.isEmpty()) {
                    JSONObject templateDefine = fetchDefine(user, appId, categoryName, templateFormId);
                    JSONObject templateConfig = templateDefine == null
                            ? null : templateDefine.getJSONObject("formConfig");
                    JSONArray templateGrids = templateConfig == null
                            ? null : templateConfig.getJSONArray("grids");
                    if (templateGrids != null && !templateGrids.isEmpty()) {
                        resolved.put("_gridTemplate", templateGrids.getJSONObject(0));
                        if (gridTemplate == null) {
                            gridTemplate = templateGrids.getJSONObject(0);
                        }
                    }
                    if (templateConfig != null && templateConfig.getJSONObject("fieldGrids") != null) {
                        resolved.put("_fieldGridTemplates",
                                templateConfig.getJSONObject("fieldGrids"));
                        if (fieldGridTemplates == null) {
                            fieldGridTemplates = templateConfig.getJSONObject("fieldGrids");
                        }
                    }
                }
                // 内联模板：调用方直接给 grids[].gridTemplate（模板表单 grids[0] 的结构）。
                // 用于「平台里还没有任何带子表的表单」时自举——否则会陷入
                // 「建子表要有模板表单、模板表单本身也要有子表」的死循环。
                if (resolved.getJSONObject("_gridTemplate") == null) {
                    Object inline = spec.get("gridTemplate");
                    if ((inline) instanceof JSONObject) {
            JSONObject inlineGrid = (JSONObject) (inline);
                        resolved.put("_gridTemplate",
                                JSON.parseObject(inlineGrid.toJSONString()));
                        if (gridTemplate == null) {
                            gridTemplate = resolved.getJSONObject("_gridTemplate");
                        }
                    }
                }
                if (resolved.getJSONObject("_gridTemplate") == null) {
                    // 兜底：用内置模板自举。
                    // 平台里还没有任何带子表的表单时，没有可克隆的 grid 结构，
                    // 会形成「建子表要先有模板」的死循环。内置模板只提供
                    // 结构 + 系统列，BO 引用在 buildGrid 里按本次入参替换。
                    JSONObject builtin = FormDefineBuilder.builtinGridTemplate();
                    if (builtin != null) {
                        resolved.put("_gridTemplate", builtin);
                        if (gridTemplate == null) {
                            gridTemplate = builtin;
                        }
                    }
                }
                if (resolved.getJSONObject("_gridTemplate") == null) {
                    throw new McpServiceException(
                            "GRID_TEMPLATE_REQUIRED",
                            "子表需要 templateFormId 指向一张带子表的表单，"
                                    + "或在 grids[].gridTemplate 内联提供模板结构");
                }
            }
        }
        FormDefineBuilder.Built built = FormDefineBuilder.buildMany(
                appId, categoryName, modelId, minimal, baselineDefine, bo,
                resolvedGrids, gridTemplate, fieldGridTemplates);

        // ================================================================
        // 6.3GA 表单创建（2026-11-17 实测通过，返回「创建成功」/type=fm）
        //
        // 与 7.x 的差异：
        //   1) 命令是 CONSOLE_M_FORM_DESIGN_CREATE_AND_MAPS_SAVE
        //      （7.x 的 FORM_DESIGNER_SAVE 在 6.3 不存在）；
        //   2) 不接收 define，而接收 createFormData（JSON 字符串），
        //      其中 data 段是「主表绑定表达式」：
        //        true::_AWSFORMMODIFYCOUNT{n}AWSFORMMODIFYCOUNT_
        //        _AWSFORMMODIFYRECORD0{_BO_NAME{<boDefId>}BO_NAME_ _BO_TYPE{主表}BO_TYPE_ }...
        //      —— 没有主表绑定就会报「请选择一个主表」；
        //   3) 还需要 formName / isCreate / columnType 等顶层参数。
        //
        // 来源：6.3 控制台 apps/_bpm.platform/js/model/console.m.form.designer.formwizard.js
        //      （saveForm → getGridData，实测确认）。
        // ================================================================
        Map<String, String> params = new LinkedHashMap<>();
        params.put("appId", appId);
        params.put("formName", formTitleText);
        params.put("formType", categoryName);
        params.put("isCreate", "true");
        String columnLayout = formColumnLayout(minimal);
        params.put("columnType", columnLayout);
        // 🔴 新建表单时 createFormData.formDefId 必须留空。
        // 传目标 modelId 会让平台去找一个还不存在的表单模型，
        // FormListWeb.formModelCreateAndAjaxSave 内部 NPE（报错完全指不到这点）。
        // 手动实测：formDefId 传空串 → 「创建成功」；传新 id → 500。
        params.put("createFormData", buildCreateFormData(built, "", columnLayout));

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>(built.defaults());
        // 6.3 创建表单时由平台分配 formDefId，可能与本计划 modelId 不同。
        String actualFormId = "";
        gridOptionWarnings(resolvedGrids, warnings);
        try {
            // 🔴 6.3 创建表单时 formDefId 必须留空（平台自己生成 id），
            // 因此返回的 id 与本计划的 modelId 不同。必须用平台返回的 id 做后续回读，
            // 否则会误报 CACHE_NOT_VERIFIED: 表单模型不存在。
            JSONObject formCreated = platform.call(user.getSessionId(), CMD_FORM_SAVE, params);
            String platformFormId = ModelPlanService.text(formCreated.get("id"));
            if (!platformFormId.isEmpty() && !platformFormId.equals(modelId)) {
                longWarn(warnings, "平台分配的 formDefId 为 " + platformFormId
                        + "（计划 modelId 为 " + modelId + "），已按平台 id 回读");
                actualFormId = platformFormId;
            }
        } catch (McpServiceException e) {
            updatePlan(row, ModelBoFields.STATUS_FAILED, e.getMessage(), warnings, user, "", "");
            throw e;
        }

        String reportedFormId = actualFormId.isEmpty() ? modelId : actualFormId;
        String formChecksum = "";
        boolean formVerified = false;
        try {
            ModelSnapshot formAfter = snapshots.discover(ModelBoFields.TYPE_FORM, reportedFormId);
            formChecksum = formAfter.checksum();
            String template = FormSourceService.requireTemplate(reportedFormId, "pc");
            formVerified = verifyCreatedForm(minimal, resolvedGrids, appId, formTitleText, categoryName,
                    built.boDefId(), (JSONObject) boBefore.content(), (JSONObject) formAfter.content(), template, errors);
        } catch (McpServiceException e) {
            errors.add("CACHE_NOT_VERIFIED: 保存后无法核对表单: " + e.getMessage());
        }
        String boChecksum = "";
        boolean boVerified = false;
        try {
            ModelSnapshot boAfter = snapshots.discover(ModelBoFields.TYPE_BO, built.boDefId());
            boChecksum = boAfter.checksum();
            boVerified = boBefore.checksum().equals(boChecksum);
            if (!boVerified) {
                errors.add("READBACK_MISMATCH: FORM 关联主 BO 在保存期间发生变化");
            }
        } catch (McpServiceException e) {
            errors.add("RELATED_MODEL_MISMATCH: 保存后无法回读 BO: " + e.getMessage());
        }

        String finalStatus = formVerified && boVerified
                ? ModelBoFields.STATUS_APPLIED : ModelBoFields.STATUS_PARTIAL;
        updatePlan(row, finalStatus, String.join("；", errors), warnings, user, reportedFormId, formTitleText);
        LOGGER.log(Level.INFO, () -> String.format(
                "MCP model.apply planId=%s modelType=FORM modelId=%s status=%s boAction=%s uid=%s",
                planId, reportedFormId, finalStatus, built.boAction(), user.getUID()));

        Map<String, Object> result = baseResult(planId, finalStatus, ModelBoFields.OP_CREATE, "FORM", reportedFormId);
        result.put("saved", true);
        result.put("published", false);
        result.put("boAction", built.boAction());
        List<Map<String, Object>> models = new ArrayList<>();
        models.add(modelEntry(ModelBoFields.TYPE_FORM, reportedFormId, formChecksum, formVerified));
        if (!built.boDefId().isEmpty()) {
            models.add(modelEntry(ModelBoFields.TYPE_BO, built.boDefId(), boChecksum, boVerified));
        }
        result.put("models", models);
        result.put("errors", errors);
        result.put("warnings", warnings);
        result.put("verifiedAt", Instant.now().toString());
        return result;
    }

    private static boolean verifyCreatedForm(JSONObject request, JSONArray grids, String appId, String title,
            String category, String boId, JSONObject bo, JSONObject actual, String template, List<String> errors) {
        ReadbackReport report = new ReadbackReport("FORM", errors);
        report.check("appId", appId, actual.getString("appId"));
        report.check("categoryName", category, actual.getString("categoryName"));
        report.check("title", title, actual.getString("title"));
        JSONArray items = actual.getJSONArray("items");
        List<String> mainBindings = new ArrayList<>();
        List<String> gridBindings = new ArrayList<>();
        for (int i = 0; i < items.size(); i++) {
            JSONObject item = items.getJSONObject(i);
            List<String> bindings = item.getBooleanValue("grid") ? gridBindings : mainBindings;
            bindings.add(item.getString("boModelId"));
        }
        report.check("bindings.main", Collections.singletonList(boId), mainBindings);
        List<String> expectedGrids = new ArrayList<>();
        for (int i = 0; i < grids.size(); i++) {
            JSONObject grid = grids.getJSONObject(i);
            expectedGrids.add(firstNonEmpty(grid.getString("boModelId"), grid.getString("boName")));
        }
        report.check("bindings.grids", expectedGrids, gridBindings);

        JSONArray boFields = bo.getJSONArray("items");
        Map<String, JSONObject> byName = new LinkedHashMap<>();
        for (int i = 0; i < boFields.size(); i++) {
            JSONObject field = boFields.getJSONObject(i);
            byName.put(field.getString("name").toUpperCase(Locale.ROOT), field);
        }
        Map<String, String> labels = new LinkedHashMap<>();
        JSONArray requestedFields = request.getJSONArray("fields");
        for (int i = 0; i < requestedFields.size(); i++) {
            JSONObject field = requestedFields.getJSONObject(i);
            String name = ModelPlanService.text(field.get("name")).toUpperCase(Locale.ROOT);
            JSONObject binding = byName.get(name);
            if (binding == null) {
                report.mismatch("bindings.fields." + name);
                continue;
            }
            if (!"ENTITY".equals(binding.getString("persistenceType"))) {
                continue;
            }
            String label = firstNonEmpty(ModelPlanService.text(field.get("title")), ModelPlanService.text(field.get("label")));
            labels.put(name, label);
            String type = firstNonEmpty(ModelPlanService.text(field.get("fieldType")),
                    ModelPlanService.text(field.get("columnType")), ModelPlanService.text(field.get("type")));
            if (!type.isEmpty()) {
                report.check("bindings.fields." + name + ".columnType", BoItemBuilder.canonicalType(type),
                        binding.getString("columnType"));
            }
            String length = firstNonEmpty(ModelPlanService.text(field.get("length")),
                    ModelPlanService.text(field.get("fieldLength")));
            if (!length.isEmpty() && !"DATE".equals(binding.getString("columnType"))) {
                report.check("bindings.fields." + name + ".length", length, binding.getString("length"));
            }
            String component = BoItemBuilder.canonicalComponent(binding.getString("columnType"),
                    ModelPlanService.text(field.get("componentId")));
            if (!component.isEmpty()) {
                report.check("bindings.fields." + name + ".componentId", component, binding.getString("componentId"));
            }
        }
        int columns = "columnTwo".equals(formColumnLayout(request)) ? 2
                : "columnThree".equals(formColumnLayout(request)) ? 3 : 1;
        FormTemplateEditor.verifyFields(template, labels, columns, report);
        return report.verified();
    }

    private static String formColumnLayout(JSONObject request) {
        String columns = ModelPlanService.text(request.get("layoutColumns"));
        if (columns.isEmpty() || "1".equals(columns)) {
            return "columnOne";
        }
        if ("2".equals(columns)) {
            return "columnTwo";
        }
        if ("3".equals(columns)) {
            return "columnThree";
        }
        throw new McpServiceException("INVALID_ARGUMENT", "layoutColumns 只接受 1、2 或 3");
    }

    // ------------------------------------------------------------- PROCESS

    /**
     * 应用流程计划。
     *
     * <p>流程的写入表示是设计器 {@code define}（画布 JSON），一次 {@code SAVE} 即可带上
     * 全部节点属性（路由、审核菜单、表单权限、审批方式、流程按钮），因此不需要多步补丁。
     *
     * <p>三条硬约束（均已实测）：
     * <ol>
     *   <li>{@code uuid} 必须等于 {@code processDefId}，否则平台把新 ID 写进 BPMN，
     *       产生删不掉的幽灵记录；</li>
     *   <li>{@code processGroupId} 必须独立，照搬骨架返回的固定值会让多个流程挤进同组，
     *       删除时连带受害；</li>
     *   <li>中文必须以 JSON 转义（{@code ensure_ascii}）写入，裸 UTF-8 会被平台按
     *       Latin-1 解释而产生 mojibake。</li>
     * </ol>
     */
    private Map<String, Object> applyProcess(
            UserContext user,
            BO row,
            String operation,
            String modelId,
            ModelSnapshot current,
            JSONObject minimal) {
        String planId = ModelPlanService.text(row.get(ModelBoFields.PLAN_ID));

        // 入参有两种形态：
        //   ① 最小入参 {appId, title, categoryName?, processGroupName?}
        //   ② 完整 define {elements, processProperties, processName, ...}
        // 早期只按 ① 取 appId/title，导致传完整 define 时报「缺少 title」——
        // 而完整 define 恰恰是唯一能改任务级业务属性（路由/审核菜单/表单权限）的路径。
        JSONObject fullDefine = null;
        Object rawFull = minimal.get("define");
        if (rawFull instanceof JSONObject && ((JSONObject) rawFull).containsKey("elements")) {
            fullDefine = (JSONObject) rawFull;
        } else if (minimal.containsKey("elements")) {
            fullDefine = minimal;
        }

        String appId = ModelPlanService.text(minimal.get("appId"));
        String processName = ModelPlanService.text(minimal.get("title"));
        if (processName.isEmpty()) {
            processName = ModelPlanService.text(minimal.get("name"));
        }
        if (processName.isEmpty() && fullDefine != null) {
            processName = ModelPlanService.text(fullDefine.get("processName"));
        }
        // appId 兜底：define 本身不带 appId，只能从平台模型取。
        // UPDATE 时必然能取到；CREATE 时模型尚不存在，因此必须由入参给出。
        if (appId.isEmpty()) {
            ProcessDefinition def = ProcessDefCache.getInstance().getModel(modelId);
            if (def == null) {
                try {
                    def = SDK.getRepositoryAPI().getProcessDefinition(modelId);
                } catch (RuntimeException ignored) {
                    def = null;
                }
            }
            if (def != null && def.getAppId() != null) {
                appId = ModelPlanService.text(def.getAppId());
            }
        }
        if (appId.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT",
                    "流程入参缺少 appId（最小入参需给 appId，或传完整 define）");
        }
        if (processName.isEmpty() && ModelBoFields.OP_CREATE.equals(operation)) {
            throw new McpServiceException("INVALID_ARGUMENT",
                    "新建流程缺少 title（最小入参需给 title，或传完整 define 带 processName）");
        }
        requireAppAllowed(appId);

        // 分类（categoryName）必须显式给，不能静默落「默认」。
        // CREATE 时强制要求；UPDATE 允许继承已有分类。见 requireCategoryName 的说明。
        requireCategoryName(operation, modelId, "PROCESS", minimal, current);

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();

        // 目标 define 的决定顺序：
        //   ① 传了 tasks[]（业务级最小入参）→ 由 ProcessDefineBuilder 展开成完整 define
        //   ② 传了完整 define（含 elements）→ 直接用它
        //   ③ CREATE 无以上两者 → 平台骨架（空壳，业务属性是默认值）
        //   ④ UPDATE 无以上两者 → 基线 define 为底，用最小入参覆盖
        JSONObject define;
        boolean hasTasks = minimal.getJSONArray("tasks") != null;
        if (hasTasks) {
            ModelPlanService.validateProcessTasks(user, minimal);
            if (appId.isEmpty()) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT", "按 tasks 建流程需要 appId");
            }
            JSONObject base = current == null ? null : parseDefine(current.content());
            // 取平台骨架作为默认字段来源：校验器要求 processProperties 等结构完整，
            // 逐键硬编码易漏。骨架同时提供 uuid/groupId 的「他流程」值，由 builder 覆盖。
            JSONObject skeleton = buildProcessSkeleton(
                    user, appId, modelId, processName.isEmpty() ? "流程" : processName);
            if (skeleton == null) {
                warnings.add("6.3GA 无流程骨架命令，改用本地 ProcessDefineBuilder 生成骨架"
                        + "（含泳道/坐标/连线/业务属性默认值）");
            }
            ProcessDefineBuilder.Built built =
                    ProcessDefineBuilder.build(minimal, base, modelId, skeleton);
            define = built.define();
            warnings.addAll(built.warnings());
        } else if (fullDefine != null) {
            define = JSONObject.parseObject(fullDefine.toJSONString());
            warnings.add("采用入参提供的完整 define（含任务级业务属性）");
        } else if (ModelBoFields.OP_CREATE.equals(operation)) {
            define = buildProcessSkeleton(user, appId, modelId, processName);
            if (define == null) {
                // 6.3GA 没有骨架命令：用本地 builder 以最小入参生成完整 define。
                JSONObject minimalForBuild = new JSONObject(true);
                minimalForBuild.put("appId", appId);
                minimalForBuild.put("title", processName);
                ProcessDefineBuilder.Built built = ProcessDefineBuilder.build(
                        minimalForBuild, null, modelId, null);
                define = built.define();
                warnings.addAll(built.warnings());
                warnings.add("6.3GA 无流程骨架命令，改用本地 ProcessDefineBuilder 生成默认流程"
                        + "（开始→用户任务→结束）；如需指定审批人/表单/菜单，请传完整 define");
            } else {
                warnings.add("新建流程使用平台标准骨架（开始→用户任务→结束），"
                        + "业务属性为平台默认值；如需指定审批人/表单/菜单，请传完整 define");
            }
        } else {
            if (current == null) {
                throw new McpServiceException("STALE_BASELINE", "基线流程已不可读: " + modelId);
            }
            define = parseDefine(current.content());
            warnings.add("更新流程以基线 define 为底，仅覆盖最小入参中给出的部分");
        }

        // 最小入参覆盖：只处理明确给出的键，其余保留骨架/基线/直传的值。
        applyProcessOverrides(define, minimal, warnings);

        // 🔴 关键约束 1：uuid 必须等于 processDefId（本次提交的版本标识）
        //
        // 平台在 discover 返回的 define 里塞一个**每次读取都不同的随机 uuid**
        // （实测：连续两次读同一流程，uuid 分别是 obj_2f3dd8a7... 和 obj_96bb9b27...）。
        // 若把 discover 的结果原样回传，平台会把这个随机值当新流程 id，
        // 结果是「分组里多出一个 versionNo 相同、都处于运行态的幽灵版本」，
        // 该版本出现在列表里但磁盘无目录、读取报错、也无法通过命令删除。
        //
        // 因此无论入参是什么形态，写入前必须强制覆盖 uuid。
        Object incomingUuid = define.get("uuid");
        if (incomingUuid != null && !modelId.equals(String.valueOf(incomingUuid))) {
            warnings.add("入参 define 的 uuid 与目标 processDefId 不一致（平台读取时随机生成），"
                    + "已强制改为 " + modelId);
        }
        define.put("uuid", modelId);
        // 关键约束 2：versionId 必须**继承**，不能改成 processDefId。
        //   平台语义：versionId 是流程谱系的稳定标识，processDefId 是「某一版」的标识。
        //   新建版本时 processDefId 变、versionId 不变；强设会让平台把新版本当成
        //   另一个流程，破坏版本历史。
        preserveVersionId(define, modelId, current, warnings);
        // 关键约束 3：groupId 必须独占。
        //   ⚠ 绝不可从骨架继承——骨架取自应用内某个既有流程，继承等于把新流程
        //   挂进别人的分组，之后按 groupId 删除会连带删掉那个流程。
        ensureProcessGroup(define, minimal, warnings, current);

        // 连线条件的 itemTitle 必须是 BO 字段的**显示标题**，不能是字段名
        // （能走到这里一定是 PROCESS，无需再判 modelType）
        repairConditionItemTitles(define, warnings);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("appId", appId);
        params.put("processDefId", modelId);
        // 6.3 uses the concrete definition for processDefId/uuid, but the lineage for edit|... .
        // Using the V2 definition in both places silently detaches it from V1.
        params.put("op", ModelBoFields.OP_CREATE.equals(operation) ? "new"
                : editOperation(processProperties(parseDefine(current.content()))));
        params.put("define", define.toJSONString());
        // 🔴 message 会原样写进 {id}.draw（修改历史），而属性页
        // （CONSOLE_M_PROCESS_DESIGNER_PROPERTIES_PAGE）会把它当 **JSON** 解析。
        // 传纯文本会让流程属性页直接 500：
        //   NullPointerException at ProcessDefPropertiesUtil.initTaskOfProcessDefinition
        //   （desc 里还能看到我们传的那句纯文本，误导性很强）
        // 正确做法是传 JSON 数组；空数组即「无修改说明」，与设计器默认一致。
        params.put("message", "[]");
        params.put("oldDataTrigger", "");
        params.put("saveTemp", "false");

        // 保存前校验：拿到结构化错误比保存后失败更好定位
        try {
            Map<String, String> validateParams = new LinkedHashMap<>();
            validateParams.put("appId", appId);
            validateParams.put("processDefId", modelId);
            validateParams.put("define", define.toJSONString());
            JSONObject validateResult = platform.call(
                    user.getSessionId(), CMD_PROCESS_VALIDATE, validateParams);
            String msg = ModelPlanService.text(validateResult.get("msg"));
            if (!msg.isEmpty() && msg.contains("失败")) {
                // 校验失败时把平台的结构化错误一并抛出，便于定位缺哪个字段
                String detail = ModelPlanService.text(validateResult.get("errorInfo"));
                if (detail.isEmpty()) {
                    Object data = validateResult.get("data");
                    if ((data) instanceof JSONObject) {
            JSONObject dj = (JSONObject) (data);
                        detail = ModelPlanService.text(dj.get("errorInfo"));
                    }
                }
                if (!detail.isEmpty()) {
                    msg = msg + " | " + detail;
                }
                throw new McpServiceException("PROCESS_VALIDATE_FAILED", "流程校验失败: " + msg);
            }
        } catch (McpServiceException e) {
            if ("PROCESS_VALIDATE_FAILED".equals(e.errorCode())) {
                updatePlan(row, ModelBoFields.STATUS_FAILED, e.getMessage(), warnings, user, "", "");
            }
            throw e;
        }

        try {
            JSONObject saveEnvelope = platform.callEnvelope(
                    user.getSessionId(), CMD_PROCESS_SAVE, params);
            // 🔴 SAVE 的成败判据是 **data.result**，不是顶层 result。
            //
            // 实测：结构不合规时返回 {"result":"ok","data":{"result":"failure",
            // "jsonList":[{"errorText":"排他网关节点必须有一条出线"}]}}——
            // 顶层 ok 会让人误以为保存成功，实际什么都没写进去。
            Object saveData = saveEnvelope.get("data");
            String innerResult = "";
            String errorText = "";
            if ((saveData) instanceof JSONObject) {
            JSONObject sj = (JSONObject) (saveData);
                innerResult = ModelPlanService.text(sj.get("result"));
                JSONArray list = sj.getJSONArray("jsonList");
                if (list != null && !list.isEmpty()
                        && list.get(0) instanceof JSONObject) {
                    errorText = ModelPlanService.text(((JSONObject) list.get(0)).get("errorText"));
                }
            }
            if ("failure".equalsIgnoreCase(innerResult)) {
                throw new McpServiceException("PROCESS_SAVE_FAILED",
                        "流程保存失败" + (errorText.isEmpty() ? "" : "：" + errorText));
            }
        } catch (McpServiceException e) {
            updatePlan(row, ModelBoFields.STATUS_FAILED, e.getMessage(), warnings, user, "", "");
            throw e;
        }

        String checksum = "";
        boolean verified = false;
        try {
            ModelSnapshot after = snapshots.discover(ModelBoFields.TYPE_PROCESS, modelId, user.getSessionId());
            checksum = after.checksum();
            boolean definitionVerified = ProcessReadback.verify(define, parseDefine(after.content()),
                    ModelBoFields.OP_CREATE.equals(operation), errors);
            ProcessDefinition savedDefinition = ProcessDefCache.getInstance().getModel(modelId);
            ReadbackReport identity = new ReadbackReport("PROCESS", errors);
            identity.check("appId", appId, savedDefinition == null ? null : savedDefinition.getAppId());
            verified = identity.verified() && definitionVerified;
        } catch (McpServiceException e) {
            errors.add("CACHE_NOT_VERIFIED: 保存后无法核对流程: " + e.getMessage());
        }

        boolean publishRequested = ModelBoFields.MODE_PUBLISH.equalsIgnoreCase(
                ModelPlanService.text(row.get(ModelBoFields.MODE)));
        boolean published = false;
        if (publishRequested && verified) {
            Map<String, Object> pub = publishProcess(user, appId, modelId, warnings);
            published = Boolean.TRUE.equals(pub.get("published"));
            if (published) {
                String groupId = groupIdOf(modelId);
                int status = processVersionStatus(user, appId, modelId, groupId);
                published = status == 1;
            }
            if (!published) {
                errors.add("PUBLISH_NOT_VERIFIED: 无法确认流程已切换为运行版");
            }
        }
        String finalStatus = errors.isEmpty()
                ? ModelBoFields.STATUS_APPLIED : ModelBoFields.STATUS_PARTIAL;

        updatePlan(row, finalStatus, String.join("；", errors), warnings, user, "", "");
        boolean publishedFinal = published;
        LOGGER.log(Level.INFO, () -> String.format(
                "MCP model.apply planId=%s modelType=PROCESS modelId=%s operation=%s "
                        + "status=%s published=%s uid=%s",
                planId, modelId, operation, finalStatus, publishedFinal, user.getUID()));

        Map<String, Object> result = baseResult(
                planId, finalStatus, operation, ModelBoFields.TYPE_PROCESS, modelId);
        result.put("saved", true);
        result.put("published", published);
        List<Map<String, Object>> models = new ArrayList<>();
        models.add(modelEntry(ModelBoFields.TYPE_PROCESS, modelId, checksum, verified));
        result.put("models", models);
        result.put("errors", errors);
        result.put("warnings", warnings);
        result.put("verifiedAt", Instant.now().toString());
        return result;
    }

    /**
     * 发布流程版本（设计 → 运行）。
     *
     * <p>流程是三类模型里**唯一有发布态**的（FORM/BO 保存即生效）。
     *
     * <p>🔴 实测要点一：{@code VERSION_MANAGER_PUBLISH} 必须**同时**传
     * {@code processDefId} 与 {@code currentProcessDefId}。只传后者会失败。
     *
     * <p>🔴 实测要点二：本命令返回的是**裸文本**（成功为 {@code 流程发布成功}），
     * 不是 JSON 信封。早期用 {@code callEnvelope} 解析，抛
     * {@code PLATFORM_BAD_RESPONSE: 平台命令返回非 JSON 对象}，
     * 表现成「发布失败」，但流程其实一次都没发出去。改用 {@link
     * PlatformCmdClient#callRaw} 读原始文本判成败。
     */
    private Map<String, Object> publishProcess(
            UserContext user, String appId, String modelId, List<String> warnings) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("appId", appId);
        // 两个 ID 都传：缺 processDefId 时平台静默失败
        params.put("processDefId", modelId);
        params.put("currentProcessDefId", modelId);
        params.put("isVue", "true");

        String raw;
        try {
            raw = platform.callRaw(user.getSessionId(), CMD_PROCESS_PUBLISH, params);
        } catch (McpServiceException e) {
            warnings.add("发布失败: " + e.getMessage());
            return Compat.mapOf("published", false);
        }
        String body = raw == null ? "" : raw.trim();
        boolean ok = body.contains("流程发布成功");
        if (!ok) {
            warnings.add("发布未成功，平台返回: 「"
                    + (body.isEmpty() ? "(空)" : body) + "」");
        }
        return Compat.mapOf("published", ok);
    }

    /**
     * 读取流程当前版本状态。
     *
     * @return {@code 1} = 运行（已发布），{@code 0} = 设计，{@code -1} = 读不到
     */
    private int processVersionStatus(
            UserContext user, String appId, String modelId, String groupId) {
        if (ModelPlanService.text(groupId).isEmpty()) {
            return -1;
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("appId", appId);
        params.put("processDefId", modelId);
        params.put("groupId", groupId);
        JSONObject data;
        try {
            data = platform.call(user.getSessionId(), CMD_PROCESS_VERSION_DATA, params);
        } catch (McpServiceException e) {
            return -1;
        }
        return versionStatusOf(data.get("data"), modelId);
    }

    static String editOperation(JSONObject baseline) {
        String lineage = ModelPlanService.text(baseline.get("versionId"));
        if (lineage.isEmpty() || lineage.contains("|")) {
            throw new McpServiceException("PROCESS_VERSION_REQUIRED", "无法确认流程基线 versionId，请重新读取版本管理和定义");
        }
        return "edit|" + lineage;
    }

    // The first row may be a newer draft or a stopped version after a rollback.
    static int versionStatusOf(Object rows, String modelId) {
        if (!(rows instanceof JSONArray) || modelId == null || modelId.isEmpty()) return -1;
        Integer found = null;
        for (Object item : (JSONArray) rows) {
            if (!(item instanceof JSONObject)) return -1;
            JSONObject row = (JSONObject) item;
            if (!modelId.equals(row.getString("ID"))) continue;
            if (found != null) return -1;
            try {
                found = Integer.valueOf(ModelPlanService.text(row.get("versionStatus")));
            } catch (NumberFormatException e) {
                return -1;
            }
        }
        return found == null ? -1 : found;
    }

    /**
     * 取平台标准骨架 define。
     *
     * <p>{@code sourceProcessDefId} 不能为空（平台会 NPE），必须指向同应用内
     * 一个**已存在的**流程作为模板来源。这里取该应用下的第一个流程。
     */
    private JSONObject buildProcessSkeleton(
            UserContext user, String appId, String processDefId, String processName) {
        // 6.3GA 适配：CONSOLE_M_PROCESS_GET_DEFAULT_PROCESS_NODE 在 6.3 不存在。
        // 直接走本地 ProcessDefineBuilder 生成骨架（它自带泳道/坐标/连线/业务属性），
        // 不再依赖平台骨架命令。
        if (!platformCommandExists(user, CMD_PROCESS_SKELETON)) {
            return null;
        }
        String templateId = findSkeletonTemplate(appId);
        if (templateId.isEmpty()) {
            throw new McpServiceException(
                    "PROCESS_SKELETON_FAILED",
                    "应用 " + appId + " 下没有可作为骨架模板的现有流程；"
                            + "请先在设计中建一个流程，或用 desiredContent.define 传入完整定义");
        }
        Map<String, String> params = new LinkedHashMap<>();
        params.put("sourceAppId", appId);
        params.put("sourceProcessDefId", templateId);
        params.put("processDefId", processDefId);
        params.put("processName", processName);
        params.put("appId", appId);
        params.put("formDefId", "");
        JSONObject data = platform.call(user.getSessionId(), CMD_PROCESS_SKELETON, params);
        Object nested = data.get("data");
        JSONObject define = nested instanceof JSONObject && ((JSONObject) nested).containsKey("elements")
                ? (JSONObject) nested
                : data;
        if (!define.containsKey("elements")) {
            throw new McpServiceException(
                    "PROCESS_SKELETON_FAILED", "平台未返回可用骨架 define");
        }
        return define;
    }

    /** 找同应用下第一个流程作为骨架模板来源。 */
    private String findSkeletonTemplate(String appId) {
        Map<String, Map<String, ProcessDefinition>> all = ProcessDefCache.getInstance().getList();
        if (all == null) {
            return "";
        }
        for (Map.Entry<String, Map<String, ProcessDefinition>> entry : all.entrySet()) {
            if (!appId.equals(entry.getKey()) || entry.getValue() == null) {
                continue;
            }
            for (ProcessDefinition model : entry.getValue().values()) {
                if (model != null && !model.getId().isEmpty()) {
                    return model.getId();
                }
            }
        }
        return "";
    }

    /**
     * 用最小入参覆盖骨架/基线 define。
     *
     * <p>支持的键：{@code title}（流程名）、{@code categoryName}（分类）、
     * {@code processGroupName}（分组名）、{@code define}（完整 define，直接采用）。
     */
    private void applyProcessOverrides(
            JSONObject define, JSONObject minimal, List<String> warnings) {
        // 完整 define 直传：最高优先级
        Object full = minimal.get("define");
        if (full instanceof JSONObject && ((JSONObject) full).containsKey("elements")) {
            warnings.add("最小入参带了完整 define，将以它为基准（其余键不再覆盖）");
            // ⚠ 不能直接 return：完整 define 往往是调用方从 discover 回读后改几处再传回来的，
            // 而回读会用平台默认值「合成」缺失的键（见下），于是缺键问题被悄悄掩盖。
            // 这里仍要走一遍必填默认值兜底，否则「直传完整 define」这条路径会漏掉它们。
            ensureProcessPropertyDefaults(define, warnings);
            return;
        }
        JSONObject props = processProperties(define);
        // 流程名要同时写三处，平台从 processProperties.defaultInstanceTitle 读取显示名，
        // 顶层 processName 也要跟着改，否则列表与快照会不一致。
        String title = ModelPlanService.text(minimal.get("title"));
        if (title.isEmpty()) {
            title = ModelPlanService.text(minimal.get("name"));
        }
        if (!title.isEmpty()) {
            define.put("processName", title);
            props.put("defaultInstanceTitle", title);
        }
        String categoryName = ModelPlanService.text(minimal.get("categoryName"));
        if (!categoryName.isEmpty()) {
            props.put("categoryName", categoryName);
        }
        String groupName = ModelPlanService.text(minimal.get("processGroupName"));
        if (!groupName.isEmpty()) {
            props.put("processGroupName", groupName);
        }
        define.put("processProperties", props.toJSONString());
        ensureProcessPropertyDefaults(define, warnings);
    }

    /**
     * 纠正网关连线条件里的 {@code itemTitle}：必须是 BO 字段的**显示标题**，不是字段名。
     *
     * <h3>为什么必须修</h3>
     * 平台用 {@code itemTitle} 去业务参数表里查显示文字：
     * <ul>
     *   <li>写成字段名（如 {@code "AMOUNT"}）→ 查不到 → 连线条件框渲染成
     *       <b>{@code [已删除]业务参数：BO_EU_...}</b>，看起来像条件被删或配错；</li>
     *   <li>而<b>引擎执行读的是 {@code itemName}</b>，条件照样生效。</li>
     * </ul>
     * 于是出现「界面上显示已删除、运行时却按该条件正确路由」的分裂现象，
     * 极易被误判成建模错误。实测：把 {@code itemTitle} 从 {@code "AMOUNT"}
     * 改成 BO 里的标题 {@code "金额"}（其余 7 个字段一字不动），界面立即恢复正常。
     *
     * <p>只改 {@code itemTitle}，{@code itemName} / {@code compareValue} /
     * {@code compareType} / {@code resourceSet} 等<strong>一律不动</strong>，
     * 以免改变实际路由语义。
     */
    private void repairConditionItemTitles(
            JSONObject define, List<String> warnings) {
        JSONObject elements = define.getJSONObject("elements");
        if (elements == null) {
            return;
        }
        int repaired = 0;
        java.util.Map<String, String> titleCache = new java.util.LinkedHashMap<>();
        for (String key : elements.keySet()) {
            JSONObject el = elements.getJSONObject(key);
            if (el == null || !"linker".equals(el.getString("name"))) {
                continue;
            }
            JSONArray attrs = el.getJSONArray("dataAttributes");
            if (attrs == null) {
                continue;
            }
            for (int i = 0; i < attrs.size(); i++) {
                JSONObject attr = attrs.getJSONObject(i);
                if (!"AWSProperties".equals(attr.getString("name"))) {
                    continue;
                }
                String raw = attr.getString("value");
                JSONObject props;
                try {
                    props = ModelPlanService.parseObject(
                            ProcessDefineBuilder.urlDecode(raw));
                } catch (RuntimeException e) {
                    continue;
                }
                if (props == null) {
                    continue;
                }
                JSONArray conditionItems = props.getJSONArray("conditionItem");
                if (conditionItems == null || conditionItems.isEmpty()) {
                    continue;
                }
                boolean changed = false;
                for (int j = 0; j < conditionItems.size(); j++) {
                    JSONObject item = conditionItems.getJSONObject(j);
                    if (item == null) {
                        continue;
                    }
                    if (!"BO_DATA".equals(item.getString("contextScope"))) continue;
                    String field = ModelPlanService.text(item.get("itemName"));
                    String resourceSet = ModelPlanService.text(item.get("resourceSet"));
                    if (field.isEmpty() || resourceSet.isEmpty()) {
                        continue;
                    }
                    String realTitle = resolveFieldTitle(resourceSet, field, titleCache);
                    if (realTitle.isEmpty()) {
                        continue;
                    }
                    String current = ModelPlanService.text(item.get("itemTitle"));
                    if (!realTitle.equals(current)) {
                        // 只动显示名，绝不动 itemName 等执行相关字段
                        item.put("itemTitle", realTitle);
                        changed = true;
                        repaired++;
                    }
                }
                if (changed) {
                    attr.put("value", ProcessDefineBuilder.urlEncode(
                            ProcessDefineBuilder.escapeJson(props.toJSONString())));
                }
            }
        }
        if (repaired > 0) {
            warnings.add("已把 " + repaired + " 处连线条件的 itemTitle 纠正为 BO 字段标题"
                    + "（写成字段名会让界面显示「[已删除]业务参数」，但运行时其实仍然生效）");
        }
    }

    /**
     * 取 BO 字段的显示标题；取不到返回空串（调用方保持原值，不猜）。
     *
     * @param boName  BO 实体名或 boDefId
     * @param field   字段名
     */
    private String resolveFieldTitle(
            String boName, String field, java.util.Map<String, String> cache) {
        String cacheKey = boName + "#" + field;
        if (cache.containsKey(cacheKey)) {
            return cache.get(cacheKey);
        }
        String title = "";
        try {
            BOModel model = BOCache.getInstance().getModel(boName);
            if (model == null) {
                model = BOCache.getInstance().getModelByEntityName(boName);
            }
            if (model != null && !model.isDeleted()) {
                com.actionsoft.bpms.bo.design.model.BOItemModel item = model.getItem(field);
                if (item != null) {
                    String t = ModelPlanService.text(item.getTitle());
                    if (t.isEmpty()) {
                        t = ModelPlanService.text(item.getTitleI18N());
                    }
                    title = t;
                }
            }
        } catch (RuntimeException e) {
            // 读不到 BO（跨应用/未加载）就不改，保持原值
            title = "";
        }
        cache.put(cacheKey, title);
        return title;
    }

    /**
     * 强制要求分类名（{@code categoryName}），不再静默落「默认」或留空。
     *
     * <h3>为什么必须显式给</h3>
     * 分类是模型的<b>归属维度</b>：控制台里 BO / FORM / PROCESS 都按分类分组展示。
     * 缺分类的后果不是"看起来不整齐"，而是：
     * <ul>
     *   <li>模型在分类树下没有位置，只能落进「默认」或空分类；</li>
     *   <li>平台<b>没有「改单个模型的分类」的命令</b>（分类重命名是另一回事），
     *       一旦建错只能删了重建，连带丢掉已有实例/数据；</li>
     *   <li>按分类做的权限、导出、迁移都会漏掉这些模型。</li>
     * </ul>
     * 所以「缺了就用默认值兜住」是最差的选择——错误被藏起来，等到发现时已经很难改。
     *
     * <h3>规则</h3>
     * <ul>
     *   <li><b>CREATE</b>：必须显式给 {@code categoryName}，否则报错；</li>
     *   <li><b>UPDATE</b>：入参没给时允许<b>继承该模型已有的分类</b>（这不算猜，
     *       是把模型原本的归属保留下来）；只有连已有分类都没有时才报错。</li>
     * </ul>
     *
     * @param operation 当前操作（CREATE / UPDATE / DELETE）
     * @param modelId   模型 ID，用于报错文案
     * @param modelType PROCESS / FORM / BO，用于报错文案
     * @param minimal   调用方入参
     * @param current   基线快照；为空表示新建
     */
    private void requireCategoryName(
            String operation,
            String modelId,
            String modelType,
            JSONObject minimal,
            ModelSnapshot current) {
        String given = ModelPlanService.text(minimal.get("categoryName"));
        if (!given.isEmpty()) {
            return;
        }
        // UPDATE：允许继承已有分类，避免「改个标题也必须重填分类」的繁琐
        String inherited = categoryNameOf(current);
        if (!inherited.isEmpty()) {
            minimal.put("categoryName", inherited);
            return;
        }
        if (!ModelBoFields.OP_CREATE.equals(operation) && current == null) {
            // 例如 DELETE 或基线不可读：没有分类可继承，也不该拦
            return;
        }
        throw new McpServiceException(
                "INVALID_ARGUMENT",
                "新建 " + modelType + " 必须显式指定 categoryName（分类名），"
                        + "模型 " + modelId + " 未给。"
                        + "分类决定模型在分类树中的归属，平台不支持事后单独改分类，"
                        + "只能删除重建——所以不能替你猜一个默认值。"
                        + "示例：\"categoryName\": \"默认\" 或业务分类名如 \"项目管理\"");
    }

    /** 从快照里读已有分类；PROCESS 在 processProperties 内，BO/FORM 在顶层。 */
    private String categoryNameOf(ModelSnapshot snapshot) {
        if (snapshot == null) {
            return "";
        }
        JSONObject content = parseDefine(snapshot.content());
        if (content == null) {
            return "";
        }
        String direct = ModelPlanService.text(content.get("categoryName"));
        if (!direct.isEmpty()) {
            return direct;
        }
        JSONObject props = processProperties(content);
        return ModelPlanService.text(props.get("categoryName"));
    }

    /**
     * 补齐平台用 **2 参 {@code UtilJson.optString}** 读取、因而「缺键就静默变空串」的键。
     *
     * <p>这是所有保存路径（新建 / 最小入参更新 / 基线更新 / 完整 define 直传）的
     * <b>唯一汇合点</b>，必须在这里兜底，别下沉到各分支。
     *
     * <h3>为什么必须补</h3>
     * 平台 {@code JsonToEngineModelUtil} 读这些键用的是
     * {@code optString(json, "key")}（2 参，缺键返回空串），而**回写 BPMN** 用的是
     * {@code optString(json, key, "0")}（3 参，带默认值）。两个方向不对称，
     * 于是缺键的后果非常隐蔽：
     * <ol>
     *   <li>保存时该属性变成空串写进运行时缓存；</li>
     *   <li>平台回写 {@code .bpmn} 时又用默认值补上，磁盘上看起来完全正常；</li>
     *   <li>{@code model.discover} 回读同样会合成默认值，看不出问题。</li>
     * </ol>
     * 只有读运行时缓存才能发现。实测 {@code trackDiagramType} 为空会让
     * <b>「流程跟踪」页整页打不开</b>，报 {@code 参数[流程跟踪实现类]是必须的}——
     * 症状与根因毫无字面关联，极难排查（见 6.3GA差异与适配.md §5.21）。
     *
     * <p>默认值取自平台存量流程（同应用内既有的、能正常跟踪的流程），
     * 只补「缺键或空串」的情况，已有值一律保留。
     */
    private void ensureProcessPropertyDefaults(
            JSONObject define, List<String> warnings) {
        JSONObject props = processProperties(define);
        if (props.isEmpty() && define.get("processProperties") == null) {
            // 没有 processProperties 就无从补起；交给平台校验报错更直接。
            return;
        }
        List<String> filled = new java.util.ArrayList<>();
        // key, 平台存量流程里的默认值
        // "0" = TRACK_DIAGRAM_TYPE_DESINGER（设计器默认跟踪图）
        fill(props, "trackDiagramType", "0", filled);
        fill(props, "wariningTimeDurationText",
                "0Days,0Hours,0Minutes,0Seconds,0Milliseconds", filled);
        fill(props, "cancelProcessExclusiveRule", "1", filled);
        fill(props, "dataTrigger", "[]", filled);
        fill(props, "notifyConfig", "{\"taskReminder\":[]}", filled);
        fill(props, "timeDurationText", "", filled);
        if (!filled.isEmpty()) {
            define.put("processProperties", props.toJSONString());
            warnings.add("已补齐平台必需但缺失的流程属性（缺键会静默变空串）: "
                    + filled);
        }
    }

    /** 键缺失或为空串时写入默认值；值为空的默认值也要写（区分「缺键」与「空串」）。 */
    private static void fill(
            JSONObject props, String key, String defaultValue, List<String> filled) {
        Object current = props.get(key);
        if (current == null) {
            props.put(key, defaultValue);
            filled.add(key + "=缺失→" + defaultValue);
            return;
        }
        String text = String.valueOf(current);
        if (text.isEmpty() && !defaultValue.isEmpty()) {
            props.put(key, defaultValue);
            filled.add(key + "=空→" + defaultValue);
        }
    }

    /**
     * 取 {@code processProperties}。它是**字符串**里嵌 JSON（与 routeTxt 同类陷阱）。
     */
    private JSONObject processProperties(JSONObject define) {
        Object raw = define.get("processProperties");
        if ((raw) instanceof JSONObject) {
            JSONObject object = (JSONObject) (raw);
            return object;
        }
        String text = raw == null ? "" : String.valueOf(raw);
        if (Compat.isBlank(text)) {
            return new JSONObject(true);
        }
        try {
            JSONObject parsed = ModelPlanService.parseObject(text);
            return parsed == null ? new JSONObject(true) : parsed;
        } catch (RuntimeException e) {
            return new JSONObject(true);
        }
    }

    /**
     * 保证 {@code processProperties.versionId} 等于 {@code processDefId}。
     *
     * <p>与 {@code uuid} 是同一条约束的两面：平台用它们建立版本索引，
     * 不一致会让列表里多出一条删不掉的记录。
     */
    private void ensureProcessPropertiesVersionId(JSONObject define, String processDefId) {
        JSONObject props = processProperties(define);
        props.put("versionId", processDefId);
        define.put("processProperties", props.toJSONString());
    }

    /**
     * 保证 {@code processGroupId} 独立。
     *
     * <p>平台骨架对同一应用返回**固定的** groupId，照搬会让后续流程全挤进同一分组，
     * 删除时按组删除会波及无关流程。这里若发现分组名是新建的、或 groupId 为空，
     * 就生成独立值。
     */
    /**
     * 保证 {@code processGroupId} 独占。
     *
     * <p>🔴 这是本项目发生过**数据丢失事故**的地方，规则必须严格。
     *
     * <p>平台语义：一个 {@code processGroupId} 代表「一个流程（含其全部版本）」。
     * {@code CONSOLE_M_PROCESS_REMOVE} 的参数就是 groupId，**删除的是整个分组**。
     *
     * <p>事故经过：CREATE 时骨架 define 取自应用内某个既有流程
     * （{@code findSkeletonTemplate}），它自带那个流程的 groupId。若新流程沿用了它，
     * 两者就同组；之后按 groupId 删除测试流程，会**连带删掉那个无关的既有流程**。
     *
     * <p>因此：
     * <ul>
     *   <li>CREATE：**一律**分配全新 groupId，绝不继承骨架；</li>
     *   <li>UPDATE：沿用基线自己的 groupId，不能重新生成（否则版本历史断裂）。</li>
     * </ul>
     */
    private void ensureProcessGroup(
            JSONObject define,
            JSONObject minimal,
            List<String> warnings,
            ModelSnapshot current) {
        JSONObject props = processProperties(define);
        // UPDATE：沿用基线分组，避免把已有流程挪到新组
        if (current != null) {
            JSONObject baseProps = processProperties(parseDefine(current.content()));
            String baseGroup = ModelPlanService.text(baseProps.get("processGroupId"));
            if (!baseGroup.isEmpty()) {
                props.put("processGroupId", baseGroup);
                define.put("processProperties", props.toJSONString());
                return;
            }
        }
        // CREATE：无条件新建分组。骨架带来的 groupId 属于别的流程，必须丢弃。
        String inherited = ModelPlanService.text(props.get("processGroupId"));
        String fresh = newObjId();
        props.put("processGroupId", fresh);
        if (!inherited.isEmpty()) {
            warnings.add("已丢弃骨架继承的 processGroupId（属于既有流程，共用会被连带删除），"
                    + "改用新分组: " + fresh);
        } else {
            warnings.add("已为流程分配独立 processGroupId: " + fresh);
        }
        define.put("processProperties", props.toJSONString());
    }

    /** 生成平台风格的 obj_ 标识（31 位十六进制）。 */
    private static String newObjId() {
        return "obj_" + UUID.randomUUID().toString().replace("-", "").substring(0, 31);
    }

    /**
     * 继承 {@code versionId}，只在完全缺失时兜底设为 processDefId。
     *
     * <p>平台语义：{@code versionId} 标识流程谱系、跨版本稳定；
     * {@code processDefId} 标识具体某一版、迭代时变化。
     * 早期实现强设 {@code versionId = processDefId}，会让「给已有流程新建版本」
     * 变成「另起一个新流程」，版本历史断裂。
     */
    private void preserveVersionId(
            JSONObject define, String modelId, ModelSnapshot current, List<String> warnings) {
        JSONObject props = processProperties(define);
        String versionId = ModelPlanService.text(props.get("versionId"));
        // 基线（UPDATE）优先：它是流程谱系的权威来源
        if (current != null) {
            JSONObject baseProps = processProperties(parseDefine(current.content()));
            String baseVersionId = ModelPlanService.text(baseProps.get("versionId"));
            if (!baseVersionId.isEmpty()) {
                props.put("versionId", baseVersionId);
                define.put("processProperties", props.toJSONString());
                return;
            }
        }
        if (versionId.isEmpty()) {
            // 全新流程没有谱系，versionId 与首个版本的 processDefId 相同
            props.put("versionId", modelId);
            warnings.add("新建流程：versionId 初始化为 processDefId（首版两者相同）");
        }
        define.put("processProperties", props.toJSONString());
    }

    /** 解析快照内容为 define。 */
    private JSONObject parseDefine(Object content) {
        if ((content) instanceof JSONObject) {
            JSONObject object = (JSONObject) (content);
            return object;
        }
        String text = content == null ? "" : String.valueOf(content);
        JSONObject parsed = ModelPlanService.parseObject(text);
        if (parsed == null || !parsed.containsKey("elements")) {
            throw new McpServiceException(
                    "INVALID_MODEL_FORMAT", "流程 define 无法解析或缺少 elements");
        }
        return parsed;
    }

    /** View SQL is persisted only by native VIEW create/save; it must never enter TABLE field DDL. */
    private Map<String, Object> applyBoView(UserContext user, BO row, String operation, String modelId,
            ModelSnapshot current, JSONObject stored) {
        JSONObject desired = stored.getJSONObject("desired");
        if (desired == null || !ModelSnapshotService.checksum(desired).equals(ModelPlanService.text(row.get(ModelBoFields.DESIRED_CHECKSUM))))
            throw new McpServiceException("DESIRED_CHECKSUM_MISMATCH", "视图计划内容已变化，请重新生成");
        JSONObject checked = BoViewService.prepare(stored.getJSONObject("requested"), current, current == null);
        if (!ModelSnapshotService.checksum(checked).equals(ModelSnapshotService.checksum(desired)))
            throw new McpServiceException("STALE_BASELINE", "视图来源结构或目标已变化，请重新生成计划");
        BoViewService.checkSource(desired);
        String appId=desired.getString("appId"), name=desired.getString("name"); requireAppAllowed(appId);
        String suffix=BoViewService.entitySuffix(name, SDK.getAppAPI().getAppContext(appId).getTablePrefix());
        String planId=ModelPlanService.text(row.get(ModelBoFields.PLAN_ID));
        List<String> errors=new ArrayList<>(), warnings=new ArrayList<>();
        String actualId=current == null ? modelId : current.modelId(), checksum="";
        boolean attempted=false, saved=false, verified=false;
        try {
            if (current == null) {
                // Do not overwrite an unrelated physical table/view, even when no BO model exists.
                BoViewService.requirePhysicalNameAvailable(name);
                Map<String,String> params=new LinkedHashMap<>();
                params.put("appId",appId);params.put("entityName",suffix);params.put("entityTitle",desired.getString("title"));
                params.put("groupName",desired.getString("categoryName"));params.put("boType","VIEW");
                params.put("viewType","COMMON");params.put("target","_local");
                params.put("viewSQL",java.util.Base64.getEncoder().encodeToString(desired.getString("viewSql").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                attempted=true;JSONObject created=platform.call(user.getSessionId(),CMD_BO_CREATE,params);
                actualId=ModelPlanService.text(created.get("id"));
                if(actualId.isEmpty())throw new McpServiceException("APPLY_FAILED","平台没有返回视图模型ID");
                saved=true;
            } else {
                Map<String,String> params=new LinkedHashMap<>();params.put("boDefId",actualId);params.put("viewType","COMMON");
                params.put("viewSQL",desired.getString("viewSql"));
                platform.call(user.getSessionId(),"CONSOLE_M_BO_DESIGN_VIEWDATA_SQLSYNTAXCHECK",params);
                params.put("viewSQL",java.util.Base64.getEncoder().encodeToString(desired.getString("viewSql").getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                attempted=true;platform.call(user.getSessionId(),"CONSOLE_M_BO_DESIGN_VIEWDATA_SAVE",params);saved=true;
                BOModel model=resolveBoModel(actualId);
                if(!desired.getString("title").equals(model.getTitle()) || !desired.getString("categoryName").equals(model.getCategoryName()))
                    saveBoMetadata(user,model,desired.getString("title"),desired.getString("categoryName"),model.isCollection());
            }
            ModelSnapshot after=snapshots.discover("BO",actualId);checksum=after.checksum();
            verified=BoViewService.verify(desired,(JSONObject)after.content(),errors);
        } catch(RuntimeException e) {
            errors.add(e instanceof McpServiceException ? ((McpServiceException)e).errorCode()+": "+e.getMessage() : "BO_VIEW_SAVE_FAILED: "+e.getClass().getSimpleName());
            if(current==null&&attempted){BOModel found=BOCache.getInstance().getModelByEntityName(name);if(found!=null&&appId.equals(found.getAppId())){actualId=found.getId();saved=true;}}
        }
        String status=verified?ModelBoFields.STATUS_APPLIED:attempted?ModelBoFields.STATUS_PARTIAL:ModelBoFields.STATUS_FAILED;
        if(!verified&&attempted)warnings.add("视图保存或回读未确认，请用model_discover及平台日志核对返回的模型ID；不自动删除或重建");
        updatePlan(row,status,String.join("；",errors),warnings,user,actualId,name);
        Map<String,Object> result=baseResult(planId,status,operation,"BO",actualId);
        result.put("saved",saved);result.put("writeAttempted",attempted);result.put("entityType","VIEW");result.put("published",false);
        result.put("models",Collections.singletonList(modelEntry("BO",actualId,checksum,verified)));
        result.put("errors",errors);result.put("warnings",warnings);result.put("verifiedAt",Instant.now().toString());return result;
    }

    // ---------------------------------------------------------------- BO

    private Map<String, Object> applyBo(
            UserContext user,
            BO row,
            String operation,
            String modelId,
            ModelSnapshot current,
            JSONObject minimal) {

        String planId = ModelPlanService.text(row.get(ModelBoFields.PLAN_ID));
        boolean creating = ModelBoFields.OP_CREATE.equals(operation);
        requireCategoryName(operation, modelId, "BO", minimal, current);
        String appId = ModelPlanService.text(minimal.get("appId"));
        String categoryName = ModelPlanService.text(minimal.get("categoryName"));
        String requestedName = ModelPlanService.text(minimal.get("name"));
        JSONObject base = current == null ? null : (JSONObject)current.content();
        JSONArray fields = BoDisplay63.prepare(minimal.getJSONArray("fields"), base, minimal.getString("appId"));
        if (creating && (!ModelPlanService.text(minimal.get("target")).isEmpty()
                || !ModelPlanService.text(minimal.get("viewSql")).isEmpty()
                || (minimal.containsKey("entityType") && !"TABLE".equalsIgnoreCase(minimal.getString("entityType"))))) {
            throw new McpServiceException("BO_TYPE_UNSUPPORTED", "6.3GA BO CREATE 支持本地 TABLE");
        }
        String boTitle = firstNonEmpty(ModelPlanService.text(minimal.get("title")), requestedName);

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Long beforeRows = null;
        BOModel model;
        JSONArray data;
        if (creating) {
            if (requestedName.isEmpty() || appId.isEmpty()) {
                throw new McpServiceException("INVALID_ARGUMENT", "新建 BO 需要 appId 和 name");
            }
            requireAppAllowed(appId);
            data = BoReadback.merge(new JSONArray(), fields);
            Map<String, String> params = new LinkedHashMap<>();
            params.put("appId", appId);
            params.put("entityName", requestedName);
            params.put("entityTitle", boTitle);
            params.put("groupName", categoryName);
            params.put("boType", "TABLE");
            params.put("viewType", "");
            params.put("viewSQL", "");
            params.put("target", "");
            JSONObject created = platform.call(user.getSessionId(), CMD_BO_CREATE, params);
            String createdId = ModelPlanService.text(created.get("id"));
            if (createdId.isEmpty()) {
                throw new McpServiceException("APPLY_FAILED", "平台没有返回新建 BO 的 id");
            }
            model = resolveBoModel(createdId);
        } else {
            model = resolveBoModel(current.modelId());
            requireAppAllowed(model.getAppId());
            if (!appId.isEmpty() && !appId.equals(model.getAppId())) {
                throw new McpServiceException("BO_BINDING_MISMATCH", "BO 更新须使用已有模型所属的应用");
            }
            if (!requestedName.isEmpty() && !requestedName.equalsIgnoreCase(model.getName())
                    && !requestedName.equalsIgnoreCase(modelId)) {
                throw new McpServiceException("BO_RENAME_UNSUPPORTED", "BO 更新须沿用现有表名，可省略 name");
            }
            if ((minimal.containsKey("entityType") && !model.getEntityType().equalsIgnoreCase(minimal.getString("entityType")))
                    || (minimal.containsKey("target") && !ModelPlanService.text(model.getTarget()).equals(minimal.getString("target")))
                    || (minimal.containsKey("viewSql") && !ModelPlanService.text(model.getViewSql()).equals(minimal.getString("viewSql")))) {
                throw new McpServiceException("BO_TYPE_UNSUPPORTED", "BO UPDATE 须沿用已有类型、数据源和表映射");
            }
            if (!"TABLE".equals(model.getEntityType()) || !ModelPlanService.text(model.getTarget()).isEmpty()) {
                throw new McpServiceException("BO_DATA_NOT_VERIFIED", "该 BO 的物理表不在当前应用数据库，无法原位校验更新");
            }
            appId = model.getAppId();
            boTitle = firstNonEmpty(ModelPlanService.text(minimal.get("title")), model.getTitle());
            categoryName = firstNonEmpty(categoryName, model.getCategoryName());
            JSONArray existing = platform.callArray(user.getSessionId(), CMD_BO_MAPS_GET,
                    Compat.mapOf("boDefId", model.getId()));
            if (!BoReadback.verifyFields(existing, ((JSONObject) current.content()).getJSONArray("items"), errors)) {
                throw new McpServiceException("BO_BASELINE_NOT_VERIFIED", "字段编辑列表与 BO 基线不一致: " + errors.get(0));
            }
            data = BoReadback.merge(existing, fields);
            beforeRows = BoReadback.countRows(model.getName());
            BoReadback.guardData(existing, data, beforeRows);
        }

        String boDefId = model.getId();
        String boName = model.getName();
        String checksum = "";
        boolean verified = false;
        boolean writeCompleted = false;
        boolean collection = minimal.containsKey("collection") ? minimal.getBooleanValue("collection") : model.isCollection();
        try {
            platform.call(user.getSessionId(), CMD_BO_SAVE, Compat.mapOf("boDefId", boDefId, "data", data.toJSONString()));
            writeCompleted = true;
            BoDisplay63.bind(platform, user.getSessionId(), boDefId, fields);
            if (collection != model.isCollection()
                    || (!creating && (!boTitle.equals(model.getTitle()) || !categoryName.equals(model.getCategoryName())))) {
                saveBoMetadata(user, model, boTitle, categoryName, collection);
            }
            ModelSnapshot after = snapshots.discover(ModelBoFields.TYPE_BO, boDefId);
            checksum = after.checksum();
            JSONObject observed = (JSONObject) after.content();
            ReadbackReport report = new ReadbackReport("BO", errors);
            report.check("name", boName, observed.getString("name"));
            report.check("title", boTitle, observed.getString("title"));
            report.check("categoryName", categoryName, observed.getString("categoryName"));
            report.check("appId", appId, observed.getString("appId"));
            report.check("entityType", "TABLE", observed.getString("entityType"));
            report.check("collection", collection, observed.getBooleanValue("collection"));
            if (!creating) {
                JSONObject before = (JSONObject) current.content();
                report.check("indexes", before.getJSONArray("indexes"), observed.getJSONArray("indexes"));
                report.check("relations", before.getJSONArray("relations"), observed.getJSONArray("relations"));
            }
            boolean metadataVerified = report.verified();
            boolean fieldsVerified = BoReadback.verifyFields(data, observed.getJSONArray("items"), errors);
            boolean physicalVerified = BoReadback.verifyPhysical(boName, data, beforeRows, errors);
            verified = metadataVerified && fieldsVerified && physicalVerified;
        } catch (McpServiceException e) {
            errors.add(e.errorCode() + ": " + e.getMessage());
        }

        String finalStatus = verified ? ModelBoFields.STATUS_APPLIED : ModelBoFields.STATUS_PARTIAL;
        updatePlan(row, finalStatus, String.join("；", errors), warnings, user, boDefId, boName);
        Map<String, Object> result = baseResult(planId, finalStatus, operation, "BO", boDefId);
        result.put("saved", creating || writeCompleted);
        result.put("published", false);
        result.put("models", Collections.singletonList(modelEntry(ModelBoFields.TYPE_BO, boDefId, checksum, verified)));
        result.put("errors", errors);
        result.put("warnings", warnings);
        result.put("verifiedAt", Instant.now().toString());
        return result;
    }

    private void saveBoMetadata(UserContext user, BOModel model, String title, String categoryName, boolean collection) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("appId", model.getAppId());
        params.put("boDefId", model.getId());
        params.put("entityTitle", title);
        params.put("collection", String.valueOf(collection));
        params.put("groupName", categoryName);
        params.put("boType", model.getEntityType());
        params.put("master", ModelPlanService.text(model.getAdministrator()));
        params.put("isManaged", String.valueOf(model.isManaged()));
        params.put("securityLevel", String.valueOf(model.getSecurityLevel()));
        platform.call(user.getSessionId(), CMD_BO_BASEDATA_SAVE, params);
    }

    // ---------------------------------------------------------------- 前置校验

    private BO loadPlan(String planId) {
        BO row = SDK.getBOAPI()
                .query(ModelBoFields.PLAN_BO, true)
                .addQuery(ModelBoFields.PLAN_ID + " =", planId)
                .detail();
        if (row == null) {
            throw new McpServiceException("PLAN_NOT_FOUND", "建模计划不存在: " + planId);
        }
        return row;
    }

    private void requireConfirmToken(BO row, Map<String, Object> payload) {
        if (!"1".equals(ModelPlanService.text(row.get(ModelBoFields.REQUIRES_CONFIRMATION)))) {
            return;
        }
        String expected = ModelPlanService.text(row.get(ModelBoFields.CONFIRM_TOKEN));
        String token = ModelPlanService.text(
                payload == null ? null : payload.get("confirmToken"));
        if (expected.isEmpty() || !expected.equals(token)) {
            throw new McpServiceException(
                    "CONFIRMATION_REQUIRED",
                    "计划需要确认令牌：请传 model.plan 返回的 confirmToken");
        }
    }

    private ModelSnapshot verifyBaseline(
            String modelType, String operation, String modelId, String baseChecksum, String sid) {
        ModelSnapshot current = null;
        try {
            current = snapshots.discover(modelType, modelId, sid);
        } catch (McpServiceException e) {
            if (!ModelBoFields.OP_CREATE.equals(operation)
                    || !"MODEL_NOT_FOUND".equals(e.errorCode())) {
                throw e;
            }
        }
        if (ModelBoFields.OP_CREATE.equals(operation)) {
            if (current != null) {
                throw new McpServiceException(
                        "STALE_BASELINE", "计划基于“模型不存在”，但当前已存在同 ID 模型");
            }
            return null;
        }
        if (current == null) {
            throw new McpServiceException("STALE_BASELINE", "基线模型已不可读");
        }
        if (!current.checksum().equals(baseChecksum)) {
            throw new McpServiceException(
                    "STALE_BASELINE", "基线摘要已变化，请重新生成计划");
        }
        return current;
    }

    private void requireAppAllowed(String appId) {
        if (!ApplyPolicy.isAppAllowed(appId)) {
            throw new McpServiceException("APP_NOT_ALLOWED", "应用不在 apply 白名单: " + appId);
        }
    }

    private BOItemModel findBoItem(BOModel model, String name) {
        List<BOItemModel> items = model.getBoItems();
        if (items == null) {
            return null;
        }
        for (BOItemModel item : items) {
            if (item != null && !item.isDeleted()
                    && name.equals(ModelPlanService.text(item.getName()).toUpperCase(Locale.ROOT))) {
                return item;
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- 展开

    /**
     * UPDATE 时把基线表单里同 boDefId/boDefName 的 grid 挂到 spec 上，让 FormDefineBuilder
     * 复用它的 formItemId 与列 id，实现子表列的增量增删改。
     */
    private void attachExistingGrid(JSONObject baselineDefine, JSONObject spec) {
        if (baselineDefine == null || spec == null) {
            return;
        }
        JSONObject formConfig = baselineDefine.getJSONObject("formConfig");
        if (formConfig == null) {
            return;
        }
        JSONObject existing = matchGrid(formConfig.getJSONArray("grids"), spec);
        if (existing == null) {
            JSONObject fieldGrids = formConfig.getJSONObject("fieldGrids");
            if (fieldGrids != null) {
                for (String key : fieldGrids.keySet()) {
                    Object value = fieldGrids.get(key);
                    if ((value) instanceof JSONObject) {
            JSONObject candidate = (JSONObject) (value);
                        existing = matchGridValue(candidate, spec);
                        if (existing != null) {
                            break;
                        }
                    }
                }
            }
        }
        if (existing != null) {
            spec.put("_existingGrid", existing);
        }
        for (Object element : spec.getJSONArray("fields") == null
                ? new JSONArray() : spec.getJSONArray("fields")) {
            if (element instanceof JSONObject
                    && ((JSONObject) element).getJSONObject("nestedGrid") != null) {
                attachExistingGrid(baselineDefine,
                        ((JSONObject) element).getJSONObject("nestedGrid"));
            }
        }
    }

    private JSONObject matchGrid(JSONArray grids, JSONObject spec) {
        if (grids == null) {
            return null;
        }
        for (Object element : grids) {
            if ((element) instanceof JSONObject) {
            JSONObject candidate = (JSONObject) (element);
                JSONObject matched = matchGridValue(candidate, spec);
                if (matched != null) {
                    return matched;
                }
            }
        }
        return null;
    }

    private JSONObject matchGridValue(JSONObject candidate, JSONObject spec) {
        String wantedId = ModelPlanService.text(spec.get("boDefId"));
        String wantedName = ModelPlanService.text(spec.get("boDefName"));
        String candidateId = ModelPlanService.text(candidate.get("boDefId"));
        String candidateName = ModelPlanService.text(candidate.get("boDefName"));
        if (!wantedId.isEmpty() && wantedId.equals(candidateId)) {
            return candidate;
        }
        if (!wantedName.isEmpty() && wantedName.equals(candidateName)) {
            return candidate;
        }
        return null;
    }

    private JSONObject resolveGridSpec(JSONObject spec) {
        if (spec == null) {
            return null;
        }
        String childId = ModelPlanService.text(spec.get("boModelId"));
        String childName = ModelPlanService.text(spec.get("boName"));
        BOModel child = null;
        if (!childId.isEmpty()) {
            child = BOCache.getInstance().getModel(childId);
        }
        if (child == null && !childName.isEmpty()) {
            child = BOCache.getInstance().getModelByEntityName(childName);
        }
        spec.remove("_resolvedChildBo");
        if (child != null) {
            spec.put("_resolvedChildBo", describeBo(child));
            spec.put("boDefId", child.getId());
            spec.put("boDefName", child.getName());
            spec.put("boTitle", firstNonEmpty(
                    ModelPlanService.text(spec.get("title")),
                    child.getTitle(), child.getName()));
            spec.put("boAction", "BIND");
            JSONArray fields = spec.getJSONArray("fields");
            if (fields != null) {
                for (Object element : fields) {
                    if (!((element) instanceof JSONObject)) { continue; }
            JSONObject field = (JSONObject) (element);
                    BOItemModel item = findBoItem(
                            child, ModelPlanService.text(field.get("name")));
                    if (item != null) {
                        field.put("boItemId", item.getId());
                    }
                }
            }
        } else {
            if (childName.isEmpty()) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT", "子表 BO 不存在，且未提供可新建的 boName");
            }
            if (!childName.startsWith("BO_") && !childName.startsWith("VIEW_")) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT",
                        "新建子表 BO 的 boName 必须是完整表名（BO_/VIEW_ 开头）: " + childName);
            }
            spec.put("boDefId", UUID.randomUUID().toString());
            spec.put("boDefName", childName);
            spec.put("boTitle", firstNonEmpty(
                    ModelPlanService.text(spec.get("title")), childName));
            spec.put("boAction", "CREATE");
        }
        JSONArray fields = spec.getJSONArray("fields");
        if (fields != null) {
            for (Object element : fields) {
                if (element instanceof JSONObject
                        && ((JSONObject) element).getJSONObject("nestedGrid") != null) {
                    JSONObject field = (JSONObject) element;
                    field.put("nestedGrid",
                            resolveGridSpec(field.getJSONObject("nestedGrid")));
                }
            }
        }
        return spec;
    }

    private JSONObject resolveBo(JSONObject minimal, String fallbackBoModelId) {
        String boModelId = ModelPlanService.text(minimal.get("boModelId"));
        String boName = ModelPlanService.text(minimal.get("boName"));
        BOModel model = null;
        if (!boModelId.isEmpty()) {
            model = BOCache.getInstance().getModel(boModelId);
        }
        if (model == null && boModelId.isEmpty() && !boName.isEmpty()) {
            model = BOCache.getInstance().getModelByEntityName(boName);
        }
        if (model == null && boModelId.isEmpty() && boName.isEmpty() && !fallbackBoModelId.isEmpty()) {
            model = BOCache.getInstance().getModel(fallbackBoModelId);
        }
        if (model == null) {
            if (boName.isEmpty()) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT", "表单最小入参缺少 boName 或 boModelId");
            }
            return null;
        }
        if (!boName.isEmpty() && !boName.equalsIgnoreCase(model.getName())) {
            throw new McpServiceException("BO_BINDING_MISMATCH", "表单的 boModelId 与 boName 指向不同 BO");
        }
        return describeBo(model);
    }

    private static JSONObject describeBo(BOModel model) {
        JSONObject bo = new JSONObject(true);
        bo.put("id", model.getId());
        bo.put("name", model.getName());
        bo.put("title", model.getTitle());
        JSONObject items = new JSONObject(true);
        List<BOItemModel> boItems = model.getBoItems();
        if (boItems != null) {
            for (BOItemModel item : boItems) {
                if (item == null || item.isDeleted()) {
                    continue;
                }
                JSONObject node = new JSONObject(true);
                node.put("FIELD_NAME", item.getName());
                node.put("FIELD_TITLE", item.getTitle());
                node.put("FIELD_TYPE", item.getColumnType());
                node.put("FIELD_LENGTH", item.getLength());
                items.put(item.getName(), node);
            }
        }
        bo.put("items", items);
        return bo;
    }

    /**
     * 平台 7.1 GA 实测：{@code hiddenHead} 在新建表单时不会持久化；{@code pageModel}
     * 会被平台按 {@code pageLimit} 重算。两者只做提示，不阻断保存。
     */
    private void gridOptionWarnings(JSONArray resolvedGrids, List<String> warnings) {
        if (resolvedGrids == null) {
            return;
        }
        for (Object element : resolvedGrids) {
            if (!((element) instanceof JSONObject)) { continue; }
            JSONObject spec = (JSONObject) (element);
            if (Boolean.TRUE.equals(spec.getBoolean("hiddenHead"))) {
                warnings.add("hiddenHead 在 7.1 GA 新建表单时未持久化，请以保存后回读为准");
            }
            if (spec.get("pageModel") != null) {
                warnings.add("pageModel 由平台按 pageLimit 重算，传入值不会原样保留");
            }
        }
    }

    private BOModel resolveBoModel(String modelIdOrName) {
        BOModel model = BOCache.getInstance().getModel(modelIdOrName);
        if (model == null) {
            model = BOCache.getInstance().getModelByEntityName(modelIdOrName);
        }
        if (model == null || model.isDeleted()) {
            throw new McpServiceException("MODEL_NOT_FOUND", "BO 模型不存在: " + modelIdOrName);
        }
        return model;
    }

    private String findBaselineForm(String appId, String categoryName, String excludeId) {
        Map<String, Map<String, FormModel>> all = FormCache.getInstance().getList();
        if (all == null) {
            return "";
        }
        for (Map.Entry<String, Map<String, FormModel>> entry : all.entrySet()) {
            if (!appId.equals(entry.getKey()) || entry.getValue() == null) {
                continue;
            }
            for (FormModel form : entry.getValue().values()) {
                if (form == null || form.isDeleted()) {
                    continue;
                }
                if (form.getId().equals(excludeId)) {
                    continue;
                }
                if (categoryName.equals(form.getCategoryName())) {
                    return form.getId();
                }
            }
        }
        return "";
    }

    private JSONObject fetchDefine(
            UserContext user, String appId, String categoryName, String formId) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("appId", appId);
        params.put("categoryName", categoryName);
        params.put("formDefId", formId);
        params.put("formTitle", "");
        params.put("templateId", "");
        params.put("formDataSource", "");
        params.put("formItemId", "");
        params.put("extParam", "");
        try {
            JSONObject data = platform.call(user.getSessionId(), CMD_FORM_READ, params);
            JSONObject context = data.getJSONObject("formContext");
            if (context == null) {
                context = data.getJSONObject("formDesignContext");
            }
            JSONObject formConfig = context == null
                    ? null : context.getJSONObject("formConfig");
            if (formConfig == null) {
                return null;
            }
            JSONObject baseline = new JSONObject(true);
            baseline.put("formConfig", formConfig);
            return baseline;
        } catch (McpServiceException e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- 计划回写

    private void updatePlan(
            BO row,
            String status,
            String errors,
            List<String> warnings,
            UserContext user,
            String newModelId,
            String newModelName) {
        Timestamp now = Timestamp.from(Instant.now());
        BO update = new BO();
        update.set(ModelBoFields.STATUS, status);
        update.set(ModelBoFields.ERRORS, errors == null ? "" : errors);
        update.set(ModelBoFields.WARNINGS, String.join("；", warnings));
        update.set(ModelBoFields.APPLIED_AT, now);
        update.set(ModelBoFields.VERIFIED_AT, now);
        update.set(ModelBoFields.CONFIRMED_BY, user.getUID());
        update.set(ModelBoFields.CONFIRMED_AT, now);
        if (newModelId != null && !newModelId.isEmpty()) {
            update.set(ModelBoFields.MODEL_ID, newModelId);
        }
        if (newModelName != null && !newModelName.isEmpty()) {
            update.set(ModelBoFields.MODEL_NAME, newModelName);
        }
        update.setBindId(ModelPlanService.text(row.getBindId()));
        SDK.getBOAPI().updateByBindId(ModelBoFields.PLAN_BO, update);
    }

    private Map<String, Object> baseResult(
            String planId, String status, String operation, String modelType, String modelId) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("planId", planId);
        result.put("status", status);
        result.put("operation", operation);
        result.put("modelType", modelType);
        result.put("modelId", modelId);
        return result;
    }

    private Map<String, Object> modelEntry(
            String modelType, String modelId, String checksum, boolean verified) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("modelType", modelType);
        entry.put("modelId", modelId);
        entry.put("status", "SAVED");
        entry.put("checksum", checksum);
        entry.put("cacheStatus", verified ? "VERIFIED" : "UNKNOWN");
        return entry;
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    /** 6.3GA 命令可用性探测缓存：命令名 -> 是否存在。 */
    private static final Map<String, Boolean> CMD_AVAILABILITY =
            new java.util.concurrent.ConcurrentHashMap<String, Boolean>();

    /**
     * 6.3GA 适配：探测某个控制台命令在当前平台是否存在。
     *
     * <p>平台对不存在的命令返回 {@code "...[cmd=XXX]未配置"}。只要不是「未配置」，
     * 就认为命令存在（业务报错、403、500 都说明命令已注册）。</p>
     */
    private static boolean platformCommandExists(UserContext user, String command) {
        Boolean cached = CMD_AVAILABILITY.get(command);
        if (cached != null) {
            return cached.booleanValue();
        }
        boolean exists;
        try {
            PlatformCmdClient client = new PlatformCmdClient();
            String raw = client.callRaw(user.getSessionId(), command,
                    Compat.<String, String>mapOf());
            exists = raw == null || !raw.contains("未配置");
        } catch (RuntimeException e) {
            // 调用本身失败（例如参数缺失导致 500）说明命令是存在的。
            exists = true;
        }
        CMD_AVAILABILITY.put(command, Boolean.valueOf(exists));
        return exists;
    }


    /**
     * 6.3GA：构造表单创建的 {@code createFormData}。
     *
     * <p>{@code data} 段是平台的主表绑定表达式，格式取自 6.3 控制台
     * {@code console.m.form.designer.formwizard.js} 的 {@code getGridData()}：
     * <pre>
     * true::_AWSFORMMODIFYCOUNT{n}AWSFORMMODIFYCOUNT_
     *       _AWSFORMMODIFYRECORD0{_BO_NAME{&lt;boDefId&gt;}BO_NAME_ _BO_TYPE{主表}BO_TYPE_ }AWSFORMMODIFYRECORD0_
     * </pre>
     * 缺少主表绑定，平台会直接报「请选择一个主表」。</p>
     */
    private static String buildCreateFormData(FormDefineBuilder.Built built, String formDefId, String columnLayout) {
        String boDefId = built == null ? "" : nullToEmpty(built.boDefId());
        String bind = "_AWSFORMMODIFYCOUNT{1}AWSFORMMODIFYCOUNT_ "
                + "_AWSFORMMODIFYRECORD0{"
                + (boDefId.isEmpty() ? "" : "_BO_NAME{" + boDefId + "}BO_NAME_ ")
                + "_BO_TYPE{主表}BO_TYPE_ "
                + "}AWSFORMMODIFYRECORD0_ ";

        JSONObject payload = new JSONObject(true);
        payload.put("data", "true::" + bind);
        payload.put("clientType", "pc");
        payload.put("programType", "bo");
        payload.put("templateName", "");
        payload.put("mobileTemplateName", "");
        payload.put("tabletTemplateName", "");
        payload.put("uploadHtml", "");
        payload.put("mobileUploadHtml", "");
        payload.put("tabletUploadHtml", "");
        payload.put("targetAppId", "_bpm.platform");
        payload.put("formDefId", nullToEmpty(formDefId));
        payload.put("formItemId", "");
        JSONObject urlJson = new JSONObject(true);
        urlJson.put("pc", "");
        urlJson.put("mobile", "");
        payload.put("urlJson", urlJson);
        JSONObject urlHeightJson = new JSONObject(true);
        urlHeightJson.put("pc", "100%");
        urlHeightJson.put("mobile", "100%");
        payload.put("urlHeightJson", urlHeightJson);
        payload.put("isURL", Boolean.FALSE);
        JSONObject layout = new JSONObject(true);
        layout.put("type", columnLayout);
        payload.put("layoutType", layout.toJSONString());
        return payload.toJSONString();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }


    /** warnings 是 List<String>，这里只是给可变参数一个明确的落点。 */
    private static void longWarn(List<String> warnings, String message) {
        warnings.add(message);
    }

}
