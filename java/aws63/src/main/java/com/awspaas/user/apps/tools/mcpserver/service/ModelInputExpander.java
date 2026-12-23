package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * 把 MCP 的最小建模入参展开成平台派生的完整模型 JSON。
 *
 * <p>平台侧的建模载荷很重：表单一次保存要传约 30 个键、10KB 的 {@code define}，
 * BO 的 {@code data} 也是完整字段数组。这些不能直接暴露成工具入参。
 * 调用方只提供需求能表达的少数属性，其余按以下四层补齐：
 *
 * <ol>
 *   <li>用户显式值；</li>
 *   <li>基线克隆：同名字段/同一分类下已有模型；</li>
 *   <li>类型默认与平台常量；</li>
 *   <li>服务端生成：UUID、模板名、容器 id。</li>
 * </ol>
 *
 * <p>展开只发生在计划阶段。{@code model.discover} 仍返回平台的完整真实模型，
 * 不能把这里的默认值当成事实回读。
 */
public final class ModelInputExpander {

    /** 单行文本默认长度。 */
    public static final int DEFAULT_TEXT_LENGTH = 64;
    /** 数值默认长度。 */
    public static final int DEFAULT_NUMBER_LENGTH = 128;
    /** 大文本默认长度，与平台设计器一致。 */
    public static final int DEFAULT_BIGTEXT_LENGTH = 40000;
    /** 字段默认列宽。 */
    public static final int DEFAULT_COLUMN_WIDTH = 150;

    private static final Map<String, TypeDefaults> TYPES = new LinkedHashMap<>();

    static {
        TYPES.put("TEXT", new TypeDefaults("AWSUI.Text", DEFAULT_TEXT_LENGTH));
        TYPES.put("NUMBER", new TypeDefaults("AWSUI.Number", DEFAULT_NUMBER_LENGTH));
        TYPES.put("MONEY", new TypeDefaults("AWSUI.Number", DEFAULT_NUMBER_LENGTH));
        TYPES.put("DATE", new TypeDefaults("AWSUI.Date", 0));
        TYPES.put("BIGTEXT", new TypeDefaults("AWSUI.HTMLEditor", DEFAULT_BIGTEXT_LENGTH));
        TYPES.put("TEXTAREA", new TypeDefaults("AWSUI.Textarea", DEFAULT_TEXT_LENGTH));
    }

    private ModelInputExpander() {
    }

    /**
     * 判断目标内容是不是最小入参：带 {@code fields} 且没有 {@code items}。
     * 已经是完整模型形态的内容原样通过，避免二次展开。
     */
    public static boolean isMinimal(Object desired) {
        if ((desired) instanceof JSONObject) {
            JSONObject object = (JSONObject) (desired);
            return object.containsKey("fields") && !object.containsKey("items");
        }
        if (desired instanceof Map<?, ?>) {
            Map<?, ?> map = (Map<?, ?>) desired;
            return map.containsKey("fields") && !map.containsKey("items");
        }
        return false;
    }

    /**
     * 展开结果：完整模型 + 被补齐的默认项（写入计划的 warnings）。
     */
    public static final class Expansion {

        private final JSONObject model;
        private final List<String> defaults;

        public Expansion(JSONObject model, List<String> defaults) {
            this.model = model;
            this.defaults = Compat.copyOfList(defaults);
        }

        static Expansion of(JSONObject model, List<String> defaults) {
            return new Expansion(model, defaults);
        }

        public JSONObject model() {
            return model;
        }

        public List<String> defaults() {
            return defaults;
        }
    }

    /**
     * 按模型类型展开。非最小入参原样返回，不产生默认项。
     *
     * @param boModelIdResolver 由 BO 实体名解析模型 id，表单展开时用于绑定 {@code boModelId}
     */
    public static Expansion expand(
            String modelType,
            Object desired,
            Object baseContent,
            Function<String, String> boModelIdResolver) {
        return expand(modelType, desired, baseContent, boModelIdResolver, false);
    }

