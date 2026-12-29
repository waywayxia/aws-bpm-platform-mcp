package com.awspaas.user.apps.tools.mcpserver.service;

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
 * <p>支持 FORM/BO 的 CREATE、UPDATE、DELETE。FORM 保存可同时新建 BO；
 * 表单与 BO 都没有发布状态，因此没有 PUBLISH。
 */
public final class ModelApplyService {

    private static final String CMD_FORM_SAVE = "CONSOLE_M_FORM_DESIGNER_SAVE";
    private static final String CMD_FORM_READ = "CONSOLE_M_FORM_DESIGNER_PLUS_GETJSON";
    private static final String CMD_BO_CREATE = "CONSOLE_M_BO_DESIGN_CREATE";
    private static final String CMD_BO_BASEDATA = "CONSOLE_M_BO_DESIGN_BASEDATA_OPEN_JSON";
    private static final String CMD_BO_MAPS_GET = "CONSOLE_M_BO_DESIGN_MAP_GET_MAP_LIST_JSON";
    private static final String CMD_BO_SAVE = "CONSOLE_M_BO_DESIGN_MAPS_SAVE";
    private static final String CMD_FORM_REMOVE = "CONSOLE_M_FORM_DESIGN_REMOVE";
    private static final String CMD_BO_REMOVE = "CONSOLE_M_BO_DESIGN_REMOVE";

