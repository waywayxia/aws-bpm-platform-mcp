package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.actionsoft.bpms.bpmn.engine.cache.ProcessDefCache;
import com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition;
import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOIndexModel;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.bo.design.model.BORelationModel;
import com.actionsoft.bpms.form.design.cache.FormCache;
import com.actionsoft.bpms.form.design.model.FormItemModel;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.config.ModelBoFields;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 读取平台模型并生成快照。
 *
 * <p>平台没有为 BO/Form 提供原生 XML 出口，因此这两类使用逐属性派生的 JSON。
 *
 * <p>流程取 {@code define}（设计器画布 JSON），而不是 BPMN XML——
 * 因为 {@code CONSOLE_M_PROCESS_DESIGNER_SAVE} 只接受 {@code define}，
 * 用 BPMN 做基准会导致 checksum 永远对不上。见 {@link #FORMAT_PROCESS_DEFINE}。
 *
 * <p>本类只读缓存与设计器命令，不修改任何模型对象。
 */
public final class ModelSnapshotService {

    /**
     * 流程快照格式：设计器画布 JSON（{@code define}）。
     *
     * <p>{@code define} 是 {@code CONSOLE_M_PROCESS_DESIGNER_SAVE} 接受的写入表示；
     * BPMN XML 是另一种表示，两者不能互相顶替。
     * 统一取 {@code define} 让 discover / checksum / plan / apply 的基准一致。
     */
    public static final String FORMAT_PROCESS_DEFINE = "define-json";

    /**
     * 历史格式标记，仅用于识别旧计划数据，不再产出快照。
     *
     * @deprecated 流程快照已改用 {@link #FORMAT_PROCESS_DEFINE}
     */
    @Deprecated
    public static final String FORMAT_BPMN = "bpmn-2.0";

    public static final String FORMAT_BO = "platform-bo-model-json";
    public static final String FORMAT_FORM = "platform-form-model-json";

    /** 读取流程 {@code define}。{@code operateType=edit} 表示以编辑态读取。 */
    private static final String CMD_PROCESS_READ_DEFINE =
            "CONSOLE_M_PROCESS_DESIGNER_DEFINE_DATA_JSON";

    private static final String DATETIME_PATTERN = "yyyy-MM-dd HH:mm:ss";

    /** 设计器命令走 HTTP，需要 sid；BO/FORM 走缓存不需要。 */
    private final PlatformCmdClient processCmd;

    public ModelSnapshotService() {
        this(new PlatformCmdClient());
    }

    public ModelSnapshotService(PlatformCmdClient processCmd) {
        this.processCmd = processCmd;
    }

    /** 构造命令参数表（保持插入顺序，便于排查日志）。 */
    private static Map<String, String> params(String... pairs) {
        Map<String, String> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    public List<Map<String, Object>> list(String modelType, String appId) {
        String type = normalizeType(modelType);
        if (ModelBoFields.TYPE_DW.equals(type)) {
            return DwModelService.list(text(appId));
        }
        List<Map<String, Object>> result = new ArrayList<>();
        if (ModelBoFields.TYPE_BO.equals(type)) {
            collectBo(result, appId);
        } else if (ModelBoFields.TYPE_FORM.equals(type)) {
            collectForm(result, appId);
        } else if (ModelBoFields.TYPE_PROCESS.equals(type)) {
            collectProcess(result, appId);
        } else {
            throw new McpServiceException(
                    "UNSUPPORTED_MODEL_TYPE", "不支持的模型类型: " + modelType);
        }
        result.sort(Comparator.comparing(item -> String.valueOf(item.get("name"))));
        return result;
    }

    public ModelSnapshot discover(String modelType, String modelId) {
        return discover(modelType, modelId, null);
    }

    /**
     * 读取快照。
     *
     * @param sid 会话 ID，读取流程 {@code define} 时需要（设计器命令走 HTTP）；
     *            非流程类型可传 {@code null}
     */
    public ModelSnapshot discover(String modelType, String modelId, String sid) {
        String type = normalizeType(modelType);
        if (blank(modelId)) {
            throw new McpServiceException("INVALID_ARGUMENT", "modelId 不能为空");
        }
        String id = modelId.trim();
        if (ModelBoFields.TYPE_BO.equals(type)) {
            return discoverBo(id);
        }
        if (ModelBoFields.TYPE_FORM.equals(type)) {
            return discoverForm(id);
        }
        if (ModelBoFields.TYPE_PROCESS.equals(type)) {
            return discoverProcess(id, sid);
        }
        if (ModelBoFields.TYPE_DW.equals(type)) {
            return DwModelService.discover(id);
        }
        throw new McpServiceException(
                "UNSUPPORTED_MODEL_TYPE", "不支持的模型类型: " + modelType);
    }

    // ---------------------------------------------------------------- BO

    private void collectBo(List<Map<String, Object>> result, String appId) {
        Map<String, Map<String, BOModel>> all = BOCache.getInstance().getList();
        if (all == null) {
            return;
        }
        for (Map.Entry<String, Map<String, BOModel>> entry : all.entrySet()) {
            if (!matchApp(appId, entry.getKey()) || entry.getValue() == null) {
                continue;
            }
            for (BOModel model : entry.getValue().values()) {
                if (model == null || model.isDeleted()) {
                    continue;
                }
                result.add(summary(
                        ModelBoFields.TYPE_BO,
                        model.getId(),
                        model.getName(),
                        model.getTitle(),
                        String.valueOf(readObjectProperty(model, "getDesignVersion", "")),
                        model.getUpdateTime(),
                        model.getAppId(),
                        model.getCategoryName()));
            }
        }
    }

    private ModelSnapshot discoverBo(String modelId) {
        BOModel model = BOCache.getInstance().getModel(modelId);
        if (model == null) {
            model = BOCache.getInstance().getModelByEntityName(modelId);
        }
        if (model == null || model.isDeleted()) {
            throw new McpServiceException("MODEL_NOT_FOUND", "BO 模型不存在: " + modelId);
        }
        JSONObject content = boContent(model);
        return new ModelSnapshot(
                ModelBoFields.TYPE_BO,
                model.getId(),
                model.getName(),
                FORMAT_BO,
                versionOfInt(readObjectProperty(model, "getDesignVersion", ""), model.getUpdateTime()),
                checksum(content),
                content,
                Compat.listOf(),
                now());
    }

    private JSONObject boContent(BOModel model) {
        JSONObject root = new JSONObject(true);
        root.put("name", model.getName());
        root.put("title", model.getTitle());
        root.put("entityType", model.getEntityType());
        root.put("collection", model.isCollection());
        root.put("categoryName", model.getCategoryName());
        root.put("target", model.getTarget());
        root.put("viewSql", model.getViewSql());
        if ("VIEW".equalsIgnoreCase(model.getEntityType())) root.put("viewType", model.getViewType());
        root.put("designVersion", readObjectProperty(model, "getDesignVersion", ""));
        root.put("schemaVersion", readObjectProperty(model, "getSchemaVersion", ""));
        root.put("managed", model.isManaged());
        root.put("appId", model.getAppId());
        root.put("updateTime", text(model.getUpdateTime()));

        JSONArray items = new JSONArray();
        List<BOItemModel> boItems = model.getBoItems();
        if (boItems != null) {
            for (BOItemModel item : boItems) {
                if (item == null || item.isDeleted()) {
                    continue;
                }
                JSONObject node = new JSONObject(true);
                node.put("name", item.getName());
                node.put("title", item.getTitle());
                node.put("columnType", item.getColumnType());
                node.put("length", item.getLength());
                node.put("nullable", item.isNullable());
                node.put("defaultValue", item.getDefaultValue());
                node.put("componentId", item.getComponentId());
                node.put("componentSetting", item.getComponentSetting());
                node.put("persistenceType", item.getPersistenceType());
                node.put("display", item.isDisplay());
                // 6.3GA 的 BOItemModel 没有 isEncrypt()；用反射兼容（7.x 才有）。
                node.put("encrypt", readBooleanProperty(item, "isEncrypt", false));
                node.put("fileStorage", item.isFileStorage());
                node.put("validateType", item.getValidateType());
                node.put("validateRule", item.getValidateRule());
                node.put("validateTip", item.getValidateTip());
                node.put("tooltip", item.getTooltip());
                node.put("displayRule", item.getDisplayRule());
                node.put("calcFormula", item.getCalcFormula());
                // 6.3GA 的 BOItemModel 没有 getSemanticDescription()。
                node.put("semanticDescription", readStringProperty(item, "getSemanticDescription"));
                // 6.3GA 的 BOItemModel 没有 getDefaultValueConfig()。
                node.put("defaultValueConfig", readStringProperty(item, "getDefaultValueConfig"));
                items.add(node);
            }
        }
        root.put("items", items);

        JSONArray indexes = new JSONArray();
        List<BOIndexModel> boIndexes = model.getBoIndexes();
        if (boIndexes != null) {
            for (BOIndexModel index : boIndexes) {
                if (index == null) {
                    continue;
                }
                JSONObject node = new JSONObject(true);
                node.put("name", index.getName());
                node.put("type", index.getType());
                node.put("comment", readStringProperty(index, "getComment"));
                node.put("items", index.getBoItems());
                indexes.add(node);
            }
        }
        root.put("indexes", indexes);

        JSONArray relations = new JSONArray();
        List<BORelationModel> boRelations = model.getBoRelations();
        if (boRelations != null) {
            for (BORelationModel relation : boRelations) {
                if (relation == null) {
                    continue;
                }
                JSONObject node = new JSONObject(true);
                node.put("name", relation.getName());
                node.put("primaryTable", relation.getPtable());
                node.put("primaryKey", relation.getPkey());
                node.put("foreignTable", relation.getFtable());
                node.put("foreignKey", relation.getFkey());
                node.put("constraintType", relation.getConstraintType());
                node.put("updateAction", relation.getUpdateAction());
                node.put("deleteAction", relation.getDeleteAction());
                relations.add(node);
            }
        }
        root.put("relations", relations);
        return root;
    }

    // -------------------------------------------------------------- FORM

    private void collectForm(List<Map<String, Object>> result, String appId) {
        Map<String, Map<String, FormModel>> all = FormCache.getInstance().getList();
        if (all == null) {
            return;
        }
        for (Map.Entry<String, Map<String, FormModel>> entry : all.entrySet()) {
            if (!matchApp(appId, entry.getKey()) || entry.getValue() == null) {
                continue;
            }
            for (FormModel model : entry.getValue().values()) {
                if (model == null || model.isDeleted()) {
                    continue;
                }
                result.add(summary(
                        ModelBoFields.TYPE_FORM,
                        model.getId(),
                        model.getId(),
                        model.getTitle(),
                        String.valueOf(readObjectProperty(model, "getVersionNo", "")),
                        model.getUpdateTime(),
                        model.getAppId(),
                        model.getCategoryName()));
            }
        }
    }

    private ModelSnapshot discoverForm(String modelId) {
        FormModel model = FormCache.getInstance().getModel(modelId);
        if (model == null || model.isDeleted()) {
            throw new McpServiceException("MODEL_NOT_FOUND", "表单模型不存在: " + modelId);
        }
        JSONObject content = formContent(model);
        return new ModelSnapshot(
                ModelBoFields.TYPE_FORM,
                model.getId(),
                model.getTitle(),
                FORMAT_FORM,
                versionOfInt(readObjectProperty(model, "getVersionNo", ""), model.getUpdateTime()),
                checksum(content),
                content,
                relatedBos(model),
                now());
    }

    private JSONObject formContent(FormModel model) {
        JSONObject root = new JSONObject(true);
        root.put("title", model.getTitle());
        root.put("categoryName", model.getCategoryName());
        root.put("designVersion", readObjectProperty(model, "getDesignVersion", ""));
        root.put("versionNo", readObjectProperty(model, "getVersionNo", ""));
        root.put("url", model.getUrl());
        root.put("urlHeight", model.getUrlHeight());
        root.put("defaultLanguage", model.getDefaultLanguage());
        root.put("fieldShowMap", readObjectProperty(model, "getFieldShowMap", ""));
        root.put("jsEvent", readObjectProperty(model, "getJsEvent", ""));
        root.put("schemaVersion", readObjectProperty(model, "getSchemaVersion", ""));
        root.put("managed", model.isManaged());
        root.put("appId", model.getAppId());
        root.put("updateTime", text(model.getUpdateTime()));

        JSONArray items = new JSONArray();
        List<FormItemModel> formItems = model.getFormItems();
        if (formItems != null) {
            for (FormItemModel item : formItems) {
                if (item == null) {
                    continue;
                }
                JSONObject node = new JSONObject(true);
                node.put("id", item.getId());
                node.put("title", item.getTitle());
                // 6.3GA 的 FormItemModel 没有 getFieldLabel()；退回 title。
                node.put("fieldLabel", readStringProperty(item, "getFieldLabel", item.getTitle()));
                node.put("boModelId", item.getBoModelId());
                // 6.3GA 的 FormItemModel 没有 getBoFrom()。
                node.put("boFrom", readStringProperty(item, "getBoFrom"));
                // 6.3GA 的 FormItemModel 没有 getParentItemId()。
                node.put("parentItemId", readStringProperty(item, "getParentItemId"));
                node.put("grid", item.isGrid());
                node.put("gridSetting", item.getGridSetting());
                node.put("gridControl", item.getGridControl());
                node.put("layout", readStringProperty(item, "getLayout"));
                node.put("layoutMobile", readStringProperty(item, "getLayoutMobile"));
                node.put("verticalLayout", item.getVerticalLayout());
                node.put("config", readStringProperty(item, "getConfig"));
                node.put("jsEvent", readStringProperty(item, "getJsEvent"));
                node.put("validate", item.getValidate());
                node.put("formatValidate", item.getFormatValidate());
                node.put("conditionControl", item.getConditionControl());
                node.put("ruleControl", item.getRuleControl());
                node.put("scheme", item.getScheme());
                node.put("theme", item.getTheme());
                node.put("pageLimit", item.getPageLimit());
                node.put("hiddenFields", item.getHiddenFields());
                node.put("hiddenAddBtn", item.getHiddenAddBtn());
                node.put("hiddenHead", item.isHiddenHead());
                node.put("templateFile", item.getTemplateFile());
                node.put("calcFormula", item.getCalcFormula());
                node.put("summaryControl", item.getSummaryControl());
                items.add(node);
            }
        }
        root.put("items", items);
        return root;
    }

    private List<Map<String, Object>> relatedBos(FormModel model) {
        Set<String> boIds = new LinkedHashSet<>();
        List<FormItemModel> formItems = model.getFormItems();
        if (formItems != null) {
            for (FormItemModel item : formItems) {
                if (item != null && !blank(item.getBoModelId())) {
                    boIds.add(item.getBoModelId().trim());
                }
            }
        }
        List<Map<String, Object>> related = new ArrayList<>();
        for (String boId : boIds) {
            BOModel bo = BOCache.getInstance().getModel(boId);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("modelType", ModelBoFields.TYPE_BO);
            item.put("modelId", boId);
            item.put("modelName", bo == null ? boId : bo.getName());
            item.put("available", bo != null && !bo.isDeleted());
            related.add(item);
        }
        return related;
    }

    // ----------------------------------------------------------- PROCESS

    private void collectProcess(List<Map<String, Object>> result, String appId) {
        Map<String, Map<String, ProcessDefinition>> all = ProcessDefCache.getInstance().getList();
        if (all == null) {
            return;
        }
        for (Map.Entry<String, Map<String, ProcessDefinition>> entry : all.entrySet()) {
            if (!matchApp(appId, entry.getKey()) || entry.getValue() == null) {
                continue;
            }
            for (ProcessDefinition model : entry.getValue().values()) {
                if (model == null) {
                    continue;
                }
                String displayName = processName(model);
                result.add(summary(
                        ModelBoFields.TYPE_PROCESS,
                        model.getId(),
                        displayName,
                        displayName,
                        String.valueOf(readObjectProperty(model, "getVersionNo", "")),
                        model.getUpdateTime(),
                        model.getAppId(),
                        null));
            }
        }
    }

    /**
     * 读取流程快照（{@code define} 画布 JSON）。
     *
     * <p>不用 {@code RepositoryAPI.getBPMN}：BPMN XML 与 {@code define} 不是同一表示，
     * 拿 BPMN 做基准会让 {@code SAVE} 前的 checksum 校验永远失败。
     *
     * @param sid 会话 ID；为空时无法调用设计器命令，直接报错
     */
    private ModelSnapshot discoverProcess(String modelId, String sid) {
        ProcessDefinition model = ProcessDefCache.getInstance().getModel(modelId);
        if (model == null) {
            // 平台在流程不存在时抛 AWSObjectNotFindException（不是返回 null），
            // 这里统一翻译成 MODEL_NOT_FOUND，让 CREATE 计划能正确判定「基线不存在」。
            try {
                model = SDK.getRepositoryAPI().getProcessDefinition(modelId);
            } catch (RuntimeException e) {
                throw new McpServiceException("MODEL_NOT_FOUND", "流程模型不存在: " + modelId, e);
            }
        }
        if (model == null) {
            throw new McpServiceException("MODEL_NOT_FOUND", "流程模型不存在: " + modelId);
        }
        if (blank(sid)) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "读取流程 define 需要会话，sid 为空");
        }
        String appId = text(model.getAppId());
        if (appId.isEmpty()) {
            throw new McpServiceException(
                    "INVALID_MODEL_FORMAT", "流程缺少 appId，无法读取 define: " + modelId);
        }

        JSONObject data = processCmd.call(sid, CMD_PROCESS_READ_DEFINE, params(
                "appId", appId,
                "processDefId", model.getId(),
                "operateType", "edit"));
        // call() 已取出 data；define 通常就是 data 本身（含 page/elements/processProperties）。
        // 个别版本会再嵌一层 data，两种都兼容。
        JSONObject defineObject = data;
        Object nested = data.get("data");
        if (nested instanceof JSONObject && ((JSONObject) nested).containsKey("elements")) {
            defineObject = (JSONObject) nested;
        }
        String defineJson = defineObject.toJSONString();
        if (!defineObject.containsKey("elements")) {
            throw new McpServiceException(
                    "INVALID_MODEL_FORMAT", "流程 define 不含 elements: " + modelId);
        }
        // content 以 JSON 对象返回（schema 要求 object）。
        //
        // checksum 基于**剔除易变字段后**的规范化字符串：平台每次读取都会重新生成
        // 顶层 `uuid`（已实测：连续两次 discover，只有 uuid 不同，elements/page/
        // processProperties 全部稳定）。若把它计入摘要，基线校验会永远不一致。
        String stableJson = stableProcessJson(defineObject);
        return new ModelSnapshot(
                ModelBoFields.TYPE_PROCESS,
                model.getId(),
                processName(model),
                FORMAT_PROCESS_DEFINE,
                versionOfInt(readObjectProperty(model, "getVersionNo", ""), model.getUpdateTime()),
                checksum(stableJson),
                defineObject,
                Compat.listOf(),
                now());
    }

    /**
     * 生成用于摘要计算的稳定 JSON：剔除平台每次读取都会变化的字段。
     *
     * <p>当前已知的易变字段只有顶层 {@code uuid}——平台在读取时重新分配，
     * 它与模型内容无关。
     */
    private static String stableProcessJson(JSONObject define) {
        JSONObject copy = new JSONObject(true);
        for (Map.Entry<String, Object> entry : define.entrySet()) {
            if (VOLATILE_PROCESS_KEYS.contains(entry.getKey())) {
                continue;
            }
            copy.put(entry.getKey(), entry.getValue());
        }
        return copy.toJSONString();
    }

    /** 读取时会变化的 define 顶层键，不参与摘要。 */
    private static final Set<String> VOLATILE_PROCESS_KEYS = Compat.setOf("uuid");

    // ----------------------------------------------------------- helpers

    private Map<String, Object> summary(
            String modelType,
            String modelId,
            String name,
            String title,
            String version,
            Object updateTime,
            String appId,
            String categoryName) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("modelType", modelType);
        item.put("modelId", modelId);
        item.put("name", name);
        item.put("title", title);
        item.put("version", version);
        item.put("updateTime", text(updateTime));
        item.put("appId", appId);
        if (categoryName != null) {
            item.put("categoryName", categoryName);
        }
        return item;
    }

    private static String normalizeType(String modelType) {
        if (blank(modelType)) {
            throw new McpServiceException("INVALID_ARGUMENT", "modelType 不能为空");
        }
        String type = modelType.trim().toUpperCase(java.util.Locale.ROOT);
        if ("BO".equals(type) || "FORM".equals(type) || "PROCESS".equals(type) || "DW".equals(type)) {
            return type;
        }
        throw new McpServiceException(
                "UNSUPPORTED_MODEL_TYPE",
                "modelType 只支持 BO、FORM、PROCESS、DW，收到: " + modelType);
    }

    /**
     * 流程定义没有稳定的显示名。{@code getNameI18N()} 在本实例上返回空串，
     * 因此按 i18n 名称、描述、流程组名依次回退，最后用 ID 兜底。
     */
    private static String processName(ProcessDefinition model) {
        String[] candidates = {
                model.getNameI18N(),
                model.getDescription(),
                model.getProcessGroupName()
        };
        for (String candidate : candidates) {
            if (candidate != null && !candidate.trim().isEmpty() && !"null".equals(candidate)) {
                return candidate.trim();
            }
        }
        return model.getId();
    }

    private static boolean matchApp(String appId, String candidate) {
        return blank(appId) || appId.trim().equals(candidate);
    }

    private static String versionOf(int versionNo, Object updateTime) {
        return versionNo + "@" + text(updateTime);
    }

    private static String text(Object value) {
        if (value == null) {
            return "";
        }
        if ((value) instanceof Date) {
            Date date = (Date) (value);
            return new SimpleDateFormat(DATETIME_PATTERN).format(date);
        }
        return String.valueOf(value);
    }

    private static String now() {
        return new SimpleDateFormat(DATETIME_PATTERN).format(new Date());
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }

    /** 对任意 JSON 结构计算稳定摘要。 */
    public static String checksum(Object content) {
        if ((content) instanceof String) {
            String text = (String) (content);
            return sha256(text);
        }
        StringBuilder canonical = new StringBuilder();
        canonical(content, canonical);
        return sha256(canonical.toString());
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte b : bytes) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16));
                hex.append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new McpServiceException("INTERNAL_ERROR", "当前运行环境不支持 SHA-256", e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void canonical(Object value, StringBuilder out) {
        if (value == null) {
            out.append("null");
            return;
        }
        if (value instanceof Map<?, ?>) {
            Map<?, ?> map = (Map<?, ?>) value;
            List<String> keys = new ArrayList<>();
            for (Object key : map.keySet()) {
                keys.add(String.valueOf(key));
            }
            Collections.sort(keys);
            out.append('{');
            boolean first = true;
            for (String key : keys) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                out.append(JSONObject.toJSONString(key)).append(':');
                canonical(((Map<String, Object>) map).get(key), out);
            }
            out.append('}');
            return;
        }
        if (value instanceof Iterable<?>) {
            Iterable<?> iterable = (Iterable<?>) value;
            out.append('[');
            boolean first = true;
            for (Object element : iterable) {
                if (!first) {
                    out.append(',');
                }
                first = false;
                canonical(element, out);
            }
            out.append(']');
            return;
        }
        if (value instanceof Object[]) {
            Object[] array = (Object[]) value;
            out.append('[');
            for (int i = 0; i < array.length; i++) {
                if (i > 0) {
                    out.append(',');
                }
                canonical(array[i], out);
            }
            out.append(']');
            return;
        }
        if (value instanceof Number || value instanceof Boolean) {
            out.append(value);
            return;
        }
        out.append(JSONObject.toJSONString(String.valueOf(value)));
    }

    // ---- 6.3GA 兼容：6.3 的 BOItemModel/FormItemModel 缺少部分 7.x 才有的属性 ----

    /** 反射读一个无参 boolean getter；方法不存在时返回默认值。 */
    private static boolean readBooleanProperty(Object target, String method, boolean fallback) {
        Object value = invokeQuietly(target, method);
        if (value instanceof Boolean) {
            return ((Boolean) value).booleanValue();
        }
        return fallback;
    }

    /** 反射读一个无参 String getter；方法不存在时返回默认值。 */
    private static String readStringProperty(Object target, String method, String fallback) {
        Object value = invokeQuietly(target, method);
        return value == null ? fallback : String.valueOf(value);
    }

    /** 反射读一个无参 String getter；方法不存在时返回空串。 */
    private static String readStringProperty(Object target, String method) {
        return readStringProperty(target, method, "");
    }

    private static Object invokeQuietly(Object target, String method) {
        if (target == null) {
            return null;
        }
        try {
            java.lang.reflect.Method m = target.getClass().getMethod(method);
            m.setAccessible(true);
            return m.invoke(target);
        } catch (ReflectiveOperationException e) {
            return null;
        } catch (RuntimeException e) {
            return null;
        }
    }


    /** 反射读一个无参 getter，返回 Object；方法不存在时返回默认值。 */
    private static Object readObjectProperty(Object target, String method, Object fallback) {
        Object value = invokeQuietly(target, method);
        return value == null ? fallback : value;
    }


    /** 6.3GA 适配：设计版本号在 6.3 类型上不可静态解析，统一按 Object 处理。 */
    private static String versionOfInt(Object versionNo, Object updateTime) {
        return versionNo + "@" + text(updateTime);
    }

}