    /**
     * @param allowMissingBo CREATE 表单允许 boName 指向尚不存在的 BO：保存时会由平台建。
     */
    public static Expansion expand(
            String modelType,
            Object desired,
            Object baseContent,
            Function<String, String> boModelIdResolver,
            boolean allowMissingBo) {

        if (!isMinimal(desired)) {
            // 非最小入参原样透传。
            //
            // 注意要兼容 Map：normalizeDesired 产出的是 LinkedHashMap，不是 JSONObject。
            // 早期实现用 `instanceof JSONObject ? object : new JSONObject(true)`，
            // 对 Map 输入会退化成**空对象**，把 appId/title 等键全部丢掉——
            // 流程（PROCESS）计划正好走这条路径，导致 validate 阶段报「缺少 appId/title」。
            JSONObject passthrough;
            if ((desired) instanceof JSONObject) {
            JSONObject object = (JSONObject) (desired);
                passthrough = object;
            } else if (desired instanceof Map<?, ?>) {
                Map<?, ?> map = (Map<?, ?>) desired;
                passthrough = JSON.parseObject(JSON.toJSONString(map));
            } else {
                passthrough = new JSONObject(true);
            }
            return Expansion.of(passthrough, Compat.listOf());
        }
        JSONObject minimal = desired instanceof JSONObject
                ? (JSONObject) desired
                : JSON.parseObject(JSON.toJSONString(desired));
        JSONObject base = baseContent instanceof JSONObject ? (JSONObject) baseContent : null;
        String type = modelType == null ? "" : modelType.toUpperCase(Locale.ROOT);
        if ("BO".equals(type)) {
            return expandBo(minimal, base);
        }
        if ("FORM".equals(type)) {
            return expandForm(minimal, base, boModelIdResolver, allowMissingBo);
        }
        throw new McpServiceException(
                "INVALID_ARGUMENT", "最小入参只支持 BO 与 FORM，收到: " + modelType);
    }

    // ------------------------------------------------------------------ BO