    // ---- 流程：设计器命令 ----
    /** 生成平台标准骨架 define（含开始/结束/用户任务/连线，坐标由平台计算）。 */
    private static final String CMD_PROCESS_SKELETON = "CONSOLE_M_PROCESS_GET_DEFAULT_PROCESS_NODE";
    /** 保存 define。{@code op=new} 或 {@code edit|versionId}；{@code uuid} 必须等于 {@code processDefId}。 */
    private static final String CMD_PROCESS_SAVE = "CONSOLE_M_PROCESS_DESIGNER_SAVE";
    /** 保存前校验。 */
    private static final String CMD_PROCESS_VALIDATE = "CONSOLE_M_PROCESS_DESIGNER_VALIDATE";
    /** 自动排版。只吃 define、不落库；仅用于新建时一次。 */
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
        String type = ModelPlanService.text(row.get(ModelBoFields.MODEL_TYPE)).toUpperCase(Locale.ROOT);
        if (ModelBoFields.TYPE_FORM.equals(type) || ModelBoFields.TYPE_PROCESS.equals(type)) {
            String key = type + ":" + ModelPlanService.text(row.get(ModelBoFields.MODEL_ID));
            java.util.concurrent.Semaphore lock = ApplyLocks.acquire(key);
            try { return applyChecked(user, payload, planId, row); }
            finally { ApplyLocks.release(key, lock); }
        }
        return applyChecked(user, payload, planId, row);
    }

    private Map<String, Object> applyChecked(
            UserContext user, Map<String, Object> payload, String planId, BO row) {
        String status = ModelPlanService.text(row.get(ModelBoFields.STATUS));
        String operation = ModelPlanService.text(row.get(ModelBoFields.OPERATION))
                .toUpperCase(Locale.ROOT);
        String modelType = ModelPlanService.text(row.get(ModelBoFields.MODEL_TYPE))
                .toUpperCase(Locale.ROOT);
        String modelId = ModelPlanService.text(row.get(ModelBoFields.MODEL_ID));

        if(ModelBoFields.TYPE_DW.equals(modelType))Dw7DesignService.requireAdmin(user);
        if (ModelBoFields.STATUS_APPLIED.equals(status)) {
            Map<String, Object> result = baseResult(planId, status, operation, modelType, modelId);
            result.put("saved", true);
            result.put("published", false);
            result.put("note", "计划已应用过，本次未重复写入");
            if(ModelBoFields.TYPE_DW.equals(modelType))result.put("preview",((JSONObject)DwModelService.discover(modelId).content()).get("preview"));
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
                    "apply 只支持 FORM/BO/PROCESS，收到 " + modelType);
        }
        requireConfirmToken(row, payload);
        String baseChecksum = ModelPlanService.text(row.get(ModelBoFields.BASE_CHECKSUM));
        ModelSnapshot current = verifyBaseline(
                modelType, operation, modelId, baseChecksum, user.getSessionId());
        if (ModelBoFields.OP_DELETE.equals(operation)) {
            return applyDelete(user, row, modelType, modelId);
        }

        JSONObject stored = ModelPlanService.storedPlan(row);
        if (stored == null) {
            throw new McpServiceException("INVALID_PLAN_CONTENT", "计划内容为空: " + planId);
        }
        Object requested = stored.get("requested");
        if (!(requested instanceof JSONObject minimal)) {
            throw new McpServiceException(
                    "INVALID_PLAN_CONTENT",
                    "计划没有保存原始最小入参，请用当前版本重新生成 model.plan");
        }
        if (ModelBoFields.TYPE_BO.equals(modelType) && minimal.containsKey("indexes")) {
            if (!ModelBoFields.STATUS_VALIDATED.equals(status)) throw new McpServiceException("PLAN_NOT_VALIDATED","索引必须先校验");
            JSONObject target=BoIndexes7.target(minimal,current==null?null:(JSONObject)current.content());
            BoIndexes7.authorize(user,target);
            if (!ModelSnapshotService.checksum(target).equals(ModelPlanService.text(row.get(ModelBoFields.DESIRED_CHECKSUM))))
                throw new McpServiceException("DESIRED_CHECKSUM_MISMATCH","索引计划已变化");
            if (current!=null) return applyIndexes(user,row,operation,current.modelId(),current.modelName(),minimal,new ArrayList<>());
        }
        if (ModelBoFields.TYPE_PROCESS.equals(modelType) && (minimal.containsKey("insertApproval") || minimal.containsKey(TierUpdate7.KEY))) {
            ApprovalInsertion7.requireMode(modelType,operation,ModelPlanService.text(row.get(ModelBoFields.MODE)));
            if (!ModelBoFields.STATUS_VALIDATED.equals(status)) throw new McpServiceException("PLAN_NOT_VALIDATED","审批变更须先执行 model.validate");
            JSONObject target=stored.getJSONObject("desired");
            if (target==null || !modelId.equals(target.getString("uuid")) || !ModelSnapshotService.checksum(target)
                    .equals(ModelPlanService.text(row.get(ModelBoFields.DESIRED_CHECKSUM))))
                throw new McpServiceException("DESIRED_CHECKSUM_MISMATCH","审批计划目标已变化");
            if (minimal.containsKey(TierUpdate7.KEY)) TierUpdate7.checkTarget(user,modelId,target);
            else {
                ApprovalInsertion7.requireDraft(user,modelId,minimal);
                AmountTiers7.verifySource(minimal,target);
            }
            return applyProcess(user,row,operation,modelId,current,new JSONObject(Map.of("define",target)),true);
        }
        return switch (modelType) {
            case ModelBoFields.TYPE_DW -> applyDw(user,row,operation,modelId,stored);
            case ModelBoFields.TYPE_BO -> BoViewService.isView(minimal, current)
                    ? applyBoView(user, row, operation, modelId, current, stored)
                    : applyBo(user, row, operation, modelId, current, minimal);
            case ModelBoFields.TYPE_PROCESS ->
                    applyProcess(user, row, operation, modelId, current, minimal,false);
            default -> applyForm(user, row, operation, modelId, current, minimal);
        };
    }

    private Map<String,Object> applyDw(UserContext user,BO row,String operation,String modelId,JSONObject stored) {
        if(ModelBoFields.OP_DELETE.equals(operation))throw new McpServiceException("APPLY_UNSUPPORTED_OPERATION","DW删除使用原生控制台");
        String checksum=ModelPlanService.text(row.get(ModelBoFields.DESIRED_CHECKSUM));
        boolean create=ModelBoFields.OP_CREATE.equals(operation);
        JSONObject resolved=create?DwModelService.checked(stored,checksum):Dw7DesignService.updatePlan(modelId,stored.get("requested"));
        if(!ModelSnapshotService.checksum(resolved).equals(checksum))throw new McpServiceException("STALE_BASELINE","数据视图计划已过期");
        Dw7DesignService.Write write=new Dw7DesignService.Write();
        try {
            ModelSnapshot snapshot=new Dw7DesignService().apply(user,resolved,create,write);
            updatePlan(row,ModelBoFields.STATUS_APPLIED,"",List.of(),user,write.viewId,snapshot.modelName());
            Map<String,Object> result=baseResult(ModelPlanService.text(row.get(ModelBoFields.PLAN_ID)),ModelBoFields.STATUS_APPLIED,operation,"DW",write.viewId);
            result.put("saved",true);result.put("published",false);if(!write.entityModelId.isEmpty())result.put("entityModelId",write.entityModelId);result.put("preview",((JSONObject)snapshot.content()).get("preview"));result.put("errors",List.of());result.put("warnings",List.of("请核对实际按钮和表单权限；菜单与访问授权仍由原生控制台配置"));return result;
        } catch(RuntimeException e) {
            LOGGER.log(Level.WARNING,"MCP DW apply planId="+ModelPlanService.text(row.get(ModelBoFields.PLAN_ID)),e);
            String status=write.started?ModelBoFields.STATUS_PARTIAL:ModelBoFields.STATUS_FAILED;
            updatePlan(row,status,e.getMessage(),List.of(),user,write.viewId,"");
            if(!write.started)throw e;
            Map<String,Object> result=baseResult(ModelPlanService.text(row.get(ModelBoFields.PLAN_ID)),status,operation,"DW",write.viewId);
            result.put("processGroupId",write.groupId);result.put("entityModelId",write.entityModelId);result.put("saved",false);result.put("published",false);result.put("errors",List.of(e.getMessage()==null?e.getClass().getSimpleName():e.getMessage()));return result;
        }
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
        if (!members.contains(modelId)) {
            throw new McpServiceException("GROUP_MEMBERSHIP_UNKNOWN",
                    "无法确认目标流程属于待删除分组，已拒绝删除: " + modelId);
        }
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

    /** Read group membership from cached metadata, without parsing every platform BPMN. */
    private List<String> processGroupMembers(String groupId) {
        try {
            return processGroupMembers(groupId, ProcessDefCache.getInstance().getList());
        } catch (McpServiceException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new McpServiceException("GROUP_MEMBERSHIP_UNKNOWN",
                    "读取流程分组成员失败，已拒绝删除: " + groupId, e);
        }
    }

    static List<String> processGroupMembers(
            String groupId, Map<String, Map<String, ProcessDefinition>> all) {
        if (ModelPlanService.text(groupId).isEmpty() || all == null) {
            throw new McpServiceException("GROUP_MEMBERSHIP_UNKNOWN",
                    "流程分组或缓存不可用，已拒绝删除");
        }
        List<String> members = new ArrayList<>();
        for (Map<String, ProcessDefinition> group : all.values()) {
            if (Thread.currentThread().isInterrupted()) {
                throw new McpServiceException("APPLY_INTERRUPTED", "流程删除已中断");
            }
            if (group == null) {
                throw new McpServiceException("GROUP_MEMBERSHIP_UNKNOWN",
                        "流程缓存不完整，已拒绝删除");
            }
            for (ProcessDefinition def : group.values()) {
                if (Thread.currentThread().isInterrupted()) {
                    throw new McpServiceException("APPLY_INTERRUPTED", "流程删除已中断");
                }
                if (def == null) {
                    throw new McpServiceException("GROUP_MEMBERSHIP_UNKNOWN",
                            "流程缓存不完整，已拒绝删除");
                }
                if (groupId.equals(def.getProcessGroupId())) {
                    members.add(def.getId());
                }
            }
        }
        return members;
    }

    // ---------------------------------------------------------------- FORM

    private Map<String, Object> applyForm(
            UserContext user,
            BO row,
            String operation,
            String modelId,
            ModelSnapshot current,
            JSONObject minimal) {

        String planId = ModelPlanService.text(row.get(ModelBoFields.PLAN_ID));
        if(ModelPlanService.text(minimal.get("title")).isEmpty() && current!=null) {
            FormModel existing=FormCache.getInstance().getModel(modelId);
            if(existing!=null)minimal.put("title",existing.getTitle());
        }
        if (ModelPlanService.text(minimal.get("title")).isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "表单最小入参缺少 title");
        }
        String appId = ModelPlanService.text(minimal.get("appId"));
        String categoryName = ModelPlanService.text(minimal.get("categoryName"));
        if (current != null) {
            FormModel form = FormCache.getInstance().getModel(modelId);
            if (form != null) {
                if (appId.isEmpty()) {
                    appId = ModelPlanService.text(form.getAppId());
                }
                if (categoryName.isEmpty()) {
                    categoryName = ModelPlanService.text(form.getCategoryName());
                }
            }
        }
        if (appId.isEmpty() || categoryName.isEmpty()) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "最小入参缺少 appId/categoryName，且无法从现有表单推断");
        }
        requireAppAllowed(appId);

        String baselineFormId = ModelPlanService.text(minimal.get("baselineFormId"));
        if (current != null && !baselineFormId.isEmpty() && !baselineFormId.equals(modelId))
            throw new McpServiceException("FORM_BASELINE_REQUIRED","增量更新只能使用目标表单自身的基线");
        if (current != null && !appId.equals(((JSONObject) current.content()).getString("appId")))
            throw new McpServiceException("UNSUPPORTED_FORM_CHANGE","不可跨应用更新表单");
        if (baselineFormId.isEmpty() && !ModelBoFields.OP_CREATE.equals(operation)) {
            baselineFormId = modelId;
        }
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
        String baselineBoId=fallbackBoId;
        fallbackBoId=formBoFallback(operation,minimal,fallbackBoId);
        JSONObject bo = resolveBo(minimal, fallbackBoId);
        if(!ModelBoFields.OP_CREATE.equals(operation) && bo!=null
                && !baselineBoId.equals(bo.getString("id")))
            throw new McpServiceException("UNSUPPORTED_FORM_CHANGE","已有表单不能通过最小更新切换主BO");
        if(!ModelBoFields.OP_CREATE.equals(operation)) {
            if(baselineDefine==null)throw new McpServiceException("FORM_BASELINE_REQUIRED","更新表单必须读取设计器基线");
            minimal=FormUpdateSupport.prepare(minimal,baselineDefine);
        }

        JSONArray gridSpecs = minimal.getJSONArray("grids");
        JSONArray resolvedGrids = new JSONArray();
        JSONObject gridTemplate = null;
        JSONObject fieldGridTemplates = null;
        if (gridSpecs != null && !gridSpecs.isEmpty()) {
            for (Object element : gridSpecs) {
                if (!(element instanceof JSONObject spec)) {
                    continue;
                }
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
                    if (inline instanceof JSONObject inlineGrid) {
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

        if(!ModelBoFields.OP_CREATE.equals(operation))FormUpdateSupport.merge(built.define(),baselineDefine,minimal);
        FormLayoutSupport.apply(built.define().getJSONObject("formConfig"),minimal);
        FormBehaviorSupport.apply(built.define(),minimal);
        // UPDATE requests may be sparse; only the final, merged candidate represents the save.
        var expectedBoFields = FormBoGuard7.names(built.define().getJSONObject("formConfig").get("fields"), "fieldName");
        if (bo != null) FormBoGuard7.protect(bo.getJSONObject("items").keySet(), expectedBoFields);

        Map<String, String> params = new LinkedHashMap<>();
        params.put("appId", appId);
        params.put("categoryName", categoryName);
        params.put("id", modelId);
        params.put("formItemId", "");
        // 平台对部分参数会去空白；把字符串内的空格转成 \u0020，JSON 解析后仍是空格。
        params.put("define", built.define().toJSONString().replace(" ", "\\u0020"));
        params.put("extParam", "");

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>(built.defaults());
        gridOptionWarnings(resolvedGrids, warnings);
        if (current != null) {
            ModelSnapshot latest = verifyBaseline(ModelBoFields.TYPE_FORM, operation, modelId, current.checksum(), user.getSessionId());
            FormBoGuard7.verifyDependencies(ModelPlanService.storedPlan(row), FormBoGuard7.dependencies(snapshots,latest));
            FormBoGuard7.requireExisting(bo.getJSONObject("items").keySet(),expectedBoFields);
        }
        try {
            platform.call(user.getSessionId(), CMD_FORM_SAVE, params);
        } catch (McpServiceException e) {
            boolean denied = Set.of("403", "FORBIDDEN", "UNAUTHENTICATED").contains(e.errorCode());
            String status = denied ? ModelBoFields.STATUS_FAILED : ModelBoFields.STATUS_PARTIAL;
            String message = e.errorCode() + ": 原生表单保存未确认，请回读模型及平台日志";
            updatePlan(row, status, message, warnings, user, "", "");
            Map<String,Object> result = baseResult(planId, status, operation, "FORM", modelId);
            result.put("saved",false);result.put("writeAttempted",!denied);result.put("published",false);
            result.put("errors",List.of(message));result.put("warnings",warnings);
            Map<String,Object> entry=modelEntry("FORM",modelId,"",false);entry.put("status","UNKNOWN");result.put("models",List.of(entry));
            return result;
        }

        String formChecksum = "";
        boolean formVerified = false;
        try {
            formChecksum = snapshots.discover(ModelBoFields.TYPE_FORM, modelId).checksum();
            JSONObject nativeAfter = fetchDefine(user, appId, categoryName, modelId);
            formVerified = FormReadbackSupport.verify(built.define().getJSONObject("formConfig"),
                    nativeAfter == null ? null : nativeAfter.getJSONObject("formConfig"), errors);
        } catch (McpServiceException e) {
            errors.add("CACHE_NOT_VERIFIED: 保存后无法回读表单: " + e.getMessage());
        }
        String boChecksum = "";
        boolean boVerified = false;
        if (!built.boDefId().isEmpty()) {
            try {
                ModelSnapshot afterBo = snapshots.discover(ModelBoFields.TYPE_BO, built.boDefId());
                boChecksum = afterBo.checksum();
                boVerified = FormBoGuard7.verify(expectedBoFields, afterBo.content(), errors);
            } catch (McpServiceException e) {
                errors.add("RELATED_MODEL_MISMATCH: 保存后无法回读 BO: " + e.getMessage());
            }
        }

        String finalStatus = errors.isEmpty()
                ? ModelBoFields.STATUS_APPLIED : ModelBoFields.STATUS_PARTIAL;
        updatePlan(row, finalStatus, String.join("；", errors), warnings, user, "", "");
        LOGGER.log(Level.INFO, () -> String.format(
                "MCP model.apply planId=%s modelType=FORM modelId=%s status=%s boAction=%s uid=%s",
                planId, modelId, finalStatus, built.boAction(), user.getUID()));

        Map<String, Object> result = baseResult(planId, finalStatus, operation, "FORM", modelId);
        result.put("saved", true);
        result.put("published", false);
        result.put("boAction", built.boAction());
        result.put("writeAttempted", true);
        List<Map<String, Object>> models = new ArrayList<>();
        models.add(modelEntry(ModelBoFields.TYPE_FORM, modelId, formChecksum, formVerified));
        if (!built.boDefId().isEmpty()) {
            models.add(modelEntry(ModelBoFields.TYPE_BO, built.boDefId(), boChecksum, boVerified));
        }
        result.put("models", models);
        result.put("errors", errors);
        result.put("warnings", warnings);
        result.put("verifiedAt", Instant.now().toString());
        return result;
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
            JSONObject minimal, boolean approvalPatch) {
        String planId = ModelPlanService.text(row.get(ModelBoFields.PLAN_ID));

        // 入参有两种形态：
        //   ① 最小入参 {appId, title, categoryName?, processGroupName?}
        //   ② 完整 define {elements, processProperties, processName, ...}
        // 早期只按 ① 取 appId/title，导致传完整 define 时报「缺少 title」——
        // 而完整 define 恰恰是唯一能改任务级业务属性（路由/审核菜单/表单权限）的路径。
        JSONObject fullDefine = null;
        Object rawFull = minimal.get("define");
        if (rawFull instanceof JSONObject o && o.containsKey("elements")) {
            fullDefine = o;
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
            if (appId.isEmpty()) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT", "按 tasks 建流程需要 appId");
            }
            JSONObject base = current == null ? null : parseDefine(current.content());
            // 取平台骨架作为默认字段来源：校验器要求 processProperties 等结构完整，
            // 逐键硬编码易漏。骨架同时提供 uuid/groupId 的「他流程」值，由 builder 覆盖。
            JSONObject skeleton = buildProcessSkeleton(
                    user, appId, modelId, processName.isEmpty() ? "流程" : processName);
            ProcessDefineBuilder.Built built =
                    ProcessDefineBuilder.build(ProcessFormPermissionSupport.prepare(minimal,user), base, modelId, skeleton);
            define = built.define();
            warnings.addAll(built.warnings());
        } else if (fullDefine != null) {
            define = JSONObject.parseObject(fullDefine.toJSONString());
            ProcessVersions7.checkMenuEncoding(define);
            warnings.add("采用入参提供的完整 define（含任务级业务属性）");
        } else if (ModelBoFields.OP_CREATE.equals(operation)) {
            define = buildProcessSkeleton(user, appId, modelId, processName);
            warnings.add("新建流程使用平台标准骨架（开始→用户任务→结束），"
                    + "业务属性为平台默认值；如需指定审批人/表单/菜单，请传完整 define");
        } else {
            if (current == null) {
                throw new McpServiceException("STALE_BASELINE", "基线流程已不可读: " + modelId);
            }
            define = parseDefine(current.content());
            warnings.add("更新流程以基线 define 为底，仅覆盖最小入参中给出的部分");
        }

        // 最小入参覆盖：只处理明确给出的键，其余保留骨架/基线/直传的值。
        applyProcessOverrides(define, minimal, warnings);
        // All four save paths, including full define, must retain valid designer defaults.
        ProcessModelDefaults.apply(define);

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

        Map<String, String> params = new LinkedHashMap<>();
        params.put("appId", appId);
        params.put("processDefId", modelId);
        params.put("op", ModelBoFields.OP_CREATE.equals(operation) ? "new" : ProcessVersions7.editOperation(processProperties(define)));
        params.put("define", define.toJSONString());
        params.put("message", ProcessModelDefaults.history(modelId,user.getUID(),user.getUserName(),"MCP model.apply " + planId));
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
                    if (data instanceof JSONObject dj) {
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

        // Native validation can take time. Re-read before writing even when another
        // editor does not participate in this JVM's per-model lock.
        if (current != null) {
            verifyBaseline(ModelBoFields.TYPE_PROCESS, operation, modelId, current.checksum(), user.getSessionId());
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
            if (saveData instanceof JSONObject sj) {
                innerResult = ModelPlanService.text(sj.get("result"));
                JSONArray list = sj.getJSONArray("jsonList");
                if (list != null && !list.isEmpty()
                        && list.get(0) instanceof JSONObject first) {
                    errorText = ModelPlanService.text(first.get("errorText"));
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

        // A readable graph alone cannot prove that a copied draft is still in the original lineage.
        String checksum = "";
        boolean verified = false;
        try {
            ModelSnapshot after = snapshots.discover(
                    ModelBoFields.TYPE_PROCESS, modelId, user.getSessionId());
            checksum = after.checksum();

            JSONObject readBack = parseDefine(after.content());
            int elementCount = readBack.getJSONObject("elements") == null
                    ? 0 : readBack.getJSONObject("elements").size();
            if (elementCount == 0) {
                errors.add("CACHE_NOT_VERIFIED: 保存后回读 define 不含元素");
            }
            if (current!=null && !ProcessVersions7.sameVersion(processProperties(parseDefine(current.content())),processProperties(readBack))) {
                errors.add("PROCESS_VERSION_CONFLICT: 回读版本或分组与更新前不同，请停止发布并核对版本列表");
            }
            if (current != null && fullDefine == null && !hasTasks
                    && !metadataMatches(define, readBack)) {
                errors.add("PROCESS_READBACK_MISMATCH: 流程属性或原节点、连线与预期不符，请回读核对，勿重放");
            }
            if (approvalPatch && !ApprovalInsertion7.matchesSaved(define,readBack)) {
                errors.add("APPROVAL_READBACK_MISMATCH: 节点、菜单、路由、权限、事件或条件线与计划不一致，请核对设计图，勿重复应用");
            }
            verified = errors.isEmpty();
        } catch (RuntimeException e) {
            errors.add("CACHE_NOT_VERIFIED: 保存后无法回读流程: " + e.getMessage());
        }

        String finalStatus = errors.isEmpty()
                ? ModelBoFields.STATUS_APPLIED : ModelBoFields.STATUS_PARTIAL;

        // 是否发布：mode=PUBLISH 时保存后立即发布（流程是三类模型里唯一有发布态的）
        boolean publishRequested = ModelBoFields.MODE_PUBLISH.equalsIgnoreCase(
                ModelPlanService.text(row.get(ModelBoFields.MODE)));
        boolean published = false;
        if (publishRequested && verified && !ModelBoFields.OP_DELETE.equals(operation)) {
            String groupId = processProperties(define).getString("processGroupId");
            Map<String, Object> pub = publishProcess(user, appId, modelId, warnings);
            published = Boolean.TRUE.equals(pub.get("published"));
            int status = processVersionStatus(user, appId, modelId, groupId);
            if (published && status != 1) {
                warnings.add("发布命令返回成功，但回读版本状态为 " + status + "（1=运行）");
                published = false;
            }
        }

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
     * <p>🔴 实测要点：{@code VERSION_MANAGER_PUBLISH} 必须**同时**传
     * {@code processDefId} 与 {@code currentProcessDefId}。只传后者会失败，
     * 且返回 {@code msg:"流程发布失败"} 而 {@code result} 仍是 {@code "ok"}。
     */
    private Map<String, Object> publishProcess(
            UserContext user, String appId, String modelId, List<String> warnings) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("appId", appId);
        // 两个 ID 都传：缺 processDefId 时平台静默失败
        params.put("processDefId", modelId);
        params.put("currentProcessDefId", modelId);
        params.put("isVue", "true");

        JSONObject envelope;
        try {
            envelope = platform.callEnvelope(
                    user.getSessionId(), CMD_PROCESS_PUBLISH, params);
        } catch (McpServiceException e) {
            warnings.add("发布失败: " + e.getMessage());
            return Map.of("published", false);
        }
        // 与删除同理：成败判据在 msg，不在 result
        String msg = ModelPlanService.text(envelope.get("msg"));
        boolean ok = msg.contains("流程发布成功");
        if (!ok) {
            warnings.add("发布未成功，平台返回: 「"
                    + (msg.isEmpty() ? "(空)" : msg) + "」");
        }
        return Map.of("published", ok);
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
        Object rows = data.get("data");
        if (!(rows instanceof JSONArray array) || array.isEmpty()) {
            return -1;
        }
        return ProcessVersions7.statusOf(array,modelId);
    }

    // Match the 7.1GA designer (bpmn.designer.biz.js). The source belongs to the platform,
    // while the new process and its start resource belong to the requested application.
    static Map<String,String> skeletonRequest(String appId,String processDefId,String processName) {
        return Map.of("sourceAppId", "_platform.infra",
                "sourceProcessDefId", "obj_7d246f14037e4a4eb8f32bfeb108c887",
                "processDefId", processDefId, "processName", processName, "appId", appId, "formDefId", "");
    }

    private JSONObject buildProcessSkeleton(
            UserContext user, String appId, String processDefId, String processName) {
        Map<String,String> params = skeletonRequest(appId,processDefId,processName);
        JSONObject data = platform.call(user.getSessionId(), CMD_PROCESS_SKELETON, params);
        Object nested = data.get("data");
        JSONObject define = nested instanceof JSONObject object && object.containsKey("elements")
                ? object
                : data;
        if (define.getJSONObject("elements") == null || define.getJSONObject("elements").isEmpty()
                || processProperties(define).isEmpty()) {
            throw new McpServiceException(
                    "PROCESS_SKELETON_FAILED", "请核对当前版本 _platform.infra 标准流程及设计器命令返回值");
        }
        return define;
    }

    static boolean metadataMatches(JSONObject expected, JSONObject actual) {
        JSONObject left = ProcessGraph7.object(expected.get("processProperties"));
        JSONObject right = ProcessGraph7.object(actual.get("processProperties"));
        if (left == null || right == null) return false;
        for (String key : List.of("categoryName", "processGroupName", "defaultInstanceTitle")) {
            if (!java.util.Objects.equals(left.get(key), right.get(key))) return false;
        }
        return java.util.Objects.equals(expected.get("processName"), actual.get("processName"))
                && ApprovalInsertion7.matchesSaved(expected, actual);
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
        if (full instanceof JSONObject fullDefine && fullDefine.containsKey("elements")) {
            warnings.add("最小入参带了完整 define，将以它为基准（其余键不再覆盖）");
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
    }

    /**
     * 取 {@code processProperties}。它是**字符串**里嵌 JSON（与 routeTxt 同类陷阱）。
     */
    private JSONObject processProperties(JSONObject define) {
        Object raw = define.get("processProperties");
        if (raw instanceof JSONObject object) {
            return object;
        }
        String text = raw == null ? "" : String.valueOf(raw);
        if (text.isBlank()) {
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
     * 保证 {@code processGroupId} 独占。
     *
     * <p>🔴 这是本项目发生过**数据丢失事故**的地方，规则必须严格。
     *
     * <p>平台语义：一个 {@code processGroupId} 代表「一个流程（含其全部版本）」。
     * {@code CONSOLE_M_PROCESS_REMOVE} 的参数就是 groupId，**删除的是整个分组**。
     *
     * <p>事故经过：CREATE 时骨架 define 取自应用内某个既有流程，
     * 它自带那个流程的 groupId。若新流程沿用了它，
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
            ProcessVersions7.editOperation(baseProps);
            props.put("versionId", baseVersionId);
            for (String key:List.of("versionNo","minorVersion","versionStatus")) {
                if (baseProps.containsKey(key)) props.put(key,baseProps.get(key));
                else props.remove(key);
            }
            define.put("processProperties", props.toJSONString());
            return;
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
        if (content instanceof JSONObject object) {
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

    private Map<String, Object> applyBoView(UserContext user, BO row, String operation, String modelId,
            ModelSnapshot current, JSONObject stored) {
        JSONObject desired = stored.getJSONObject("desired");
        if (desired == null) throw new McpServiceException("INVALID_PLAN_CONTENT", "视图计划缺少目标内容");
        String key = "BO:VIEW:" + desired.getString("appId") + ":" + desired.getString("name").toUpperCase(Locale.ROOT);
        java.util.concurrent.Semaphore lock = ApplyLocks.acquire(key);
        try {
            current = verifyBaseline("BO", operation, modelId, ModelPlanService.text(row.get(ModelBoFields.BASE_CHECKSUM)), user.getSessionId());
            return saveBoView(user, row, operation, modelId, current, stored);
        } finally {
            ApplyLocks.release(key, lock);
        }
    }

    /** View SQL is persisted only by native VIEW create/save; it must never enter TABLE field DDL. */
    private Map<String, Object> saveBoView(UserContext user, BO row, String operation, String modelId,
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
            ModelSnapshot after=snapshots.discover("BO",actualId,user.getSessionId());checksum=after.checksum();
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
        Map<String,Object> entry = modelEntry("BO",actualId,checksum,verified);
        if (!saved) entry.put("status", "UNKNOWN");
        result.put("models",List.of(entry));
        result.put("errors",errors);result.put("warnings",warnings);result.put("verifiedAt",Instant.now().toString());return result;
    }

    // ---------------------------------------------------------------- BO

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
        platform.call(user.getSessionId(), "CONSOLE_M_BO_DESIGN_BASEDATA_SAVE", params);
    }

    private Map<String,Object> applyIndexes(UserContext user, BO row, String operation, String id, String name,
                                            JSONObject spec, List<String> warnings) {
        String planId=ModelPlanService.text(row.get(ModelBoFields.PLAN_ID));
        List<String> errors=new ArrayList<>();
        int added=0;
        String checksum="";
        try {
            ModelSnapshot before=snapshots.discover("BO",id);
            if ("UPDATE".equals(operation) && !before.checksum().equals(ModelPlanService.text(row.get(ModelBoFields.BASE_CHECKSUM))))
                throw new McpServiceException("STALE_BASELINE","索引保存前 BO 已变化");
            added=BoIndexes7.save(platform,user.getSessionId(),id,spec,(JSONObject)before.content());
            ModelSnapshot after=snapshots.discover("BO",id);
            checksum=after.checksum();
            BoIndexes7.verify((JSONObject)before.content(),(JSONObject)after.content(),spec);
        } catch (RuntimeException e) {
            errors.add((e instanceof McpServiceException ex ? ex.errorCode() : "INDEX_SAVE_FAILED")+": 索引未全部确认，先回读 BO，勿盲目重试");
        }
        boolean ok=errors.isEmpty();
        String status=ok?ModelBoFields.STATUS_APPLIED:ModelBoFields.STATUS_PARTIAL;
        updatePlan(row,status,String.join("；",errors),warnings,user,id,name);
        Map<String,Object> result=baseResult(planId,status,operation,"BO",id);
        result.put("saved",ok || "CREATE".equals(operation)); result.put("published",false);
        if (ok) result.put("indexesAdded",added);
        result.put("models",List.of(modelEntry("BO",id,checksum,ok)));
        result.put("errors",errors); result.put("warnings",warnings); result.put("verifiedAt",Instant.now().toString());
        return result;
    }

    private Map<String, Object> applyBo(
            UserContext user,
            BO row,
            String operation,
            String modelId,
            ModelSnapshot current,
            JSONObject minimal) {

        String planId = ModelPlanService.text(row.get(ModelBoFields.PLAN_ID));
        String appId = ModelPlanService.text(minimal.get("appId"));
        String categoryName = ModelPlanService.text(minimal.get("categoryName"));
        String boTitle = firstNonEmpty(
                ModelPlanService.text(minimal.get("title")),
                ModelPlanService.text(minimal.get("name")));
        JSONArray existingItems;

        String boDefId;
        String boName;
        if (ModelBoFields.OP_CREATE.equals(operation)) {
            String entityName = ModelPlanService.text(minimal.get("name"));
            if (entityName.isEmpty()) {
                throw new McpServiceException("INVALID_ARGUMENT", "BO 最小入参缺少 name");
            }
            if (appId.isEmpty()) {
                throw new McpServiceException("INVALID_ARGUMENT", "新建 BO 需要 appId");
            }
            requireAppAllowed(appId);
            Map<String, String> create = new LinkedHashMap<>();
            create.put("appId", appId);
            create.put("entityName", entityName);
            create.put("entityTitle", boTitle.isEmpty() ? entityName : boTitle);
            create.put("groupName", categoryName);
            create.put("boType", "TABLE");
            create.put("viewType", "");
            create.put("viewSQL", "");
            create.put("target", "");
            JSONObject created = platform.call(user.getSessionId(), CMD_BO_CREATE, create);
            boDefId = ModelPlanService.text(created.get("id"));
            if (boDefId.isEmpty()) {
                throw new McpServiceException("APPLY_FAILED", "平台没有返回新建 BO 的 id");
            }
            JSONObject basedata = platform.call(
                    user.getSessionId(), CMD_BO_BASEDATA, Map.of("boDefId", boDefId));
            boName = ModelPlanService.text(basedata.get("boName"));
            boTitle = firstNonEmpty(
                    ModelPlanService.text(basedata.get("boTitle")), boTitle, boName);
            if (boName.isEmpty()) {
                throw new McpServiceException("APPLY_FAILED", "无法读取新建 BO 的真实表名");
            }
            existingItems = new JSONArray();
        } else {
            BOModel model = resolveBoModel(modelId);
            boDefId = model.getId();
            boName = model.getName();
            boTitle = firstNonEmpty(boTitle, model.getTitle(), boName);
            if (appId.isEmpty()) {
                appId = ModelPlanService.text(model.getAppId());
            }
            if (categoryName.isEmpty()) {
                categoryName = ModelPlanService.text(model.getCategoryName());
            }
            requireAppAllowed(appId);
            existingItems = platform.callArray(
                    user.getSessionId(), CMD_BO_MAPS_GET, Map.of("boDefId", boDefId));
        }

        JSONArray desiredFields = minimal.getJSONArray("fields");
        if (desiredFields == null || desiredFields.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "BO 最小入参至少需要一个字段");
        }
        Map<String, JSONObject> existingByName = new LinkedHashMap<>();
        for (Object element : existingItems) {
            if (element instanceof JSONObject item) {
                existingByName.put(
                        ModelPlanService.text(item.get("FIELD_NAME")).toUpperCase(Locale.ROOT), item);
            }
        }
        Set<String> desiredNames = new LinkedHashSet<>();
        JSONArray data = new JSONArray();
        for (Object element : desiredFields) {
            if (!(element instanceof JSONObject field)) {
                continue;
            }
            String name = ModelPlanService.text(field.get("name")).toUpperCase(Locale.ROOT);
            if (name.isEmpty()) {
                throw new McpServiceException("INVALID_ARGUMENT", "BO 字段缺少 name");
            }
            if (!desiredNames.add(name)) {
                throw new McpServiceException("INVALID_ARGUMENT", "BO 字段重复: " + name);
            }
            data.add(BoItemBuilder.build(field, existingByName.get(name)));
        }
        if (data.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "BO 最小入参没有有效字段");
        }

        Map<String, String> save = new LinkedHashMap<>();
        save.put("boDefId", boDefId);
        if (ModelBoFields.OP_UPDATE.equals(operation) && !minimal.getBooleanValue("replaceFields"))
            data = BoPatchSupport.preserve(existingItems, data);
        save.put("data", data.toJSONString());
        save.put("boTitle", boTitle);
        save.put("boDefName", boName);
        save.put("indexes", "");

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        if (ModelBoFields.OP_CREATE.equals(operation)) {
            warnings.add("平台会加应用表前缀，真实表名以 BASEDATA 回读为准: " + boName);
        } else {
            warnings.add(minimal.getBooleanValue("replaceFields") ? "显式replaceFields=true：未列字段将被移除，确认数据演进方案" : "BO增量保存：已补齐未列字段及原生标识，避免平台整表替换删除字段");
        }
        JSONObject related=null;
        if (current!=null && ModelBoFields.OP_UPDATE.equals(operation)) {
            related=ModelPlanService.storedPlan(row).getJSONObject("boDependencies");
            BoImpactGuard7.requireSame(related,BoImpactGuard7.capture(user,current));
            verifyBaseline("BO",operation,boDefId,current.checksum(),user.getSessionId());
        }
        try {
            platform.call(user.getSessionId(), CMD_BO_SAVE, save);
        } catch (McpServiceException e) {
            updatePlan(row, ModelBoFields.STATUS_FAILED, e.getMessage(), warnings, user, "", "");
            throw e;
        }

        if (minimal.containsKey("indexes")) return applyIndexes(user,row,operation,boDefId,boName,minimal,warnings);
        String checksum = "";
        boolean verified = false;
        try {
            ModelSnapshot after=snapshots.discover(ModelBoFields.TYPE_BO,boDefId);
            checksum=after.checksum();
            if(related!=null) {
                try {
                    BoImpactGuard7.compare(related,BoImpactGuard7.capture(user,after),errors);
                    if(errors.isEmpty()) warnings.add("BO_RELATED_VERIFIED: "+BoImpactGuard7.summary(related));
                } catch(RuntimeException ex) {
                    errors.add("BO_IMPACT_UNVERIFIED: 已保存，请回读关联表单、流程和视图，勿重放");
                }
            }
            verified = errors.isEmpty();
        } catch (McpServiceException e) {
            errors.add("CACHE_NOT_VERIFIED: 保存后无法回读 BO: " + e.getMessage());
        }

        String finalStatus = errors.isEmpty()
                ? ModelBoFields.STATUS_APPLIED : ModelBoFields.STATUS_PARTIAL;
        updatePlan(row, finalStatus, String.join("；", errors), warnings, user, boDefId, boName);
        LOGGER.log(Level.INFO, () -> String.format(
                "MCP model.apply planId=%s modelType=BO modelId=%s status=%s uid=%s",
                planId, boDefId, finalStatus, user.getUID()));

        Map<String, Object> result = baseResult(planId, finalStatus, operation, "BO", boDefId);
        result.put("saved", true);
        result.put("published", false);
        List<Map<String, Object>> models = new ArrayList<>();
        models.add(modelEntry(ModelBoFields.TYPE_BO, boDefId, checksum, verified));
        result.put("models", models);
        result.put("errors", errors);
        result.put("warnings", warnings);
        result.put("verifiedAt", Instant.now().toString());
        return result;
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
                    if (value instanceof JSONObject candidate) {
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
            if (element instanceof JSONObject field
                    && field.getJSONObject("nestedGrid") != null) {
                attachExistingGrid(baselineDefine, field.getJSONObject("nestedGrid"));
            }
        }
    }

    private JSONObject matchGrid(JSONArray grids, JSONObject spec) {
        if (grids == null) {
            return null;
        }
        for (Object element : grids) {
            if (element instanceof JSONObject candidate) {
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
        if (child != null) {
            spec.put("boDefId", child.getId());
            spec.put("boDefName", child.getName());
            spec.put("boTitle", firstNonEmpty(
                    ModelPlanService.text(spec.get("title")),
                    child.getTitle(), child.getName()));
            spec.put("boAction", "BIND");
            spec.put("_boMetadata", resolveBo(new JSONObject(Map.of("boModelId",child.getId())),""));
            JSONArray fields = spec.getJSONArray("fields");
            if (fields != null) {
                for (Object element : fields) {
                    if (!(element instanceof JSONObject field)) {
                        continue;
                    }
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
                if (element instanceof JSONObject field
                        && field.getJSONObject("nestedGrid") != null) {
                    field.put("nestedGrid",
                            resolveGridSpec(field.getJSONObject("nestedGrid")));
                }
            }
        }
        return spec;
    }

    static String formBoFallback(String operation,JSONObject minimal,String baselineBoId) {
        if(ModelBoFields.OP_CREATE.equals(operation)
                || !ModelPlanService.text(minimal.get("boModelId")).isEmpty()
                || !ModelPlanService.text(minimal.get("boName")).isEmpty())return "";
        return baselineBoId;
    }

    private JSONObject resolveBo(JSONObject minimal, String fallbackBoModelId) {
        String boModelId = ModelPlanService.text(minimal.get("boModelId"));
        String boName = ModelPlanService.text(minimal.get("boName"));
        BOModel model = null;
        if (!boModelId.isEmpty()) {
            model = BOCache.getInstance().getModel(boModelId);
            if(model==null)throw new McpServiceException("MODEL_NOT_FOUND","显式指定的BO模型不存在: "+boModelId);
        } else if (!boName.isEmpty()) {
            model = BOCache.getInstance().getModelByEntityName(boName);
        } else if (!fallbackBoModelId.isEmpty()) {
            model = BOCache.getInstance().getModel(fallbackBoModelId);
        }
        if (model == null) {
            if (boName.isEmpty()) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT", "表单最小入参缺少 boName 或 boModelId");
            }
            return null;
        }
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
            if (!(element instanceof JSONObject spec)) {
                continue;
            }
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
}
