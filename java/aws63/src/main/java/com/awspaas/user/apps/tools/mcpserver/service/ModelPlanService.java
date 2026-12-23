package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.config.McpProcesses;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.bo.engine.BO;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.exception.AWSAPIException;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.config.ModelBoFields;
import com.awspaas.user.apps.tools.mcpserver.model.ModelChange;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 建模计划的生成与校验。
 *
 * <p>本版本实现 discover、plan、validate、apply 四段。{@code apply} 只走设计器命令
 * {@code CONSOLE_M_FORM_DESIGNER_SAVE}（FORM 的 CREATE/UPDATE、DRAFT），
 * BO 单独 apply 和 {@code publish} 仍未实现，计划状态最多走到 {@code APPLIED}。
 *
 * <p>计划落库到 {@code BO_EU_MCP_MODEL_PLAN}。差异与目标内容一起序列化进
 * {@code CHANGESJSON}，避免在校验时要求客户端重新提交目标内容。
 */
public final class ModelPlanService {

    private static final String PAYLOAD_VERSION = "1";
    private static final int MAX_STORED_PATHS = 20;

    /**
     * 建模计划维护视图的流程定义。
     *
     * <p>计划表的大文本字段必须挂在真实流程实例下才能保存，因此每条计划先创建
     * 一个仅存储的维护实例，再写 BO 数据。该流程不驱动任何业务活动。</p>
     *
     * <p>🔴 该 id 分版本：7.x 用 {@code obj_a7c812f0...}，6.3GA 只有一个维护流程
     * （{@code MCP服务配置}），两个用途共用。统一取 {@link McpProcesses#MODEL_PLAN}。</p>
     */
    private static final String MAINTENANCE_PROCESS_DEF_ID = McpProcesses.MODEL_PLAN;

    private final ModelSnapshotService snapshots;
    private final ModelDiffService diffService;

    public ModelPlanService(ModelSnapshotService snapshots, ModelDiffService diffService) {
        this.snapshots = snapshots;
        this.diffService = diffService;
    }