    static Expansion expandBo(JSONObject minimal, JSONObject base) {
        List<String> defaults = new ArrayList<>();
        JSONObject root = base == null ? new JSONObject(true) : new JSONObject(new LinkedHashMap<>(base));
        if (base == null || minimal.containsKey("name")) {
            root.put("name", upper(text(minimal.get("name"))));
        }
        if (base == null || minimal.containsKey("title")) {
            root.put("title", text(minimal.get("title")));
        }
        copyIfPresent(minimal, root, "appId");
        copyIfPresent(minimal, root, "categoryName");
        copyIfPresent(minimal, root, "entityType");
        copyIfPresent(minimal, root, "collection");
        copyIfPresent(minimal, root, "target");
        copyIfPresent(minimal, root, "viewSql");

        Map<String, JSONObject> baseItems = indexByName(base);
        Map<String, JSONObject> fields = new LinkedHashMap<>(baseItems);
        Set<String> requested = new LinkedHashSet<>();
        JSONArray specs = BoDisplay63.prepare(minimal.getJSONArray("fields"), base, minimal.getString("appId"));
        for (Object element : array(specs)) {
            if (!((element) instanceof JSONObject)) { continue; }
            JSONObject field = (JSONObject) (element);
            String name = upper(text(field.get("name")));
            if (name.isEmpty() || !requested.add(name)) {
                throw new McpServiceException("INVALID_ARGUMENT", "BO 字段名缺失或重复: " + name);
            }
            String fieldType = upper(text(field.get("type")));
            if (fieldType.isEmpty()) {
                fieldType = upper(text(field.get("columnType")));
            }
            JSONObject baseItem = baseItems.get(name);
            if (fieldType.isEmpty() && baseItem != null) {
                // 基线里已有同名字段时，类型可以从基线继承，不要求调用方重复声明。
                fieldType = upper(text(baseItem.get("columnType")));
            }
            if (fieldType.isEmpty()) {
                throw new McpServiceException(
                        "INVALID_ARGUMENT", "BO 字段缺少 type: " + name);
            }
            fieldType = BoItemBuilder.canonicalType(fieldType);
            TypeDefaults typeDefaults = TYPES.getOrDefault(
                    fieldType, new TypeDefaults("AWSUI.Text", DEFAULT_TEXT_LENGTH));
            JSONObject item = baseItem == null ? new JSONObject(true) : new JSONObject(new LinkedHashMap<>(baseItem));
            boolean typeChanged = baseItem != null && !fieldType.equals(upper(text(baseItem.get("columnType"))));

            item.put("name", name);
            item.put("title", firstNonEmpty(text(field.get("title")), text(item.get("title")), name));
            item.put("columnType", fieldType);
            item.put("length", "DATE".equals(fieldType) ? "0" : firstNonEmpty(
                    text(field.get("length")),
                    baseItem == null || typeChanged ? "" : text(baseItem.get("length")),
                    String.valueOf(typeDefaults.length())));
            // 组件解析：显式 componentId > 类型变化时按新类型推断 > 基线
            //
            // 早期顺序是「显式 > 基线 > 类型默认」，UPDATE 改字段类型（如 TEXT→NUMBER）
            // 时基线有旧组件，会一直沿用旧组件，造成“类型是数字、控件还是文本框”。
            String explicitComponent = BoItemBuilder.canonicalComponent(fieldType, text(field.get("componentId")));
            String baseComponent = baseItem == null ? "" : text(baseItem.get("componentId"));
            item.put("componentId", firstNonEmpty(
                    explicitComponent,
                    typeChanged ? typeDefaults.componentId() : "",
                    baseComponent,
                    typeDefaults.componentId()));
            if (field.containsKey("choice") || field.containsKey("attachment") || field.containsKey("addressPicker")) item.put("componentSetting", field.getString("componentSetting"));
            item.putIfAbsent("componentSetting", componentSetting(text(item.get("title"))));
            item.put("nullable", bool(field.get("nullable"), baseItem == null
                    ? Boolean.TRUE : Boolean.valueOf(text(baseItem.get("nullable")))));
            item.put("display", bool(field.get("display"), baseItem == null || baseItem.getBooleanValue("display")));
            item.put("encrypt", bool(field.get("encrypt"), baseItem != null && baseItem.getBooleanValue("encrypt")));
            item.putIfAbsent("copy", Boolean.TRUE);
            item.putIfAbsent("columnWidth", DEFAULT_COLUMN_WIDTH);
            item.putIfAbsent("fileStorage", Boolean.FALSE);
            if (field.containsKey("defaultValue")) {
                item.put("defaultValue", text(field.get("defaultValue")));
            }
            item.putIfAbsent("defaultValue", "");
            item.putIfAbsent("persistenceType", "");
            item.putIfAbsent("validateType", "");
            item.putIfAbsent("validateRule", "");
            item.putIfAbsent("validateTip", "");
            item.putIfAbsent("tooltip", "");
            item.putIfAbsent("displayRule", "");
            item.putIfAbsent("calcFormula", "");
            item.putIfAbsent("semanticDescription", "");
            item.putIfAbsent("defaultValueConfig", "");
            if (baseItem == null) {
                defaults.add(name + ": 按 " + fieldType + " 类型补齐长度、组件与展示属性");
            }
            fields.put(name, item);
        }
        JSONArray items = new JSONArray();
        items.addAll(fields.values());
        root.put("items", items);
        return Expansion.of(root, defaults);
    }

    // ---------------------------------------------------------------- FORM

    static Expansion expandForm(
            JSONObject minimal, JSONObject base, Function<String, String> boModelIdResolver,
            boolean allowMissingBo) {

        List<String> defaults = new ArrayList<>();
        JSONObject root = new JSONObject(true);
        root.put("title", text(minimal.get("title")));
        copyIfPresent(minimal, root, "appId");
        copyIfPresent(minimal, root, "categoryName");

        String boName = text(minimal.get("boName"));
        String boModelId = firstNonEmpty(
                text(minimal.get("boModelId")),
                boName.isEmpty() || boModelIdResolver == null ? "" : boModelIdResolver.apply(boName),
                "");
        if (boName.isEmpty() && boModelId.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "表单缺少 boName 或 boModelId");
        }
        if (boModelId.isEmpty() && !allowMissingBo) {
            throw new McpServiceException("MODEL_NOT_FOUND", "BO 模型不存在: " + boName);
        }
        if (boModelId.isEmpty()) {
            defaults.add("新建 BO " + boName + "：表单保存时由平台创建");
        }

