package com.awspaas.user.apps.tools.mcpserver.service;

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
     * 一个仅存储的维护实例，再写 BO 数据。该流程不驱动任何业务活动。
     */
    private static final String MAINTENANCE_PROCESS_DEF_ID =
            com.awspaas.user.apps.tools.mcpserver.config.McpProcesses.MODEL_PLAN;

    private final ModelSnapshotService snapshots;
    private final ModelDiffService diffService;

    public ModelPlanService(ModelSnapshotService snapshots, ModelDiffService diffService) {
        this.snapshots = snapshots;
        this.diffService = diffService;
    }

    public Map<String, Object> createPlan(UserContext user, Map<String, Object> payload) {
        String modelType = requiredText(payload, "modelType");
        boolean dw=ModelBoFields.TYPE_DW.equalsIgnoreCase(modelType);
        if(dw)Dw7DesignService.requireAdmin(user);
        String modelId = dw ? optionalText(payload,"modelId",Dw7DesignService.id()) : requiredText(payload, "modelId");
        String operation = optionalText(payload, "operation", dw?ModelBoFields.OP_CREATE:ModelBoFields.OP_UPDATE)
                .toUpperCase(Locale.ROOT);
        if (!ModelBoFields.OP_CREATE.equals(operation)
                && !ModelBoFields.OP_UPDATE.equals(operation)
                && !ModelBoFields.OP_DELETE.equals(operation)) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "operation 只支持 CREATE、UPDATE、DELETE");
        }

        if(dw && ModelBoFields.OP_DELETE.equals(operation))throw new McpServiceException("APPLY_UNSUPPORTED_OPERATION","DW删除由原生控制台处理");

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
        List<String> expandedDefaults = List.of();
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
        JSONObject insertion=null;
        if (payload.get("desiredContent") instanceof Map<?,?> raw && (raw.containsKey("insertApproval") || raw.containsKey(TierUpdate7.KEY))) {
            ApprovalInsertion7.requireMode(modelType,operation,optionalText(payload,"mode",ModelBoFields.MODE_DRAFT));
            JSONObject request=(JSONObject)JSON.toJSON(requested);
            insertion=new JSONObject(true);
            JSONObject target;
            if (request.containsKey(TierUpdate7.KEY)) target=TierUpdate7.plan(user,modelId,(JSONObject)base.content(),request,insertion);
            else {
                ApprovalInsertion7.requireDraft(user,modelId,request);
                target=ApprovalInsertion7.plan((JSONObject)base.content(),modelId,request,insertion);
            }
            target.put("uuid",modelId);
            ProcessVersions7.checkMenuEncoding(target);
            desired=target;
        }
        if (ModelBoFields.TYPE_FORM.equalsIgnoreCase(modelType) && requested instanceof Map<?,?>) {
            JSONObject formRequest=JSON.parseObject(JSON.toJSONString(requested));
            AddressPicker7.validate(formRequest,ModelBoFields.OP_CREATE.equals(operation));
            FormScriptSupport.validateInput(formRequest);
            if(base!=null)FormEventPreflight.check(user,base.modelId(),base.content(),formRequest);
        }
        if (ModelBoFields.TYPE_PROCESS.equalsIgnoreCase(modelType)) {
            if(requested instanceof Map<?,?> processRequest && processRequest.containsKey("tasks"))ProcessFormPermissionSupport.prepare((JSONObject)JSON.toJSON(processRequest),user);
            desired = unwrapProcessDefine(desired);
        }

        if(dw) {
            desired=ModelBoFields.OP_CREATE.equals(operation)?DwModelService.plan(requested):Dw7DesignService.updatePlan(modelId,requested);
            if(ModelBoFields.OP_CREATE.equals(operation))DwModelService.assertAvailable((JSONObject)desired);
        }
        if (ModelBoFields.TYPE_BO.equalsIgnoreCase(modelType) && requested instanceof Map<?,?> m && m.containsKey("indexes")) {
            if (!"DRAFT".equalsIgnoreCase(optionalText(payload,"mode","DRAFT")) || (base!=null)=="CREATE".equals(operation))
                throw new McpServiceException("INVALID_ARGUMENT","索引需 DRAFT 且操作须与表是否存在一致");
            JSONObject target=BoIndexes7.target((JSONObject)JSON.toJSON(m),base==null?null:(JSONObject)base.content());
            BoIndexes7.authorize(user,target);
            desired=target;
        } else if (insertion==null && ModelBoFields.TYPE_BO.equalsIgnoreCase(modelType) && desired != null && BoViewService.isView(requested, base)) {
            if (!ModelBoFields.MODE_DRAFT.equalsIgnoreCase(optionalText(payload, "mode", ModelBoFields.MODE_DRAFT)))
                throw new McpServiceException("INVALID_ARGUMENT", "BO视图只支持mode=DRAFT，保存立即生效");
            desired = BoViewService.prepare(requested, base, ModelBoFields.OP_CREATE.equals(operation));
        } else if (desired != null && !dw && insertion==null) {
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
        if (desired != null && ModelBoFields.TYPE_FORM.equalsIgnoreCase(modelType) && base != null
                && desired instanceof Map<?, ?> desiredMap) {
            JSONObject seeded = JSON.parseObject(JSON.toJSONString(base.content()));
            for (Map.Entry<?, ?> entry : desiredMap.entrySet()) {
                seeded.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            // fieldLabel/grids/fieldGrids/fieldHasMap 是展开器的内部产物，不是模型的
            // 结构键；基线快照里没有它们，留着会在差异里产生纯噪音的 add。
            for (String helper : List.of("fieldLabel", "grids", "fieldGrids", "fieldHasMap")) {
                seeded.remove(helper);
            }
            desired = seeded;
        }
        // 流程同理：UPDATE 的最小入参只有 appId/title/categoryName，直接 diff 会把
        // 整个 elements 判成「删除」。以基线 define 为底覆盖，差异才反映真实意图。
        if (desired != null && ModelBoFields.TYPE_PROCESS.equalsIgnoreCase(modelType)
                && base != null && desired instanceof Map<?, ?> desiredMap
                && !desiredMap.containsKey("elements")
                && !desiredMap.containsKey("define")) {
            desired = mergeProcessDesired(base.content(), desiredMap);
        }

        // FORM 用字段级差异：按字段名对齐基线控件，输出可读的 add/remove/replace；
        // 通用 list diff 依赖控件 id，展开层重建 id 时会退化成索引比较。
        List<ModelChange> changes = ModelBoFields.TYPE_FORM.equalsIgnoreCase(modelType)
                ? formFieldChanges(base, requested)
                : diffService.diff(base == null ? null : base.content(), desired);
        boolean requiresConfirmation = requiresConfirmation(operation, changes);
        String planId = UUID.randomUUID().toString();
        String confirmToken = requiresConfirmation ? UUID.randomUUID().toString() : "";
        String modelName = base == null ? modelId : base.modelName();

        JSONObject summary = new JSONObject(true);
        summary.put("payloadVersion", PAYLOAD_VERSION);
        summary.put("changeCount", changes.size());
        summary.put("changedPaths", changes.stream()
                .map(ModelChange::path)
                .limit(MAX_STORED_PATHS)
                .toList());

        // §3.1：FORM 计划必须能看到关联 BO 的基线与目标，以及引用关系。
        JSONObject joint = jointPlan(modelType, base, desired, requested, changes);
        JSONObject stored = new JSONObject(true);
        stored.put("payloadVersion", PAYLOAD_VERSION);
        stored.put("operation", operation);
        stored.put("baseVersion", base == null ? "" : base.version());
        stored.put("baseChecksum", base == null ? "" : base.checksum());
        if (ModelBoFields.TYPE_FORM.equalsIgnoreCase(modelType) && ModelBoFields.OP_UPDATE.equals(operation)) {
            JSONObject request = (JSONObject) JSON.toJSON(requested);
            if (request.containsKey("fields")) {
                JSONObject content = (JSONObject) base.content();
                String main = "";
                for (Object raw : content.getJSONArray("items")) {
                    JSONObject item = (JSONObject)raw;
                    if (!item.getBooleanValue("grid")) {
                        if (!main.isEmpty()) throw new McpServiceException("AMBIGUOUS_FORM","主表绑定不唯一");
                        main = text(item.get("boModelId"));
                    }
                }
                FormBoGuard7.requireExisting(FormBoGuard7.snapshot(snapshots.discover("BO",main).content()),
                        FormBoGuard7.names(request.get("fields"),"name"));
            }
            stored.put("formBoChecksums", FormBoGuard7.dependencies(snapshots,base));
        }
        JSONObject related=null;
        if (BoImpactGuard7.applies(modelType,operation,requested,base)) {
            related=BoImpactGuard7.capture(user,base);
            stored.put("boDependencies",related);
        }
        stored.put("requested", requested);
        stored.put("desired", desired);
        stored.put("changes", changes.stream().map(ModelChange::toWireValue).toList());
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
                        "INVALID_ARGUMENT", "FORM/BO 没有 PUBLISH 状态，mode 只支持 DRAFT");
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
        List<String> planWarnings = warnings(modelType, changes);
        planWarnings.addAll(expandedDefaults);
        if (ModelBoFields.TYPE_BO.equalsIgnoreCase(modelType) && BoViewService.isView(desired, base))
            planWarnings.add("VIEW字段由SQL结果自动生成，保存后立即生效；更新须保留表单和报表引用的列名与类型");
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
        result.put("changes", changes.stream().map(ModelChange::toWireValue).toList());
        if (joint != null) {
            result.put("joint", joint);
        }
        JSONObject preview=impact(operation,changes);
        if (related!=null) preview.put("relatedModels",BoImpactGuard7.summary(related));
        result.put("impact", preview);
        result.put("warnings", planWarnings);
        result.put("requiresConfirmation", requiresConfirmation);
        result.put("confirmToken", confirmToken);
        result.put("applySupported", true);
        if(dw)result.put("resolvedContent",desired);
        if(insertion!=null)result.put("resolvedContent",insertion);
        return result;
    }

    public Map<String, Object> validatePlan(UserContext user, Map<String, Object> payload) {
        String planId = requiredText(payload, "planId");
        BO row = SDK.getBOAPI()
                .query(ModelBoFields.PLAN_BO, true)
                .addQuery(ModelBoFields.PLAN_ID + " =", planId)
                .detail();
        if (row == null) {
            throw new McpServiceException("PLAN_NOT_FOUND", "建模计划不存在: " + planId);
        }

        String modelType = text(row.get(ModelBoFields.MODEL_TYPE));
        String modelId = text(row.get(ModelBoFields.MODEL_ID));
        String operation = text(row.get(ModelBoFields.OPERATION));
        if(ModelBoFields.TYPE_DW.equals(modelType))Dw7DesignService.requireAdmin(user);
        String baseChecksum = text(row.get(ModelBoFields.BASE_CHECKSUM));
        String desiredChecksum = text(row.get(ModelBoFields.DESIRED_CHECKSUM));

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Object desired = ModelBoFields.OP_DELETE.equals(operation)
                ? null
                : normalizeDesired(payload.get("desiredContent"));
        if (!ModelBoFields.OP_DELETE.equals(operation) && desired == null) {
            desired = storedDesired(row);
        }
        if (ModelBoFields.TYPE_BO.equals(modelType) && payload.get("desiredContent")!=null
                && desired instanceof Map<?,?> m && m.containsKey("indexes") && storedPlan(row).getJSONObject("requested").containsKey("indexes")) {
            desired=BoIndexes7.target((JSONObject)JSON.toJSON(m),(JSONObject)baseContentOf(modelType,modelId,user.getSessionId()));
        } else if (desired != null && ModelInputExpander.isMinimal(desired)
                && !(ModelBoFields.TYPE_BO.equals(modelType) && BoViewService.isView(desired, null))) {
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

        if (ModelBoFields.STATUS_VALIDATED.equals(status) && "BO".equals(modelType) && "UPDATE".equals(operation)) {
            JSONObject saved=storedPlan(row);
            if(BoImpactGuard7.applies(modelType,operation,saved.get("requested"),current)) {
                try { BoImpactGuard7.requireSame(saved.getJSONObject("boDependencies"),BoImpactGuard7.capture(user,current)); }
                catch(McpServiceException ex) {
                    status=ModelBoFields.STATUS_STALE_BASELINE;
                    errors.add(ex.errorCode()+": 关联基线复核失败，请重新读取影响范围");
                }
            }
        }
        if (ModelBoFields.STATUS_VALIDATED.equals(status) && ModelBoFields.TYPE_FORM.equals(modelType)
                && ModelBoFields.OP_UPDATE.equals(operation)) {
            try {
                FormBoGuard7.verifyDependencies(storedPlan(row),FormBoGuard7.dependencies(snapshots,current));
            } catch (McpServiceException ex) {
                status=ModelBoFields.STATUS_STALE_BASELINE;
                errors.add("STALE_BASELINE: 请回读表单和关联 BO 后重新规划");
            }
        }
        if(ModelBoFields.STATUS_VALIDATED.equals(status) && ModelBoFields.TYPE_DW.equals(modelType)) {
            try {
                JSONObject stored=storedPlan(row);
                if(ModelBoFields.OP_CREATE.equals(operation))DwModelService.checked(stored,desiredChecksum);
                else if(!ModelSnapshotService.checksum(Dw7DesignService.updatePlan(modelId,stored.get("requested"))).equals(desiredChecksum))
                    throw new McpServiceException("STALE_BASELINE","数据视图来源或窗口配置已变化");
            } catch(McpServiceException e) {
                errors.add(e.errorCode()+": "+e.getMessage());status="STALE_BASELINE".equals(e.errorCode())?ModelBoFields.STATUS_STALE_BASELINE:ModelBoFields.STATUS_FAILED;
            }
        }
        if (ModelBoFields.STATUS_VALIDATED.equals(status) && desired != null) {
            if (ModelBoFields.TYPE_BO.equals(modelType) && BoViewService.isView(desired, current)
                    && payload.get("desiredContent") != null) {
                try { desired = BoViewService.prepare(desired, current, ModelBoFields.OP_CREATE.equals(operation)); }
                catch (McpServiceException e) { errors.add(e.errorCode() + ": " + e.getMessage()); }
            }
            if (ModelBoFields.TYPE_BO.equals(modelType)) {
                JSONObject spec=storedPlan(row).getJSONObject("requested");
                if (spec!=null && spec.containsKey("indexes")) {
                    try {
                        JSONObject target=BoIndexes7.target(spec,current==null?null:(JSONObject)current.content());
                        BoIndexes7.authorize(user,target);
                        if (current!=null) BoIndexes7.preflight(spec,(JSONObject)current.content());
                    } catch (McpServiceException e) { errors.add(e.errorCode()+": "+e.getMessage()); }
                }
            }
            validateDesired(modelType, desired, errors, warnings);
            if(ModelBoFields.TYPE_FORM.equals(modelType) && current!=null && !ModelBoFields.OP_DELETE.equals(operation)) {
                try { FormEventPreflight.check(user,current.modelId(),current.content(),storedPlan(row).getJSONObject("requested")); }
                catch(McpServiceException e) { errors.add(e.errorCode()+": "+e.getMessage()); }
            }
            if (ModelBoFields.TYPE_BO.equals(modelType) && BoViewService.isView(desired, current)) {
                try { BoViewService.checkSource((JSONObject) desired); }
                catch (McpServiceException e) { errors.add(e.errorCode() + ": " + e.getMessage()); }
            }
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

        List<ModelChange> changes = (desired == null && !ModelBoFields.OP_DELETE.equals(operation))
                ? List.of()
                : diffService.diff(current == null ? null : current.content(), desired);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("planId", planId);
        result.put("modelType", modelType);
        result.put("modelId", modelId);
        result.put("operation", operation);
        result.put("status", status);
        result.put("baseChecksum", baseChecksum);
        result.put("currentChecksum", currentChecksum);
        result.put("desiredChecksum", desiredChecksum);
        result.put("changes", changes.stream().map(ModelChange::toWireValue).toList());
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
        result.put("changes", stored == null ? List.of() : stored.getJSONArray("changes"));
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
        if (base == null && boBase != null && request.containsKey("fields")) {
            FormBoGuard7.protect(FormBoGuard7.snapshot(boBase.content()), FormBoGuard7.names(request.get("fields"), "name"));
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
        if (boId.isEmpty() && base != null) {
            JSONObject baseline = JSON.parseObject(JSON.toJSONString(base.content()));
            JSONArray items = baseline.getJSONArray("items");
            if (items != null && !items.isEmpty()) boId = items.getJSONObject(0).getString("boModelId");
        }
        if (!boId.isEmpty()) {
            try {
                baseLabels = formBaseLabels(snapshots.discover(ModelBoFields.TYPE_BO, boId));
            } catch (McpServiceException ignored) {
                // 读不到 BO 基线时按全部新增处理
            }
        }
        List<ModelChange> changes=new ArrayList<>(diffFormFields(baseLabels, request));
        if(base!=null)changes.removeIf(change->ModelChange.OP_REMOVE.equals(change.operation()));
        for(String key:List.of("layoutColumns","layoutRows","scripts","scriptPatch","rules","grids"))if(request.containsKey(key))
            changes.add(new ModelChange("formConfig."+key,ModelChange.OP_REPLACE,"保留基线，按本次明确配置修改",request.get(key),null));
        return changes;
    }

    /** 从 BO 快照提取「字段名 → 字段标题」，作为表单字段差异的基线。 */
    static Map<String, String> formBaseLabels(ModelSnapshot bo) {
        Map<String, String> labels = new LinkedHashMap<>();
        if (bo == null || !(bo.content() instanceof JSONObject content)) {
            return labels;
        }
        JSONArray items = content.getJSONArray("items");
        if (items == null) {
            return labels;
        }
        for (Object element : items) {
            if (element instanceof JSONObject item) {
                labels.put(upperName(text(item.get("name"))), text(item.get("title")));
            }
        }
        return labels;
    }

    /** 纯函数：按字段名比较基线标签与目标字段，产出 add/remove/replace。 */
    static List<ModelChange> diffFormFields(Map<String, String> baseLabels, JSONObject request) {
        List<ModelChange> out = new ArrayList<>();
        Map<String, String> base = baseLabels == null ? Map.of() : baseLabels;
        Set<String> desired = new LinkedHashSet<>();
        JSONArray fields = request == null ? null : request.getJSONArray("fields");
        if (fields != null) {
            for (Object element : fields) {
                if (!(element instanceof JSONObject field)) {
                    continue;
                }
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
        JSONObject desired = !(boContent instanceof JSONObject content)
                ? new JSONObject(true)
                : JSON.parseObject(JSON.toJSONString(content));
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
            if (element instanceof JSONObject item) {
                byName.put(upperName(text(item.get("name"))), item);
            }
        }
        JSONArray fields = request.getJSONArray("fields");
        if (fields != null) {
            for (Object element : fields) {
                if (!(element instanceof JSONObject field)) {
                    continue;
                }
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
        return switch (type) {
            case "NUMBER" -> "128";
            case "DATE" -> "";
            case "BIGTEXT" -> "40000";
            default -> "64";
        };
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
        if (raw == null || raw.isBlank()) {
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

    private void validateDesired(
            String modelType, Object desired, List<String> errors, List<String> warnings) {
        if (desired == null) {
            return;
        }
        String type = modelType == null ? "" : modelType.toUpperCase(Locale.ROOT);
        if(ModelBoFields.TYPE_DW.equals(type))return;
        if (ModelBoFields.TYPE_PROCESS.equals(type)) {
            validateProcessDesired(desired, errors);
            return;
        }
        if (!(desired instanceof Map<?, ?> root)) {
            errors.add("INVALID_MODEL_FORMAT: 目标内容必须是 JSON 对象");
            return;
        }
        Object itemsValue = root.get("items");
        if (!(itemsValue instanceof List<?> items)) {
            errors.add("INVALID_MODEL_FORMAT: 缺少 items 数组");
            return;
        }
        Set<String> identities = new LinkedHashSet<>();
        int index = 0;
        for (Object element : items) {
            if (!(element instanceof Map<?, ?> item)) {
                errors.add("INVALID_MODEL_FORMAT: items[" + index + "] 不是对象");
                index++;
                continue;
            }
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
        if (desired instanceof Map<?, ?> minimal
                && !minimal.containsKey("elements")
                && !minimal.containsKey("define")) {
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
        if (desired instanceof JSONObject object) {
            define = object;
        } else if (desired instanceof Map<?, ?> map) {
            define = JSON.parseObject(JSON.toJSONString(map));
        } else if (desired instanceof String text) {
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

        Object elements = define.get("elements");
        if (!(elements instanceof JSONObject elementsObject)) {
            errors.add("INVALID_MODEL_FORMAT: 流程 define 缺少 elements 对象");
        } else if (elementsObject.isEmpty()) {
            errors.add("INVALID_MODEL_FORMAT: 流程 define 的 elements 为空");
        }

        Object props = define.get("processProperties");
        if (props != null) {
            String propsText = props instanceof String s ? s : JSON.toJSONString(props);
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
        if (boName == null || boName.isBlank()) {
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
    static Object unwrapProcessDefine(Object value) {
        if (!(value instanceof Map<?,?> map) || !map.containsKey("define")) return value;
        Object define=map.get("define");
        if (!(define instanceof Map<?,?> body) || !(body.get("elements") instanceof Map<?,?>))
            throw new McpServiceException("INVALID_ARGUMENT","define须为包含elements的完整流程对象");
        return JSON.parseObject(JSON.toJSONString(define));
    }

    static Object mergeProcessDesired(Object baseContent, Map<?, ?> minimal) {
        JSONObject merged;
        if (baseContent instanceof JSONObject object) {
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

    /**
     * 平台序列化响应时会把字符串里的引号转成 HTML 实体（{@code &quot;}），
     * 客户端把响应原样回传时仍是转义态。这里在接收边界反转义一次，
     * 保证与 {@link ModelSnapshotService} 从缓存读到的原始值可比。
     */
    static Object normalizeDesired(Object value) {
        if (value instanceof String text) {
            return unescapeHtml(text);
        }
        if (value instanceof Map<?, ?> map) {
            Map<String, Object> result = new LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                result.put(String.valueOf(entry.getKey()), normalizeDesired(entry.getValue()));
            }
            return result;
        }
        if (value instanceof List<?> list) {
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