    public Map<String, Object> createPlan(UserContext user, Map<String, Object> payload) {
        String modelType = requiredText(payload, "modelType");
        boolean dw = ModelBoFields.TYPE_DW.equalsIgnoreCase(modelType);
        String operation = optionalText(payload, "operation", dw ? ModelBoFields.OP_CREATE : ModelBoFields.OP_UPDATE)
                .toUpperCase(Locale.ROOT);
        boolean dwUpdate = dw && ModelBoFields.OP_UPDATE.equals(operation);
        if (dw && !dwUpdate && !ModelBoFields.OP_CREATE.equals(operation)) {
            throw new McpServiceException("DW_UNSUPPORTED_OPERATION", "DW 支持 CREATE 和 UPDATE");
        }
        boolean formUpdate = FormUpdateService.isUpdate(modelType, operation);
        String modelId = dw && !dwUpdate ? optionalText(payload, "modelId", "dw-plan-" + UUID.randomUUID())
                : requiredText(payload, "modelId");
        if (!ModelBoFields.OP_CREATE.equals(operation)
                && !ModelBoFields.OP_UPDATE.equals(operation)
                && !ModelBoFields.OP_DELETE.equals(operation)) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "operation 只支持 CREATE、UPDATE、DELETE");
        }

        ModelSnapshot base = null;
        try {
            base = snapshots.discover(modelType, modelId, user.getSessionId());
        } catch (McpServiceException e) {
            if (ModelBoFields.OP_CREATE.equals(operation) && "MODEL_NOT_FOUND".equals(e.errorCode())) {
                base = null;
            } else {
                throw e;
            }
        }

        Object desired;
        List<String> expandedDefaults = Compat.listOf();
        if (ModelBoFields.OP_DELETE.equals(operation)) {
            if (base == null) {
                throw new McpServiceException("MODEL_NOT_FOUND", "待删除的模型不存在: " + modelId);
            }
            desired = null;
        } else {
            desired = normalizeDesired(payload.get("desiredContent"));
            if (desired == null) {
                throw new McpServiceException("INVALID_ARGUMENT", "desiredContent 不能为空");
            }
        }
        // 原始入参用于 apply 阶段重新展开成设计器 define；展开后的快照只用于比对。
        Object requested = desired;
        if (requested instanceof Map && ((Map<?,?>)requested).get("fields") instanceof List) {
            for (Object field : (List<?>) ((Map<?,?>)requested).get("fields")) {
                if (field instanceof Map && ((Map<?,?>)field).containsKey("choice")
                        && (!ModelBoFields.TYPE_BO.equalsIgnoreCase(modelType) || BoViewService.isView(requested, base))) {
                    throw new McpServiceException("INVALID_CHOICE", "选项组件请配置在本地 BO 的 fields 上");
                }
                if (field instanceof Map && ((Map<?,?>)field).containsKey("attachment")
                        && (!ModelBoFields.TYPE_BO.equalsIgnoreCase(modelType) || BoViewService.isView(requested, base))) {
                    throw new McpServiceException("INVALID_ATTACHMENT", "附件请在本地 BO 表的 fields 上配置");
                }
                if (field instanceof Map && ((Map<?,?>)field).containsKey("addressPicker")
                        && (!ModelBoFields.TYPE_BO.equalsIgnoreCase(modelType) || BoViewService.isView(requested, base))) {
                    throw new McpServiceException("INVALID_ADDRESS_PICKER", "地址簿请在本地 BO 表的 fields 上配置");
                }
            }
        }
        if (requested instanceof Map && ((Map<?,?>)requested).containsKey("addFields")) {
            if (!formUpdate) throw new McpServiceException("FORM_UPDATE_UNSUPPORTED","addFields 仅用于已有 PC 表单的 UPDATE");
            FormScripts63.requireDesigner(user);
        }
        if (requested instanceof Map && (((Map<?,?>)requested).containsKey("rulePatch") || ((Map<?,?>)requested).containsKey("behaviorPatch")) && !formUpdate)
            throw new McpServiceException("FORM_UPDATE_UNSUPPORTED", "请先创建表单，再用 FORM UPDATE 追加原生规则");
        if (requested instanceof Map && ModelBoFields.TYPE_FORM.equalsIgnoreCase(modelType)) {
            Map<?,?> form = (Map<?,?>)requested;
            if (!formUpdate && (form.containsKey("scripts") || form.containsKey("scriptPatch") || form.containsKey("layoutRows")))
                throw new McpServiceException("FORM_UPDATE_UNSUPPORTED", "先CREATE表单、绑定子表，再按实际表单ID用UPDATE配置事件和行布局");
            if (form.containsKey("scripts") || form.containsKey("scriptPatch") || form.containsKey("rulePatch") || form.containsKey("behaviorPatch")) FormScripts63.requireDesigner(user);
        }
        if (requested instanceof Map && FlowControl63.configured((Map<?,?>)requested)
                && (!ModelBoFields.TYPE_PROCESS.equalsIgnoreCase(modelType) || !ModelBoFields.OP_CREATE.equals(operation)))
            throw new McpServiceException("INVALID_FLOW_CONTROL","流程控制快捷参数仅支持 PROCESS CREATE");
        if (ModelBoFields.TYPE_PROCESS.equalsIgnoreCase(modelType)) {
            validateProcessTasks(user, requested);
        }

        JSONObject insertion = null;
        if (payload.get("desiredContent") instanceof Map && ((Map<?,?>)payload.get("desiredContent")).containsKey(TierUpdate63.KEY)) {
            if (!"PROCESS".equalsIgnoreCase(modelType) || !"UPDATE".equals(operation) || !"DRAFT".equalsIgnoreCase(optionalText(payload,"mode","DRAFT")))
                throw new McpServiceException("INVALID_TIER_UPDATE","updateApprovalTiers 仅允许 PROCESS UPDATE DRAFT");
            insertion=new JSONObject(true);
            desired=TierUpdate63.plan(user,modelId,(JSONObject)base.content(),(JSONObject)JSON.toJSON(requested),insertion);
        } else if (payload.get("desiredContent") instanceof Map && ((Map<?,?>)payload.get("desiredContent")).containsKey("insertApproval")) {
            ApprovalInsertion63.requireMode(modelType, operation, optionalText(payload,"mode",ModelBoFields.MODE_DRAFT));
            JSONObject request = (JSONObject)JSON.toJSON(requested);
            ApprovalInsertion63.requireDraft(user,modelId,request);
            insertion = new JSONObject(true);
            desired = ApprovalInsertion63.plan((JSONObject)base.content(),modelId,request,insertion);
        } else if (ModelBoFields.TYPE_BO.equalsIgnoreCase(modelType) && desired != null && BoViewService.isView(requested, base)) {
            desired = BoViewService.prepare(requested, base, ModelBoFields.OP_CREATE.equals(operation));
        } else if (dwUpdate) {
            desired = DwUpdateService.plan(modelId, requested);
        } else if (dw) {
            JSONObject spec = DwModelService.plan(desired);
            DwModelService.assertAvailable(spec);
            desired = spec;
        } else if (formUpdate) {
            desired = FormUpdateService.plan(base, requested);
        } else if (desired != null) {
            ModelInputExpander.Expansion expansion = ModelInputExpander.expand(
                    modelType,
                    desired,
                    base == null ? null : base.content(),
                    ModelPlanService::resolveBoModelId,
                    ModelBoFields.OP_CREATE.equals(operation));
            desired = expansion.model();
            expandedDefaults = expansion.defaults();
        }

        // 展开后的目标快照只带 title/items 等少数根键，直接与基线 formContent 比对会把
        // designVersion/url/updateTime 等结构键全判成删除。以基线为底、用目标覆盖后再比对。
        if (!formUpdate && desired != null && ModelBoFields.TYPE_FORM.equalsIgnoreCase(modelType) && base != null
                && desired instanceof Map<?, ?>) {
            Map<?, ?> desiredMap = (Map<?, ?>) desired;
            JSONObject seeded = JSON.parseObject(JSON.toJSONString(base.content()));
            for (Map.Entry<?, ?> entry : desiredMap.entrySet()) {
                seeded.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            // fieldLabel/grids/fieldGrids/fieldHasMap 是展开器的内部产物，不是模型的
            // 结构键；基线快照里没有它们，留着会在差异里产生纯噪音的 add。
            for (String helper : Compat.listOf("fieldLabel", "grids", "fieldGrids", "fieldHasMap")) {
                seeded.remove(helper);
            }
            desired = seeded;
        }
        // 🔴 流程 define 的 uuid 必须在此固定，不能留到 apply 再改。
        //
        // 平台在 discover 时给每份 define 塞一个**每次读取都不同**的随机 uuid
        // （实测连续两次读到 obj_b5b96be2… / obj_2f14ec33…）。若 plan 阶段不管它，
        // 计划里存的 desiredChecksum 就基于那个随机值；而 apply 前会强制把 uuid
        // 覆盖成 processDefId，checksum 随即变化 → validate 报
        // DESIRED_CHECKSUM_MISMATCH → 状态 FAILED → 无法 apply。
        //
        // 这里先规范化，plan 与 apply 用同一个 uuid，checksum 才稳定。
        if (ModelBoFields.TYPE_PROCESS.equalsIgnoreCase(modelType)
                && desired instanceof Map<?, ?>) {
            Map<?, ?> desiredMap = (Map<?, ?>) desired;
            Object inner = desiredMap.get("define");
            JSONObject target = null;
            if (inner instanceof Map<?, ?>) {
                target = JSON.parseObject(JSON.toJSONString(inner));
            } else if (desiredMap.containsKey("elements")) {
                target = JSON.parseObject(JSON.toJSONString(desiredMap));
            }
            if (target != null && target.containsKey("elements")) {
                target.put("uuid", modelId);
                // 保持入参原形：{define:{...}} 就更新内层，摊平的 define 就整体替换。
                // 千万别在此额外套一层——validateProcessDesired 查的是**顶层** elements，
                // 多包一层会让它误报「流程 define 缺少 elements 对象」。
                if (desiredMap.containsKey("define")) {
                    Map<String, Object> wrapper =
                            new java.util.LinkedHashMap<String, Object>();
                    for (Map.Entry<?, ?> e : desiredMap.entrySet()) {
                        wrapper.put(String.valueOf(e.getKey()), e.getValue());
                    }
                    wrapper.put("define", target);
                    desired = wrapper;
                } else {
                    desired = JSON.parseObject(target.toJSONString());
                }
            }
        }

        // 流程同理：UPDATE 的最小入参只有 appId/title/categoryName，直接 diff 会把
        // 整个 elements 判成「删除」。以基线 define 为底覆盖，差异才反映真实意图。
        if (desired != null && ModelBoFields.TYPE_PROCESS.equalsIgnoreCase(modelType)
                && base != null && desired instanceof Map<?, ?>
                && !((Map<?, ?>) desired).containsKey("elements")
                && !((Map<?, ?>) desired).containsKey("define")) {
            desired = mergeProcessDesired(base.content(), (Map<?, ?>) desired);
        }

        // FORM 用字段级差异：按字段名对齐基线控件，输出可读的 add/remove/replace；
        // 通用 list diff 依赖控件 id，展开层重建 id 时会退化成索引比较。
        List<ModelChange> changes;
        if (dwUpdate) {
            JSONObject spec = (JSONObject) desired;
            changes = diffService.diff(spec.get("before"), spec.get("target"));
        } else if (formUpdate) {
            changes = FormUpdateService.changes((JSONObject) desired);
        } else if (ModelBoFields.TYPE_FORM.equalsIgnoreCase(modelType)) {
            changes = formFieldChanges(base, requested);
        } else {
            changes = diffService.diff(dw ? Collections.emptyMap() : base == null ? null : base.content(), desired);
        }
        boolean requiresConfirmation = requiresConfirmation(operation, changes);
        String planId = UUID.randomUUID().toString();
        String confirmToken = requiresConfirmation ? UUID.randomUUID().toString() : "";
        String modelName = dw ? ((JSONObject) desired).getString("title")
                : base == null ? modelId : base.modelName();

        JSONObject summary = new JSONObject(true);
        summary.put("payloadVersion", PAYLOAD_VERSION);
        summary.put("changeCount", changes.size());
        summary.put("changedPaths", changes.stream()
                .map(ModelChange::path)
                .limit(MAX_STORED_PATHS)
                .collect(java.util.stream.Collectors.toList()));

        // §3.1：FORM 计划必须能看到关联 BO 的基线与目标，以及引用关系。
        JSONObject joint = formUpdate ? null : jointPlan(modelType, base, desired, requested, changes);
        JSONObject stored = new JSONObject(true);
        stored.put("payloadVersion", PAYLOAD_VERSION);
        stored.put("operation", operation);
        stored.put("baseVersion", base == null ? "" : base.version());
        stored.put("baseChecksum", base == null ? "" : base.checksum());
        stored.put("requested", requested);
        stored.put("desired", desired);
        stored.put("changes", changes.stream().map(ModelChange::toWireValue).collect(java.util.stream.Collectors.toList()));
        if (joint != null) {
            stored.put("joint", joint);
        }

        BO row = new BO();
        row.set(ModelBoFields.PLAN_ID, planId);
        row.set(ModelBoFields.MODEL_TYPE, modelType.toUpperCase(Locale.ROOT));
        row.set(ModelBoFields.MODEL_ID, modelId);
        row.set(ModelBoFields.MODEL_NAME, modelName);
        row.set(ModelBoFields.OPERATION, operation);
        row.set(ModelBoFields.BASE_VERSION, base == null ? "" : base.version());
        row.set(ModelBoFields.BASE_CHECKSUM, base == null ? "" : base.checksum());
        row.set(ModelBoFields.DESIRED_CHECKSUM,
                desired == null ? "" : ModelSnapshotService.checksum(desired));
        row.set(ModelBoFields.STATUS, ModelBoFields.STATUS_PLANNED);
        String mode = optionalText(payload, "mode", ModelBoFields.MODE_DRAFT)
                .toUpperCase(Locale.ROOT);
        // 流程是唯一有发布态的模型：mode=PUBLISH 表示保存后发布为运行版。
        // FORM/BO 保存即生效，没有发布态，因此只接受 DRAFT。
        boolean process = ModelBoFields.TYPE_PROCESS.equalsIgnoreCase(modelType);
        if (ModelBoFields.MODE_PUBLISH.equals(mode)) {
            if (!process) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT", "PUBLISH 只适用于流程，其他模型的 mode 只支持 DRAFT");
            }
            if (ModelBoFields.OP_DELETE.equals(operation)) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT", "DELETE 计划不支持 mode=PUBLISH");
            }
        } else if (!ModelBoFields.MODE_DRAFT.equals(mode)) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "mode 只支持 DRAFT"
                            + (process ? " 或 PUBLISH（流程）" : ""));
        }
        row.set(ModelBoFields.MODE, mode);
        row.set(ModelBoFields.CONFIRM_TOKEN, confirmToken);
        row.set(ModelBoFields.REQUIRES_CONFIRMATION, requiresConfirmation ? "1" : "0");
        // 大文本挂在维护实例下保存，因此这里可以写入完整差异与目标内容。
        row.set(ModelBoFields.CHANGES_JSON, wrapBigText(stored.toJSONString()));
        JSONObject impact = impact(operation, changes);
        impact.put("payloadVersion", PAYLOAD_VERSION);
        impact.put("changeCount", summary.get("changeCount"));
        impact.put("changedPaths", summary.get("changedPaths"));
        row.set(ModelBoFields.IMPACT_JSON, impact.toJSONString());
        List<String> planWarnings = warnings(formUpdate ? "" : modelType, changes);
        planWarnings.addAll(expandedDefaults);
        if (ModelBoFields.TYPE_BO.equalsIgnoreCase(modelType) && ModelBoFields.OP_UPDATE.equals(operation)) {
            planWarnings.add(BoViewService.isView(desired, base)
                    ? "VIEW字段由SQL结果自动生成；请保持被表单或报表引用的列名和类型，保存后立即生效"
                    : "BO UPDATE 保留所有未列出的字段，应用前会检查已有数据和字段结构");
        }
        if (dw && !dwUpdate) {
            planWarnings.add("数据窗口沿用平台访问控制，请在门户部署和授权前核对默认可见列及数据范围");
            if (((JSONObject) desired).getBooleanValue("existingWindow")) {
                planWarnings.add("本次向已有流程数据窗口追加子视图，用户继续通过原窗口的访问权限进入");
            }
        }
        // 🔴 职责边界：agent 一律用 DRAFT；是否切成运行态由用户决定。
        //
        // 注意区分两件事：
        //   - 跑实例：**设计态就能跑**。实测 versionStatus=0 下
        //     grant → instance.start → task.complete 全程通过，
        //     挡启动的只有授权，不是发布状态。所以 agent 不需要为了
        //     「验证能跑」而发布。
        //   - 发布：把流程置为运行版，对已授权用户可见可发起，
        //     平台无常规入口转回设计态。这是面向最终用户的状态变更，
        //     属用户决策。
        //
        // 这里不拦截（用户明确要求发布时仍需可用），只在计划阶段给出提示。
        if (ModelBoFields.MODE_PUBLISH.equals(mode)) {
            planWarnings.add(
                    "mode=PUBLISH：流程将置为运行版，对已授权用户可见、可发起，"
                            + "平台无常规入口转回设计态。若只想验证流程能否跑通，"
                            + "用 mode=DRAFT 即可（设计态就能启动实例，无需发布）；"
                            + "发布属用户决定，应已获得明确确认。");
        }
        row.set(ModelBoFields.WARNINGS, String.join("；", planWarnings));
        row.set(ModelBoFields.ERRORS, "");
        row.set(ModelBoFields.CREATED_BY, user.getUID());

        ProcessInstance instance = createMaintenanceInstance(user, modelName);
        SDK.getBOAPI().create(ModelBoFields.PLAN_BO, row, instance, user);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("planId", planId);
        result.put("modelType", modelType.toUpperCase(Locale.ROOT));
        result.put("modelId", modelId);
        result.put("modelName", modelName);
        result.put("operation", operation);
        result.put("status", ModelBoFields.STATUS_PLANNED);
        result.put("baseVersion", base == null ? "" : base.version());
        result.put("baseChecksum", base == null ? "" : base.checksum());
        result.put("desiredChecksum", desired == null ? "" : ModelSnapshotService.checksum(desired));
        result.put("changes", changes.stream().map(ModelChange::toWireValue).collect(java.util.stream.Collectors.toList()));
        if (joint != null) {
            result.put("joint", joint);
        }
        result.put("impact", impact(operation, changes));
        result.put("warnings", planWarnings);
        result.put("requiresConfirmation", requiresConfirmation);
        result.put("confirmToken", confirmToken);
        result.put("applySupported", true);
        if (insertion!=null) result.put("resolvedContent",insertion);
        if (dw || formUpdate) {
            // Fastjson 默认会把重复对象写为 $ref，计划参数需要可独立读取。
            result.put("resolvedContent", JSON.parseObject(JSON.toJSONString(desired)));
        }
        return result;
    }

    public Map<String, Object> validatePlan(UserContext user, Map<String, Object> payload) {
        String planId = requiredText(payload, "planId");
        BO row = loadPlanForValidation(planId);
        String modelType = text(row.get(ModelBoFields.MODEL_TYPE));
        if (!ModelBoFields.TYPE_DW.equals(modelType)
                && !FormUpdateService.isUpdate(modelType, text(row.get(ModelBoFields.OPERATION)))) {
            return validatePlan(user, payload, row, planId);
        }
        java.util.concurrent.Semaphore lock = ApplyLocks.acquire(planId);
        try {
            return validatePlan(user, payload, loadPlanForValidation(planId), planId);
        } finally {
            ApplyLocks.release(planId, lock);
        }
    }

    private BO loadPlanForValidation(String planId) {
        BO row = SDK.getBOAPI()
                .query(ModelBoFields.PLAN_BO, true)
                .addQuery(ModelBoFields.PLAN_ID + " =", planId)
                .detail();
        if (row == null) {
            throw new McpServiceException("PLAN_NOT_FOUND", "建模计划不存在: " + planId);
        }
        return row;
    }

    private Map<String, Object> validatePlan(UserContext user, Map<String, Object> payload, BO row, String planId) {
        String modelType = text(row.get(ModelBoFields.MODEL_TYPE));
        String modelId = text(row.get(ModelBoFields.MODEL_ID));
        String operation = text(row.get(ModelBoFields.OPERATION));
        boolean formUpdate = FormUpdateService.isUpdate(modelType, operation);
        boolean dw = ModelBoFields.TYPE_DW.equalsIgnoreCase(modelType);
        String state = text(row.get(ModelBoFields.STATUS));
        if ((dw || formUpdate) && !ModelBoFields.STATUS_PLANNED.equals(state)
                && !ModelBoFields.STATUS_VALIDATED.equals(state)) {
            throw new McpServiceException("PLAN_NOT_VALIDATABLE", "该计划已结束，请查询应用结果或重新生成计划");
        }
        String baseChecksum = text(row.get(ModelBoFields.BASE_CHECKSUM));
        String desiredChecksum = text(row.get(ModelBoFields.DESIRED_CHECKSUM));

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Object desired = ModelBoFields.OP_DELETE.equals(operation) || formUpdate
                ? null
                : normalizeDesired(payload.get("desiredContent"));
        if (!ModelBoFields.OP_DELETE.equals(operation) && desired == null) {
            desired = storedDesired(row);
        }
        if (dw) {
            JSONObject stored = storedPlan(row);
            try {
                desired = ModelBoFields.OP_UPDATE.equals(operation)
                        ? DwUpdateService.checked(modelId, stored, desiredChecksum) : DwModelService.checked(stored, desiredChecksum);
            } catch (McpServiceException e) {
                errors.add(e.errorCode() + ": " + e.getMessage());
            }
        }
        if (ModelBoFields.TYPE_PROCESS.equalsIgnoreCase(modelType) && !ModelBoFields.OP_DELETE.equals(operation)) {
            JSONObject plan = storedPlan(row);
            try {
                validateProcessTasks(user, plan == null ? desired : plan.get("requested"));
                if (plan!=null && plan.get("requested") instanceof JSONObject && plan.getJSONObject("requested").containsKey(TierUpdate63.KEY))
                    TierUpdate63.checkTarget(user,modelId,plan.getJSONObject("desired"));
                if (plan!=null && plan.get("requested") instanceof JSONObject && AmountTiers63.configured(plan.getJSONObject("requested"))) {
                    ApprovalInsertion63.requireDraft(user,modelId,plan.getJSONObject("requested"));
                    AmountTiers63.verifySource(plan.getJSONObject("requested"),plan.getJSONObject("desired"));
                }
            } catch (McpServiceException e) {
                errors.add(e.errorCode() + ": " + e.getMessage());
            }
        }
        if (!dw && !formUpdate && desired != null && ModelInputExpander.isMinimal(desired)) {
            ModelInputExpander.Expansion expansion = ModelInputExpander.expand(
                    modelType, desired, baseContentOf(modelType, modelId, user.getSessionId()),
                    ModelPlanService::resolveBoModelId,
                    ModelBoFields.OP_CREATE.equals(operation));
            desired = expansion.model();
            warnings.addAll(expansion.defaults());
        }
        if (!ModelBoFields.OP_DELETE.equals(operation) && desired == null) {
            warnings.add("DESIRED_CONTENT_NOT_PROVIDED: 未提供 desiredContent，本次只校验基线，不校验目标内容");
        }
        String status;

        ModelSnapshot current;
        try {
            current = snapshots.discover(modelType, modelId, user.getSessionId());
        } catch (McpServiceException e) {
            current = null;
            if (!ModelBoFields.OP_CREATE.equals(operation)) {
                errors.add(e.errorCode() + ": " + e.getMessage());
            }
        }

        String currentChecksum = current == null ? "" : current.checksum();
        if (ModelBoFields.OP_CREATE.equals(operation)) {
            if (current != null) {
                status = ModelBoFields.STATUS_STALE_BASELINE;
                errors.add("STALE_BASELINE: 计划基于“模型不存在”，但当前已存在同 ID 模型");
            } else {
                status = ModelBoFields.STATUS_VALIDATED;
            }
        } else if (current == null) {
            status = ModelBoFields.STATUS_STALE_BASELINE;
            errors.add("STALE_BASELINE: 基线模型已不可读");
        } else if (!currentChecksum.equals(baseChecksum)) {
            status = ModelBoFields.STATUS_STALE_BASELINE;
            errors.add("STALE_BASELINE: 基线摘要已变化，需重新生成计划");
        } else {
            status = ModelBoFields.STATUS_VALIDATED;
        }

        if (dw && !errors.isEmpty() && ModelBoFields.STATUS_VALIDATED.equals(status)) {
            status = errors.stream().anyMatch(e -> e.startsWith("STALE_BASELINE:"))
                    ? ModelBoFields.STATUS_STALE_BASELINE : ModelBoFields.STATUS_FAILED;
        }
        if (formUpdate && ModelBoFields.STATUS_VALIDATED.equals(status)) {
            try {
                desired = FormUpdateService.checked(current, storedPlan(row), desiredChecksum).spec;
            } catch (McpServiceException e) {
                errors.add(e.errorCode() + ": " + e.getMessage());
                status = "STALE_BASELINE".equals(e.errorCode())
                        ? ModelBoFields.STATUS_STALE_BASELINE : ModelBoFields.STATUS_FAILED;
            }
        } else if (!dw && ModelBoFields.STATUS_VALIDATED.equals(status) && desired != null) {
            validateDesired(modelType, desired, errors, warnings);
            if (ModelBoFields.TYPE_BO.equalsIgnoreCase(modelType) && BoViewService.isView(desired, current)) {
                try { BoViewService.checkSource((JSONObject) desired); }
                catch (McpServiceException e) { errors.add(e.errorCode() + ": " + e.getMessage()); }
            }
            // 分类校验放在 plan 阶段：让 model.plan 就失败，而不是等到 apply。
            // 早失败能省掉一次完整的保存往返，也避免"计划成功、执行失败"的困惑状态。
            validateCategoryName(operation, modelType, desired, current, errors);
            if (!errors.isEmpty()) {
                status = ModelBoFields.STATUS_FAILED;
            } else if (!ModelSnapshotService.checksum(desired).equals(desiredChecksum)) {
                status = ModelBoFields.STATUS_FAILED;
                errors.add("DESIRED_CHECKSUM_MISMATCH: 计划中的目标内容与创建时不一致");
            }
        }

        // 计划行挂在维护实例下，BINDID 是流程实例 ID，不是 planId。
        BO update = new BO();
        update.set(ModelBoFields.STATUS, status);
        update.set(ModelBoFields.ERRORS, String.join("；", errors));
        update.set(ModelBoFields.WARNINGS, String.join("；", warnings));
        update.set(ModelBoFields.VERIFIED_AT, Timestamp.from(Instant.now()));
        update.setBindId(text(row.getBindId()));
        SDK.getBOAPI().updateByBindId(ModelBoFields.PLAN_BO, update);

        List<ModelChange> changes;
        if (dw && ModelBoFields.OP_UPDATE.equals(operation)) {
            if (errors.isEmpty()) {
                JSONObject spec = (JSONObject) desired;
                changes = diffService.diff(spec.get("before"), spec.get("target"));
            } else {
                changes = Collections.emptyList();
            }
        } else if (formUpdate) {
            changes = errors.isEmpty() ? FormUpdateService.changes((JSONObject) desired) : Collections.emptyList();
        } else {
            changes = (desired == null && !ModelBoFields.OP_DELETE.equals(operation))
                    ? Compat.listOf() : diffService.diff(current == null ? null : current.content(), desired);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("planId", planId);
        result.put("modelType", modelType);
        result.put("modelId", modelId);
        result.put("operation", operation);
        result.put("status", status);
        result.put("baseChecksum", baseChecksum);
        result.put("currentChecksum", currentChecksum);
        result.put("desiredChecksum", desiredChecksum);
        result.put("changes", changes.stream().map(ModelChange::toWireValue).collect(java.util.stream.Collectors.toList()));
        result.put("errors", errors);
        result.put("warnings", warnings);
        result.put("applySupported", true);
        return result;
    }

    public Map<String, Object> getPlan(String planId) {
        BO row = SDK.getBOAPI()
                .query(ModelBoFields.PLAN_BO, true)
                .addQuery(ModelBoFields.PLAN_ID + " =", planId)
                .detail();
        if (row == null) {
            throw new McpServiceException("PLAN_NOT_FOUND", "建模计划不存在: " + planId);
        }
        JSONObject summary = parseImpact(row.get(ModelBoFields.IMPACT_JSON));
        JSONObject stored = storedPlan(row);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("planId", planId);
        result.put("modelType", text(row.get(ModelBoFields.MODEL_TYPE)));
        result.put("modelId", text(row.get(ModelBoFields.MODEL_ID)));
        result.put("modelName", text(row.get(ModelBoFields.MODEL_NAME)));
        result.put("operation", text(row.get(ModelBoFields.OPERATION)));
        result.put("status", text(row.get(ModelBoFields.STATUS)));
        result.put("baseVersion", text(row.get(ModelBoFields.BASE_VERSION)));
        result.put("baseChecksum", text(row.get(ModelBoFields.BASE_CHECKSUM)));
        result.put("desiredChecksum", text(row.get(ModelBoFields.DESIRED_CHECKSUM)));
        result.put("requiresConfirmation",
                "1".equals(text(row.get(ModelBoFields.REQUIRES_CONFIRMATION))));
        result.put("confirmToken", text(row.get(ModelBoFields.CONFIRM_TOKEN)));
        result.put("changesStored", stored != null);
        result.put("changes", stored == null ? Compat.listOf() : stored.getJSONArray("changes"));
        if (stored != null && stored.getJSONObject("joint") != null) {
            result.put("joint", stored.getJSONObject("joint"));
        }
        result.put("changeCount", summary.get("changeCount"));
        result.put("changedPaths", summary.get("changedPaths"));
        result.put("warnings", split(text(row.get(ModelBoFields.WARNINGS))));
        result.put("errors", split(text(row.get(ModelBoFields.ERRORS))));
        return result;
    }

    /**
     * §3.1 Form/BO 联合计划：把 FORM 关联 BO 的基线/目标、带 modelType 的差异、
     * 引用关系和缓存回读要求放进同一个计划块。
     *
     * <p>BO 目标内容从表单最小入参派生：以基线 BO 为底按字段名 upsert，只增改不删除，
     * 避免把“没放在表单上的 BO 列”误报成删除。非 FORM 或解析不出 BO 时返回 null。
     */
    private JSONObject jointPlan(
            String modelType,
            ModelSnapshot base,
            Object desired,
            Object requested,
            List<ModelChange> formChanges) {
        if (!ModelBoFields.TYPE_FORM.equalsIgnoreCase(modelType) || requested == null) {
            return null;
        }
        JSONObject request = JSON.parseObject(JSON.toJSONString(requested));
        String boName = text(request.get("boName"));
        String boModelId = resolveBoModelId(boName);
        if (boModelId.isEmpty()) {
            boModelId = text(request.get("boModelId"));
        }
        if (boModelId.isEmpty() && boName.isEmpty()) {
            return null;
        }
        ModelSnapshot boBase = null;
        if (!boModelId.isEmpty()) {
            try {
                boBase = snapshots.discover(ModelBoFields.TYPE_BO, boModelId);
            } catch (McpServiceException e) {
                if (!"MODEL_NOT_FOUND".equals(e.errorCode())) {
                    throw e;
                }
            }
        }
        JSONObject boDesired = boDesiredContent(boBase, request);
        List<ModelChange> boChanges = diffService.diff(
                boBase == null ? null : boBase.content(), boDesired);

        JSONObject joint = new JSONObject(true);
        JSONArray baseSnapshots = new JSONArray();
        if (base != null) {
            baseSnapshots.add(snapshotRef(ModelBoFields.TYPE_FORM, base));
        }
        if (boBase != null) {
            baseSnapshots.add(snapshotRef(ModelBoFields.TYPE_BO, boBase));
        }
        joint.put("baseSnapshots", baseSnapshots);

        JSONArray desiredSnapshots = new JSONArray();
        if (desired != null) {
            desiredSnapshots.add(modelRef(ModelBoFields.TYPE_FORM, text(request.get("title"))));
        }
        JSONObject boRef = modelRef(ModelBoFields.TYPE_BO,
                firstNonEmptyText(boName, boModelId));
        boRef.put("modelId", boModelId);
        boRef.put("checksum", ModelSnapshotService.checksum(boDesired));
        if (boBase == null) {
            boRef.put("operation", ModelBoFields.OP_CREATE);
        }
        desiredSnapshots.add(boRef);
        joint.put("desiredSnapshots", desiredSnapshots);

        JSONArray tagged = new JSONArray();
        for (ModelChange change : formChanges) {
            tagged.add(taggedChange(ModelBoFields.TYPE_FORM, change));
        }
        for (ModelChange change : boChanges) {
            tagged.add(taggedChange(ModelBoFields.TYPE_BO, change));
        }
        joint.put("changes", tagged);

        JSONArray references = new JSONArray();
        JSONObject reference = new JSONObject(true);
        reference.put("from", modelRef(ModelBoFields.TYPE_FORM, text(request.get("title"))));
        reference.put("to", modelRef(ModelBoFields.TYPE_BO, firstNonEmptyText(boName, boModelId)));
        reference.put("path", "formConfig.boDefId");
        reference.put("jointSaveRequired", true);
        reference.put("deleteImpact", "删除表单不会自动删除绑定 BO，需要单独生成 BO 删除计划");
        references.add(reference);
        joint.put("references", references);

        JSONObject impact = new JSONObject(true);
        impact.put("cacheRefreshRequired", true);
        impact.put("boStructureChange", !boChanges.isEmpty());
        impact.put("boOperation", boBase == null ? ModelBoFields.OP_CREATE : ModelBoFields.OP_UPDATE);
        joint.put("impact", impact);
        return joint;
    }

    private JSONObject taggedChange(String modelType, ModelChange change) {
        JSONObject item = new JSONObject(true);
        item.put("modelType", modelType);
        item.put("path", change.path());
        item.put("operation", change.operation());
        if (change.from() != null) {
            item.put("from", change.from());
        }
        if (change.to() != null) {
            item.put("to", change.to());
        }
        return item;
    }

    /** FORM 字段级差异：按字段名对齐基线与目标。 */
    private List<ModelChange> formFieldChanges(ModelSnapshot base, Object requested) {
        JSONObject request = requested == null
                ? new JSONObject(true) : JSON.parseObject(JSON.toJSONString(requested));
        // 表单业务字段与绑定 BO 的字段一致（§3 表单即 BO 建模）；用 BO 基线取字段名/标签，
        // 不依赖 FORM 派生快照的 layout（该快照的 layout 在计划链路里不可靠）。
        Map<String, String> baseLabels = new LinkedHashMap<>();
        String boId = resolveBoModelId(text(request.get("boName")));
        if (boId.isEmpty()) {
            boId = text(request.get("boModelId"));
        }
        if (!boId.isEmpty()) {
            try {
                baseLabels = formBaseLabels(snapshots.discover(ModelBoFields.TYPE_BO, boId));
            } catch (McpServiceException ignored) {
                // 读不到 BO 基线时按全部新增处理
            }
        }
        return diffFormFields(baseLabels, request);
    }

    /** 从 BO 快照提取「字段名 → 字段标题」，作为表单字段差异的基线。 */
    static Map<String, String> formBaseLabels(ModelSnapshot bo) {
        Map<String, String> labels = new LinkedHashMap<>();
        if (bo == null || !(bo.content() instanceof JSONObject)) {
            return labels;
        }
        JSONObject content = (JSONObject) bo.content();
        JSONArray items = content.getJSONArray("items");
        if (items == null) {
            return labels;
        }
        for (Object element : items) {
            if ((element) instanceof JSONObject) {
            JSONObject item = (JSONObject) (element);
                labels.put(upperName(text(item.get("name"))), text(item.get("title")));
            }
        }
        return labels;
    }

    /** 纯函数：按字段名比较基线标签与目标字段，产出 add/remove/replace。 */
    static List<ModelChange> diffFormFields(Map<String, String> baseLabels, JSONObject request) {
        List<ModelChange> out = new ArrayList<>();
        Map<String, String> base = baseLabels == null ? Compat.mapOf() : baseLabels;
        Set<String> desired = new LinkedHashSet<>();
        JSONArray fields = request == null ? null : request.getJSONArray("fields");
        if (fields != null) {
            for (Object element : fields) {
                if (!((element) instanceof JSONObject)) { continue; }
            JSONObject field = (JSONObject) (element);
                String name = upperName(text(field.get("name")));
                if (name.isEmpty()) {
                    continue;
                }
                desired.add(name);
                String title = text(field.get("title"));
                if (!base.containsKey(name)) {
                    JSONObject to = new JSONObject(true);
                    to.put("name", name);
                    if (!title.isEmpty()) {
                        to.put("title", title);
                    }
                    out.add(new ModelChange(
                            "items[" + name + "]", ModelChange.OP_ADD, null, to, null));
                } else if (!title.isEmpty()) {
                    String old = base.get(name);
                    if (!title.equals(old)) {
                        out.add(new ModelChange(
                                "items[" + name + "].title",
                                ModelChange.OP_REPLACE, old, title, null));
                    }
                }
            }
        }
        for (String name : base.keySet()) {
            if (!desired.contains(name)) {
                out.add(new ModelChange(
                        "items[" + name + "]", ModelChange.OP_REMOVE, base.get(name), null, null));
            }
        }
        return out;
    }

    /** 以基线 BO 为底，按表单字段名 upsert 出 BO 目标内容（只增改，不删除）。 */
    private JSONObject boDesiredContent(ModelSnapshot boBase, JSONObject request) {
        return boDesiredContentOf(boBase == null ? null : boBase.content(), request);
    }

    /** 纯函数：给定基线 BO 内容，按最小入参字段 upsert 出目标内容。 */
    static JSONObject boDesiredContentOf(Object boContent, JSONObject request) {
        JSONObject desired = !(boContent instanceof JSONObject)
                ? new JSONObject(true)
                : JSON.parseObject(JSON.toJSONString(boContent));
        desired.putIfAbsent("name", text(request.get("boName")));
        desired.putIfAbsent("title", firstNonEmptyText(
                text(request.get("boTitle")), text(request.get("title"))));
        JSONArray items = desired.getJSONArray("items");
        if (items == null) {
            items = new JSONArray();
            desired.put("items", items);
        }
        Map<String, JSONObject> byName = new LinkedHashMap<>();
        for (Object element : items) {
            if ((element) instanceof JSONObject) {
            JSONObject item = (JSONObject) (element);
                byName.put(upperName(text(item.get("name"))), item);
            }
        }
        JSONArray fields = request.getJSONArray("fields");
        if (fields != null) {
            for (Object element : fields) {
                if (!((element) instanceof JSONObject)) { continue; }
            JSONObject field = (JSONObject) (element);
                String name = upperName(text(field.get("name")));
                if (name.isEmpty()) {
                    continue;
                }
                JSONObject item = byName.get(name);
                if (item == null) {
                    item = new JSONObject(true);
                    item.put("name", name);
                    items.add(item);
                    byName.put(name, item);
                }
                item.put("title", firstNonEmptyText(
                        text(field.get("title")), text(item.get("title")), name));
                String type = firstNonEmptyText(
                        upperName(text(field.get("type"))),
                        upperName(text(field.get("columnType"))),
                        boTypeOf(text(field.get("component"))),
                        text(item.get("columnType")),
                        "TEXT");
                item.put("columnType", type);
                item.put("length", firstNonEmptyText(
                        text(field.get("length")), text(item.get("length")), defaultBoLength(type)));
            }
        }
        return desired;
    }

    private JSONObject snapshotRef(String modelType, ModelSnapshot snapshot) {
        JSONObject item = new JSONObject(true);
        item.put("modelType", modelType);
        item.put("modelId", snapshot.modelId());
        item.put("version", snapshot.version());
        item.put("checksum", snapshot.checksum());
        return item;
    }

    private JSONObject modelRef(String modelType, String name) {
        JSONObject item = new JSONObject(true);
        item.put("modelType", modelType);
        if (name != null && !name.isEmpty()) {
            item.put("name", name);
        }
        return item;
    }

    private static String boTypeOf(String component) {
        String value = component == null ? "" : component.trim();
        if (value.equalsIgnoreCase("Number") || value.equalsIgnoreCase("Money")) {
            return "NUMBER";
        }
        if (value.equalsIgnoreCase("Date") || value.equalsIgnoreCase("DateTime")) {
            return "DATE";
        }
        if (value.equalsIgnoreCase("BigText") || value.equalsIgnoreCase("HTMLEditor")) {
            return "BIGTEXT";
        }
        return "";
    }

    private static String defaultBoLength(String type) {
        if ("NUMBER".equals(type)) {
            return "128";
        }
        if ("DATE".equals(type)) {
            return "";
        }
        if ("BIGTEXT".equals(type)) {
            return "40000";
        }
        return "64";
    }

    private static String upperName(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String firstNonEmptyText(String... values) {
        for (String value : values) {
            if (value != null && !value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    private ProcessInstance createMaintenanceInstance(UserContext user, String modelName) {
        try {
            return SDK.getProcessAPI().createBOProcessInstance(
                    MAINTENANCE_PROCESS_DEF_ID, user.getUID(), "MCP建模计划 " + modelName);
        } catch (AWSAPIException e) {
            throw new McpServiceException(
                    "MAINTENANCE_INSTANCE_FAILED",
                    "无法创建建模计划维护实例: " + e.getMessage(),
                    e);
        }
    }

    static JSONObject storedPlan(BO row) {
        String raw = unwrapBigText(text(row.get(ModelBoFields.CHANGES_JSON)));
        if (raw.isEmpty()) {
            return null;
        }
        try {
            return JSON.parseObject(raw);
        } catch (RuntimeException e) {
            return null;
        }
    }

    /**
     * 宽松解析 JSON 对象字符串，失败返回 {@code null}。
     *
     * <p>用于 {@code processProperties}、流程 {@code define} 这类「字符串里嵌 JSON」
     * 的字段——它们不能用一次性强类型反序列化。
     */
    static JSONObject parseObject(String raw) {
        if (raw == null || Compat.isBlank(raw)) {
            return null;
        }
        try {
            return JSON.parseObject(raw);
        } catch (RuntimeException e) {
            return null;
        }
    }

    private Object storedDesired(BO row) {
        JSONObject stored = storedPlan(row);
        return stored == null ? null : stored.get("desired");
    }

    // ------------------------------------------------------------ 校验

    /**
     * plan 阶段的分类校验：{@code categoryName} 不能缺。
     *
     * <p>与 {@code ModelApplyService.requireCategoryName} 同一条规则，
     * 这里是<b>提前拦</b>（plan 就失败），那边是<b>最后兜底</b>（apply 再拦一次）。
     * 两处都保留是有意的：plan 可以跳过直接 apply，不能只依赖其中一处。
     *
     * <p>UPDATE 时若目标内容没带分类，但基线模型有，则视为合法（保留原分类）。
     */
    private void validateCategoryName(
            String operation,
            String modelType,
            Object desired,
            ModelSnapshot current,
            List<String> errors) {
        if (!(desired instanceof Map<?, ?>)) {
            return;
        }
        String categoryName = categoryNameOf((Map<?, ?>) desired);
        if (!categoryName.isEmpty()) {
            return;
        }
        // UPDATE 且基线有分类：合法，沿用它
        if (!ModelBoFields.OP_CREATE.equals(operation) && !categoryNameOfSnapshot(current).isEmpty()) {
            return;
        }
        String type = modelType == null ? "" : modelType.toUpperCase(Locale.ROOT);
        errors.add("MISSING_CATEGORY_NAME: 新建 " + type
                + " 必须显式指定 categoryName（分类名）。"
                + "分类决定模型在分类树中的归属，平台不支持事后单独改分类，"
                + "只能删除重建，因此不能替调用方猜默认值。"
                + "请在 desiredContent 中加 \"categoryName\"，如 \"项目管理\"");
    }

    /** 从目标内容里取分类：PROCESS 在 processProperties 内，BO/FORM 在顶层。 */
    private String categoryNameOf(Map<?, ?> desired) {
        Object direct = desired.get("categoryName");
        String text = direct == null ? "" : String.valueOf(direct).trim();
        if (!text.isEmpty()) {
            return text;
        }
        Object props = desired.get("processProperties");
        if (props == null) {
            return "";
        }
        try {
            Object parsed = props instanceof Map<?, ?>
                    ? props : JSON.parseObject(String.valueOf(props));
            if (parsed instanceof Map<?, ?>) {
                Object c = ((Map<?, ?>) parsed).get("categoryName");
                return c == null ? "" : String.valueOf(c).trim();
            }
        } catch (RuntimeException ignored) {
            // processProperties 不是合法 JSON 时由其它校验负责报错
        }
        return "";
    }

    /** 从基线快照里取已有分类。 */
    private String categoryNameOfSnapshot(ModelSnapshot snapshot) {
        if (snapshot == null) {
            return "";
        }
        Object content = snapshot.content();
        if (content instanceof Map<?, ?>) {
            return categoryNameOf((Map<?, ?>) content);
        }
        try {
            Object parsed = JSON.parseObject(String.valueOf(content));
            if (parsed instanceof Map<?, ?>) {
                return categoryNameOf((Map<?, ?>) parsed);
            }
        } catch (RuntimeException ignored) {
            // 基线不可解析，交给其它校验
        }
        return "";
    }

    private void validateDesired(
            String modelType, Object desired, List<String> errors, List<String> warnings) {
        if (desired == null) {
            return;
        }
        String type = modelType == null ? "" : modelType.toUpperCase(Locale.ROOT);
        if (ModelBoFields.TYPE_PROCESS.equals(type)) {
            validateProcessDesired(desired, errors);
            return;
        }
        if (!(desired instanceof Map<?, ?>)) {
            errors.add("INVALID_MODEL_FORMAT: 目标内容必须是 JSON 对象");
            return;
        }
        Map<?, ?> root = (Map<?, ?>) desired;
        Object itemsValue = root.get("items");
        if (!(itemsValue instanceof List<?>)) {
            errors.add("INVALID_MODEL_FORMAT: 缺少 items 数组");
            return;
        }
        List<?> items = (List<?>) itemsValue;
        Set<String> identities = new LinkedHashSet<>();
        int index = 0;
        for (Object element : items) {
            if (!(element instanceof Map<?, ?>)) {
                errors.add("INVALID_MODEL_FORMAT: items[" + index + "] 不是对象");
                index++;
                continue;
            }
            Map<?, ?> item = (Map<?, ?>) element;
            String identity = ModelBoFields.TYPE_BO.equals(type)
                    ? text(item.get("name"))
                    : text(item.get("id"));
            if (identity.isEmpty()) {
                errors.add("INVALID_MODEL_FORMAT: items[" + index + "] 缺少标识字段");
            } else if (!identities.add(identity)) {
                errors.add("INVALID_MODEL_FORMAT: items[" + index + "] 标识重复: " + identity);
            }
            if (ModelBoFields.TYPE_BO.equals(type) && text(item.get("columnType")).isEmpty()) {
                errors.add("INVALID_MODEL_FORMAT: items[" + index + "] 缺少 columnType");
            }
            if (ModelBoFields.TYPE_FORM.equals(type)) {
                String boModelId = text(item.get("boModelId"));
                if (!boModelId.isEmpty() && !boExists(boModelId)) {
                    warnings.add("RELATED_MODEL_MISMATCH: 表单控件引用的 BO 不存在: " + boModelId);
                }
            }
            index++;
        }
    }

    private boolean boExists(String boModelId) {
        try {
            return com.actionsoft.bpms.bo.design.cache.BOCache.getInstance()
                    .getModel(boModelId) != null;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * 校验流程目标内容。
     *
     * <p>流程的写入表示是设计器 {@code define}（画布 JSON），不是 BPMN XML。
     * 判定要点：
     * <ul>
     *   <li>必须是 JSON 对象（或能被解析成对象的字符串）；</li>
     *   <li>必须含 {@code elements} 对象——画布元素集合，缺了无法渲染；</li>
     *   <li>{@code processProperties} 若存在，必须是可解析的 JSON 字符串。</li>
     * </ul>
     */
    private void validateProcessDesired(Object desired, List<String> errors) {
        // 最小入参（appId + title）走骨架生成，不要求出现 elements。
        if (desired instanceof Map<?, ?>
                && !((Map<?, ?>) desired).containsKey("elements")
                && !((Map<?, ?>) desired).containsKey("define")) {
            Map<?, ?> minimal = (Map<?, ?>) desired;
            String appId = text(minimal.get("appId"));
            String title = text(minimal.get("title"));
            if (title.isEmpty()) {
                title = text(minimal.get("name"));
            }
            if (appId.isEmpty()) {
                errors.add("INVALID_ARGUMENT: 流程最小入参缺少 appId");
            }
            if (title.isEmpty()) {
                errors.add("INVALID_ARGUMENT: 流程最小入参缺少 title");
            }
            return;
        }
        JSONObject define;
        if ((desired) instanceof JSONObject) {
            JSONObject object = (JSONObject) (desired);
            define = object;
        } else if (desired instanceof Map<?, ?>) {
            define = JSON.parseObject(JSON.toJSONString((Map<?, ?>) desired));
        } else if ((desired) instanceof String) {
            String text = (String) (desired);
            define = parseObject(text);
            if (define == null) {
                errors.add("INVALID_MODEL_FORMAT: 流程目标内容不是合法 JSON；"
                        + "流程应使用设计器 define（画布 JSON），不是 BPMN XML");
                return;
            }
        } else {
            errors.add("INVALID_MODEL_FORMAT: 流程目标内容必须是 JSON 对象");
            return;
        }

        // 入参可能是 {define:{...}} 包装形态，取内层再校验。
        if (!define.containsKey("elements") && define.get("define") instanceof JSONObject) {
            define = define.getJSONObject("define");
        }
        Object elements = define.get("elements");
        if (!(elements instanceof JSONObject)) {
            errors.add("INVALID_MODEL_FORMAT: 流程 define 缺少 elements 对象");
        } else if (((JSONObject) elements).isEmpty()) {
            errors.add("INVALID_MODEL_FORMAT: 流程 define 的 elements 为空");
        }

        Object props = define.get("processProperties");
        if (props != null) {
            String propsText = props instanceof String ? (String) props : JSON.toJSONString(props);
            if (parseObject(propsText) == null) {
                errors.add("INVALID_MODEL_FORMAT: processProperties 不是合法 JSON 字符串");
            }
        }
    }

    // ------------------------------------------------------------ 影响

    private JSONObject impact(String operation, List<ModelChange> changes) {
        boolean existingData = ModelBoFields.OP_DELETE.equals(operation);
        boolean runningInstances = false;
        for (ModelChange change : changes) {
            String path = change.path() == null ? "" : change.path();
            if (ModelChange.OP_REMOVE.equals(change.operation())) {
                existingData = true;
            }
            if (path.endsWith("columnType") || path.endsWith(".columnType")) {
                existingData = true;
            }
            if (path.endsWith("name") && ModelChange.OP_REPLACE.equals(change.operation())) {
                existingData = true;
                runningInstances = true;
            }
        }
        JSONObject impact = new JSONObject(true);
        impact.put("existingData", existingData);
        impact.put("runningInstances", runningInstances);
        impact.put("cacheRefreshRequired", true);
        return impact;
    }

    private boolean requiresConfirmation(String operation, List<ModelChange> changes) {
        if (ModelBoFields.OP_DELETE.equals(operation)) {
            return true;
        }
        for (ModelChange change : changes) {
            String path = change.path() == null ? "" : change.path();
            if (ModelChange.OP_REMOVE.equals(change.operation())) {
                return true;
            }
            if (path.endsWith("columnType") || path.endsWith("name")) {
                return true;
            }
        }
        return false;
    }

    private List<String> warnings(String modelType, List<ModelChange> changes) {
        List<String> warnings = new ArrayList<>();
        if (ModelBoFields.TYPE_FORM.equalsIgnoreCase(modelType)) {
            warnings.add("表单与 BO 是联合保存单元，BO 侧变更必须单独生成计划并先行校验");
        }
        if (changes.isEmpty()) {
            warnings.add("目标内容与当前基线一致，计划不包含任何变更");
        }
        return warnings;
    }

    // ------------------------------------------------------------ 工具

    private JSONObject parseImpact(Object raw) {
        String value = text(raw).trim();
        if (value.isEmpty()) {
            return new JSONObject(true);
        }
        try {
            return JSON.parseObject(value);
        } catch (RuntimeException e) {
            return new JSONObject(true);
        }
    }

    private JSONObject parseStored(Object raw, String planId) {
        String value = unwrapBigText(text(raw));
        if (value.isEmpty()) {
            throw new McpServiceException("INVALID_PLAN_CONTENT", "计划内容为空: " + planId);
        }
        try {
            return JSON.parseObject(value);
        } catch (RuntimeException e) {
            throw new McpServiceException(
                    "INVALID_PLAN_CONTENT",
                    "计划内容不是合法 JSON，可能被字段长度截断: " + planId,
                    e);
        }
    }

    private static String wrapBigText(String json) {
        return "<p>" + json + "</p>";
    }

    /**
     * 由 BO 实体名解析模型 id。表单最小入参只给 {@code boName}，展开时要换成
     * {@code boModelId} 才能与平台派生的模型形态对齐。
     */
    private static String resolveBoModelId(String boName) {
        if (boName == null || Compat.isBlank(boName)) {
            return "";
        }
        BOModel model = BOCache.getInstance().getModelByEntityName(boName.trim());
        return model == null ? "" : model.getId();
    }

    /**
     * 读取基线内容，读不到时返回 null，交由展开层按新建处理。
     *
     * @param sid 会话 ID；流程类需要它读 define
     */
    private Object baseContentOf(String modelType, String modelId, String sid) {
        try {
            return snapshots.discover(modelType, modelId, sid).content();
        } catch (McpServiceException e) {
            if ("MODEL_NOT_FOUND".equals(e.errorCode())) {
                return null;
            }
            throw e;
        }
    }

    static String unwrapBigText(String value) {
        if (value == null) {
            return "";
        }
        String trimmed = value.trim();
        if (trimmed.startsWith("<p>") && trimmed.endsWith("</p>")) {
            return trimmed.substring(3, trimmed.length() - 4);
        }
        return trimmed;
    }

    static List<String> split(String value) {
        List<String> result = new ArrayList<>();
        if (value == null || value.isEmpty()) {
            return result;
        }
        for (String item : value.split("；")) {
            if (!item.trim().isEmpty()) {
                result.add(item.trim());
            }
        }
        return result;
    }

    static String requiredText(Map<String, Object> payload, String key) {
        String value = optionalText(payload, key, null);
        if (value == null || value.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", key + " 不能为空");
        }
        return value;
    }

    static String optionalText(Map<String, Object> payload, String key, String fallback) {
        Object value = payload == null ? null : payload.get(key);
        if (value == null) {
            return fallback;
        }
        String text = String.valueOf(value).trim();
        return text.isEmpty() ? fallback : text;
    }

    /**
     * 把流程的最小入参合并进基线 define。
     *
     * <p>UPDATE 时客户端只传 {@code appId/title/categoryName} 这类顶层意图，
     * 没有 {@code elements}。直接拿它和基线做 diff，会把整个画布判成「删除」，
     * 既产生误导性的差异，也会触发不必要的确认。
     *
     * <p>合并规则：以基线 define 为底，覆盖 {@code page/...} 之外的可写键；
     * {@code processProperties} 单独合并（它是字符串里嵌 JSON）。
     */
    static Object mergeProcessDesired(Object baseContent, Map<?, ?> minimal) {
        JSONObject merged;
        if ((baseContent) instanceof JSONObject) {
            JSONObject object = (JSONObject) (baseContent);
            merged = JSON.parseObject(object.toJSONString());
        } else {
            merged = parseObject(baseContent == null ? "" : String.valueOf(baseContent));
            if (merged == null) {
                return null;
            }
        }
        String categoryName = text(minimal.get("categoryName"));
        String groupName = text(minimal.get("processGroupName"));
        String title = text(minimal.get("title"));
        if (title.isEmpty()) {
            title = text(minimal.get("name"));
        }
        if (!title.isEmpty()) {
            merged.put("processName", title);
        }
        if (!title.isEmpty() || !categoryName.isEmpty() || !groupName.isEmpty()) {
            JSONObject props = parseObject(text(merged.get("processProperties")));
            if (props == null) {
                props = new JSONObject(true);
            }
            if (!title.isEmpty()) {
                // 显示名存在 processProperties.defaultInstanceTitle 里，
                // 只改顶层 processName 不生效。
                props.put("defaultInstanceTitle", title);
            }
            if (!categoryName.isEmpty()) {
                props.put("categoryName", categoryName);
            }
            if (!groupName.isEmpty()) {
                props.put("processGroupName", groupName);
            }
            merged.put("processProperties", props.toJSONString());
        }
        return merged;
    }

    static void validateProcessTasks(UserContext user, Object requested) {
        // normalizeDesired returns LinkedHashMap and nested ArrayLists, including for Fastjson input.
        if (!(requested instanceof Map)) return;
        Map<?, ?> values = (Map<?, ?>)requested;
        if (!FlowControl63.configured(values) && !values.containsKey("tasks") && !values.containsKey("signalWait") && !values.containsKey("menuActions") && !values.containsKey("branchReturn") && !values.containsKey("returnAction") && !values.containsKey("fieldAccess") && !values.containsKey("listeners") && !values.containsKey("executionListeners")) return;
        JSONObject input = (JSONObject) JSON.toJSON(requested);
        ReturnAction63.validate(input);
        TaskListeners63.validate(user, input);
        FormPermissions63.validateTasks(input);
    }

    /**
     * 平台序列化响应时会把字符串里的引号转成 HTML 实体（{@code &quot;}），
     * 客户端把响应原样回传时仍是转义态。这里在接收边界反转义一次，
     * 保证与 {@link ModelSnapshotService} 从缓存读到的原始值可比。
     */
    static Object normalizeDesired(Object value) {
        if ((value) instanceof String) {
            String text = (String) (value);
            return unescapeHtml(text);
        }
        if (value instanceof Map<?, ?>) {
            Map<?, ?> map = (Map<?, ?>) value;
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), normalizeDesired(entry.getValue()));
            }
            return result;
        }
        if (value instanceof List<?>) {
            List<?> list = (List<?>) value;
            List<Object> result = new ArrayList<>(list.size());
            for (Object element : list) {
                result.add(normalizeDesired(element));
            }
            return result;
        }
        return value;
    }

    private static String unescapeHtml(String text) {
        return text
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
    }

    static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