        JSONObject baseItem = firstItem(base);
        Map<String, JSONObject> baseItems = indexItemsByLabel(base);
        JSONArray items = new JSONArray();
        JSONArray layout = new JSONArray();
        JSONArray layoutMobile = new JSONArray();
        JSONObject fieldLabel = new JSONObject(true);

        for (Object element : array(minimal.get("fields"))) {
            if (!((element) instanceof JSONObject)) { continue; }
            JSONObject field = (JSONObject) (element);
            String name = upper(text(field.get("name")));
            if (name.isEmpty()) {
                throw new McpServiceException("INVALID_ARGUMENT", "表单字段缺少 name");
            }
            String componentId = componentId(text(field.get("component")), text(field.get("componentId")));
            String title = firstNonEmpty(text(field.get("title")), name);
            // UPDATE 时按字段名匹配基线控件，复用其 id，计划差异才能按 id 对齐。
            JSONObject retained = baseItems.get(name);
            String itemId = firstNonEmpty(
                    text(field.get("id")),
                    retained == null ? "" : text(retained.get("id")),
                    UUID.randomUUID().toString());

            JSONObject seed = retained != null ? retained : baseItem;
            JSONObject item = seed == null ? new JSONObject(true) : new JSONObject(seed);
            item.put("id", itemId);
            item.put("title", title);
            item.put("boModelId", boModelId);
            item.put("grid", Boolean.FALSE);
            item.putIfAbsent("gridSetting", "");
            item.putIfAbsent("gridControl", "");
            item.putIfAbsent("boFrom", "create");
            item.putIfAbsent("parentItemId", "");
            item.putIfAbsent("verticalLayout", Boolean.FALSE);
            item.putIfAbsent("config", "{}");
            item.putIfAbsent("jsEvent", "");
            item.putIfAbsent("validate", "");
            item.putIfAbsent("formatValidate", "");
            item.putIfAbsent("conditionControl", "");
            item.putIfAbsent("ruleControl", "");
            item.putIfAbsent("scheme", "{}");
            item.putIfAbsent("theme", "");
            item.putIfAbsent("pageLimit", 0);
            item.putIfAbsent("hiddenFields", "");
            item.putIfAbsent("hiddenAddBtn", Boolean.FALSE);
            item.putIfAbsent("hiddenHead", Boolean.FALSE);
            item.putIfAbsent("templateFile", "");
            item.putIfAbsent("calcFormula", "");
            item.putIfAbsent("summaryControl", "");

            JSONObject labels = new JSONObject(true);
            labels.put(name, title);
            item.put("fieldLabel", labels.toJSONString());

            String pcLayout = container(itemId, componentId, name);
            String mobileLayout = container(itemId, componentId, name);
            item.put("layout", "[" + pcLayout + "]");
            item.put("layoutMobile", "[" + mobileLayout + "]");
            layout.add(JSON.parseObject(pcLayout));
            layoutMobile.add(JSON.parseObject(mobileLayout));
            fieldLabel.put(name, title);

            defaults.add(name + ": 补齐控件 id、单列布局与 fieldLabel");
            items.add(item);
        }

        root.put("items", items);
        root.put("fieldLabel", fieldLabel.toJSONString());
        root.put("grids", new JSONArray());
        root.put("fieldGrids", new JSONObject(true));
        root.put("fieldHasMap", fieldHasMap(items));
        if (baseItem == null) {
            defaults.add("表单为新建：布局按单列生成，未复制基线主题");
        }
        return Expansion.of(root, defaults);
    }

    private static String container(String itemId, String componentId, String fieldName) {
        String containerId = UUID.randomUUID().toString();
        return "{\"id\":\"" + containerId + "\",\"totalPart\":1,\"children\":[{"
                + "\"componentId\":\"" + componentId + "\",\"numPart\":1,"
                + "\"uiStructure\":\"item\",\"id\":\"" + itemId + "\","
                + "\"fieldName\":\"" + fieldName + "\"}]}";
    }

    private static JSONObject fieldHasMap(JSONArray items) {
        JSONObject map = new JSONObject(true);
        for (Object element : items) {
            if ((element) instanceof JSONObject) {
            JSONObject item = (JSONObject) (element);
                JSONObject visible = new JSONObject(true);
                visible.put("pc", Boolean.TRUE);
                visible.put("m", Boolean.TRUE);
                map.put(text(item.get("id")), visible);
            }
        }
        return map;
    }

    // ---------------------------------------------------------------- 工具

    private static final class TypeDefaults {

        private final String componentId;
        private final int length;

        TypeDefaults(String componentId, int length) {
            this.componentId = componentId;
            this.length = length;
        }

        String componentId() {
            return componentId;
        }

        int length() {
            return length;
        }
    }

    private static String componentId(String component, String explicit) {
        if (!explicit.isEmpty()) {
            return explicit;
        }
        if (component.isEmpty()) {
            return "AWSUI.Text";
        }
        if (component.startsWith("AWSUI.")) {
            return component;
        }
        return "AWSUI." + component;
    }

    private static String componentSetting(String label) {
        JSONObject setting = new JSONObject(true);
        setting.put("label", label);
        JSONObject dataSource = new JSONObject(true);
        dataSource.put("type", "");
        setting.put("dataSource", dataSource);
        return setting.toJSONString();
    }

    private static JSONObject firstItem(JSONObject base) {
        if (base == null) {
            return null;
        }
        JSONArray items = base.getJSONArray("items");
        if (items == null || items.isEmpty()) {
            return null;
        }
        Object first = items.get(0);
        return first instanceof JSONObject ? (JSONObject) first : null;
    }

    /** 表单控件没有 name 键，字段名在 fieldLabel（文本 JSON）里；用它的键建立索引。 */
    private static Map<String, JSONObject> indexItemsByLabel(JSONObject base) {
        Map<String, JSONObject> result = new LinkedHashMap<>();
        if (base == null) {
            return result;
        }
        JSONArray items = base.getJSONArray("items");
        if (items == null) {
            return result;
        }
        for (Object element : items) {
            if (!((element) instanceof JSONObject)) { continue; }
            JSONObject item = (JSONObject) (element);
            String raw = text(item.get("fieldLabel"));
            if (!raw.isEmpty()) {
                try {
                    JSONObject labels = JSON.parseObject(raw);
                    for (String key : labels.keySet()) {
                        result.put(upper(key), item);
                    }
                    continue;
                } catch (RuntimeException ignored) {
                    // 不是 JSON 时按标题兜底
                }
            }
            result.putIfAbsent(upper(text(item.get("title"))), item);
        }
        return result;
    }

    private static Map<String, JSONObject> indexByName(JSONObject base) {
        Map<String, JSONObject> result = new LinkedHashMap<>();
        if (base == null) {
            return result;
        }
        JSONArray items = base.getJSONArray("items");
        if (items == null) {
            return result;
        }
        for (Object element : items) {
            if ((element) instanceof JSONObject) {
            JSONObject item = (JSONObject) (element);
                result.put(upper(text(item.get("name"))), item);
            }
        }
        return result;
    }

    private static JSONArray array(Object value) {
        if ((value) instanceof JSONArray) {
            JSONArray array = (JSONArray) (value);
            return array;
        }
        if (value instanceof List<?>) {
            List<?> list = (List<?>) value;
            JSONArray array = new JSONArray();
            array.addAll(list);
            return array;
        }
        return new JSONArray();
    }

    private static void copyIfPresent(JSONObject from, JSONObject to, String key) {
        if (from.containsKey(key)) {
            to.put(key, from.get(key));
        }
    }

    private static Boolean bool(Object explicit, Boolean fallback) {
        if ((explicit) instanceof Boolean) {
            Boolean value = (Boolean) (explicit);
            return value;
        }
        if (explicit != null) {
            String text = text(explicit).trim();
            if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
                return Boolean.FALSE;
            }
        }
        return fallback;
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    private static String upper(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
