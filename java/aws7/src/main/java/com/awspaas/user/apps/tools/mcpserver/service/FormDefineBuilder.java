package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 把 MCP 的最小表单入参展开成平台设计器的 {@code define}。
 *
 * <p>{@link ModelInputExpander} 面向只读计划，产出的是平台派生快照（{@code items}）；
 * 本类面向写入，产出的是 {@code CONSOLE_M_FORM_DESIGNER_SAVE} 需要的完整
 * {@code define}。两者不能互相替代：
 *
 * <ul>
 *   <li>计划要的是「平台现在是什么样」，所以用 {@code items} 比对；</li>
 *   <li>保存要的是「设计器如何渲染」，所以必须有 {@code formConfig}/{@code fields}/
 *       {@code layout}/{@code fieldHasMap}。</li>
 * </ul>
 *
 * <p>已在 7.1 GA 实测：{@code bo} 为空时，平台会按 {@code define} 里的
 * {@code boDefId}/{@code boDefName}/{@code boTitle}/{@code fields} 走
 * {@code BOService.createBOAndItem}，一次表单保存同时建 BO 和表单；{@code bo} 非空时
 * 只绑定已有 BO。实测结论见 {@code 01-建模/平台建模cmd清单.md} §6.5。
 *
 * <p>本类先生成写入候选。UPDATE 由 {@link FormUpdateSupport} 与目标表单的真实设计器
 * 基线合并，再在序列化之前设置 {@code isCreate=false}，保留未提字段、子表、布局及事件。
 */
public final class FormDefineBuilder {

    /** 平台自动补入的系统字段，顺序与设计器一致。 */
    public static final List<String> SYSTEM_FIELDS = List.of(
            "CREATEDATE", "CREATEUSER", "UPDATEDATE", "UPDATEUSER",
            "ISEND", "ORGID", "ID", "BINDID");

    private static final Set<String> SYSTEM_FIELD_SET = new LinkedHashSet<>(SYSTEM_FIELDS);

    private static final Map<String, TypeDefaults> COMPONENTS = new LinkedHashMap<>();

    static {
        COMPONENTS.put("text", new TypeDefaults("AWSUI.Text", "TEXT", "64"));
        COMPONENTS.put("string", new TypeDefaults("AWSUI.Text", "TEXT", "64"));
        COMPONENTS.put("number", new TypeDefaults("AWSUI.Number", "NUMBER", "128"));
        COMPONENTS.put("money", new TypeDefaults("AWSUI.Number", "NUMBER", "128"));
        COMPONENTS.put("integer", new TypeDefaults("AWSUI.Number", "NUMBER", "128"));
        COMPONENTS.put("date", new TypeDefaults("AWSUI.DateTime", "DATE", ""));
        COMPONENTS.put("datetime", new TypeDefaults("AWSUI.DateTime", "DATE", ""));
        COMPONENTS.put("bigtext", new TypeDefaults("AWSUI.HTMLEditor", "BIGTEXT", "40000"));
        COMPONENTS.put("textarea", new TypeDefaults("AWSUI.TextArea", "TEXT", "64"));
    }

    private FormDefineBuilder() {
    }

    /**
     * 展开结果。
     *
     * @param define   可直接提交给 {@code CONSOLE_M_FORM_DESIGNER_SAVE} 的 define
     * @param defaults 被补齐的默认项，供 plan 的 warnings 使用
     * @param boAction {@code CREATE}（同时建 BO）或 {@code BIND}（绑定已有 BO）
     * @param boDefId  本次使用的 BO 模型 id；新建时为新生成的 UUID
     */
    public record Built(JSONObject define, List<String> defaults, String boAction, String boDefId) {
    }

    /**
     * @param appId          应用 id
     * @param categoryName   表单分类
     * @param formId         表单 id；为空时生成新 UUID
     * @param minimal        最小入参：title/boName/boTitle/fields
     * @param baselineDefine 同分类基线表单的完整 define；为空时只使用类型默认
     * @param bo             已有 BO：id/name/title/items；为空表示同时新建 BO
     */
    public static Built build(
            String appId,
            String categoryName,
            String formId,
            JSONObject minimal,
            JSONObject baselineDefine,
            JSONObject bo) {
        return build(appId, categoryName, formId, minimal, baselineDefine, bo, null, null, null);
    }

    /**
     * @param gridSpec     子表规格：{title, boDefId, boDefName, boTitle, fields:[...]}
     * @param gridTemplate 模板表单的 grids[0]，用于克隆 gridSetting 等平台结构
     */
    public static Built build(
            String appId,
            String categoryName,
            String formId,
            JSONObject minimal,
            JSONObject baselineDefine,
            JSONObject bo,
            JSONObject gridSpec,
            JSONObject gridTemplate) {
        return build(appId, categoryName, formId, minimal, baselineDefine, bo,
                gridSpec, gridTemplate, null);
    }

    public static Built build(
            String appId,
            String categoryName,
            String formId,
            JSONObject minimal,
            JSONObject baselineDefine,
            JSONObject bo,
            JSONObject gridSpec,
            JSONObject gridTemplate,
            JSONObject fieldGridTemplates) {
        JSONArray specs = new JSONArray();
        if (gridSpec != null) {
            specs.add(gridSpec);
        }
        return buildMany(appId, categoryName, formId, minimal, baselineDefine, bo,
                specs, gridTemplate, fieldGridTemplates);
    }

    public static Built buildMany(
            String appId,
            String categoryName,
            String formId,
            JSONObject minimal,
            JSONObject baselineDefine,
            JSONObject bo,
            JSONArray gridSpecs,
            JSONObject gridTemplate,
            JSONObject fieldGridTemplates) {

        if (minimal == null) {
            throw new McpServiceException("INVALID_ARGUMENT", "表单最小入参不能为空");
        }
        String title = text(minimal.get("title"));
        if (title.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "表单缺少 title");
        }
        rejectSubforms(minimal);

        boolean newBo = bo == null || text(bo.get("id")).isEmpty();
        String boDefId = newBo ? UUID.randomUUID().toString() : text(bo.get("id"));
        String boName = newBo ? text(minimal.get("boName")) : text(bo.get("name"));
        if (boName.isEmpty()) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", newBo ? "新建 BO 时表单缺少 boName" : "已有 BO 缺少表名");
        }
        if (newBo && !boName.startsWith("BO_") && !boName.startsWith("VIEW_")) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT",
                    "新建 BO 的 boName 必须是完整表名（以 BO_ 或 VIEW_ 开头），避免平台再次加前缀: " + boName);
        }
        String boTitle = newBo
                ? firstNonEmpty(text(minimal.get("boTitle")), title, boName)
                : firstNonEmpty(text(bo.get("title")), boName);

        JSONObject baseFc = baselineDefine == null
                ? null : baselineDefine.getJSONObject("formConfig");
        Map<String, JSONObject> boItems = indexBoItems(bo);
        List<String> defaults = new ArrayList<>();

        JSONArray fields = new JSONArray();
        List<JSONObject> businessItems = new ArrayList<>();
        JSONObject fieldHasMap = new JSONObject(true);

        for (Object element : array(minimal.get("fields"))) {
            if (!(element instanceof JSONObject field)) {
                continue;
            }
            String name = upper(text(field.get("name")));
            if (name.isEmpty()) {
                throw new McpServiceException("INVALID_ARGUMENT", "表单字段缺少 name");
            }
            if (SYSTEM_FIELD_SET.contains(name)) {
                // 系统字段由平台补齐，调用方传入时忽略，避免被当成业务字段建列。
                continue;
            }
            JSONObject template = newBo ? null : findTemplate(baseFc, name, text(field.get("component")));
            JSONObject item = businessField(field, name, boDefId, boName, boItems.get(name), template);
            fields.add(item);
            businessItems.add(item);
            fieldHasMap.put(item.getString("id"), visible(true));
            if (text(field.get("title")).isEmpty()) {
                defaults.add(name + ": label 取 BO/基线/字段名");
            }
        }
        if (fields.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "表单至少需要一个业务字段");
        }

        if (!newBo) {
            appendSystemFields(fields, fieldHasMap, baseFc, boDefId, boName, defaults);
        } else {
            defaults.add("新建 BO " + boName + "：fields 只提交业务字段，系统字段由平台补齐");
        }

        int columns = layoutColumns(minimal);
        JSONArray layout = layoutOf(businessItems, columns);
        JSONArray layoutMobile = layoutOf(businessItems, 1);

        JSONArray grids = new JSONArray();
        JSONObject fieldGrids = new JSONObject(true);
        JSONObject gridHasMap = new JSONObject(true);
        List<String> extraBoDefIds = new ArrayList<>();
        for (Object element : array(gridSpecs)) {
            if (!(element instanceof JSONObject spec)) {
                continue;
            }
            JSONObject template = spec.getJSONObject("_gridTemplate") != null
                    ? spec.getJSONObject("_gridTemplate") : gridTemplate;
            JSONObject fgTemplates = spec.getJSONObject("_fieldGridTemplates") != null
                    ? spec.getJSONObject("_fieldGridTemplates") : fieldGridTemplates;
            JSONObject grid = buildGrid(spec, template, fgTemplates,
                    "", fieldGrids, extraBoDefIds, defaults);
            grids.add(grid);
            String gridId = grid.getString("id");
            addGridLayout(layout, gridId);
            addGridLayout(layoutMobile, gridId);
            gridHasMap.put(gridId, visible(true));
        }

        JSONObject formConfig = baseFc == null
                ? defaultFormConfig() : JSON.parseObject(JSON.toJSONString(baseFc));
        formConfig.put("id", formId == null || formId.isBlank() ? UUID.randomUUID().toString() : formId);
        formConfig.put("boDefId", boDefId);
        formConfig.put("boDefName", boName);
        formConfig.put("boTitle", boTitle);
        formConfig.put("formTitle", title);
        formConfig.put("containers", new JSONArray());
        formConfig.put("mainTableName", "");
        formConfig.put("subTableName", new JSONArray());
        formConfig.put("fieldDeleteSync", Boolean.TRUE);
        formConfig.put("fieldDeleteSyncType", "PC_TO_MOBILE");
        formConfig.put("fields", fields);
        formConfig.put("layout", layout);
        formConfig.put("layoutMobile", layoutMobile);
        formConfig.put("grids", grids);
        formConfig.put("fieldGrids", fieldGrids);
        formConfig.put("validate", new JSONObject(true));
        // 业务字段 id 是重新生成的，基线事件里的旧 id 会悬空，这里显式清空并提示。
        formConfig.put("event", event());
        JSONObject indexs = indexs(boDefId, "");
        for (Object element : array(gridSpecs)) {
            if (element instanceof JSONObject spec) {
                String childId = text(spec.get("boDefId"));
                if (!childId.isEmpty()) {
                    indexs.put(childId, new JSONArray());
                }
            }
        }
        for (String extraId : extraBoDefIds) {
            indexs.put(extraId, new JSONArray());
        }
        formConfig.put("indexs", indexs);
        if (baseFc != null) {
            JSONObject baseEvent = baseFc.getJSONObject("event");
            JSONObject baseValidate = baseFc.getJSONObject("validate");
            boolean hadEvent = baseEvent != null
                    && baseEvent.getJSONArray("data") != null
                    && !baseEvent.getJSONArray("data").isEmpty();
            boolean hadValidate = baseValidate != null && !baseValidate.isEmpty();
            if (hadEvent || hadValidate) {
                defaults.add("事件/校验规则未参与最小入参，已清空；如需保留请在设计器配置");
            }
        }

        JSONObject define = new JSONObject(true);
        define.put("formConfig", formConfig);
        define.put("qrCodeLink", "");
        define.put("fieldHasMap", fieldHasMap);
        define.put("gridHasMap", gridHasMap);
        define.put("renameFlat", new JSONObject(true));
        define.put("isCreate", Boolean.TRUE);
        define.put("formStyleExtension", new JSONArray());
        define.put("deleteField", new JSONObject(true));
        return new Built(define, List.copyOf(defaults), newBo ? "CREATE" : "BIND", boDefId);
    }

    private static void addGridLayout(JSONArray layout, String gridId) {
        JSONObject child = new JSONObject(true);
        child.put("componentId", "AWSUI.AjaxTable");
        child.put("numPart", 1);
        child.put("uiStructure", "grid");
        child.put("id", gridId);
        JSONArray children = new JSONArray();
        children.add(child);
        JSONObject container = new JSONObject(true);
        container.put("id", UUID.randomUUID().toString());
        container.put("totalPart", 1);
        container.put("children", children);
        layout.add(container);
    }

    /** 内置子表模板资源。用于平台里还没有任何带子表的表单时自举。 */
    private static final String BUILTIN_GRID_TEMPLATE = "grid-template.json";

    private static volatile JSONObject builtinGridTemplate;

    /**
     * 读取内置子表模板。
     *
     * <p>用途：新建子表必须克隆一个既有 grid 结构（{@code gridSetting} 有 32 个键，
     * 缺键会让平台 NPE）。若环境里还没有任何带子表的表单，就会陷入
     * 「建子表要先有模板、模板本身也要有子表」的死循环。
     *
     * <p>这里内置一份**结构与系统列**（剥离了原表单的 BO 引用），
     * 让首次建表可用。有真实模板时仍以真实模板优先。
     */
    static JSONObject builtinGridTemplate() {
        JSONObject cached = builtinGridTemplate;
        if (cached != null) {
            return JSON.parseObject(cached.toJSONString());
        }
        try (java.io.InputStream in = FormDefineBuilder.class
                .getClassLoader().getResourceAsStream(BUILTIN_GRID_TEMPLATE)) {
            if (in == null) {
                return null;
            }
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            builtinGridTemplate = JSON.parseObject(text);
            return JSON.parseObject(builtinGridTemplate.toJSONString());
        } catch (Exception e) {
            return null;
        }
    }

    private static JSONObject buildGrid(
            JSONObject spec,
            JSONObject template,
            JSONObject fieldGridTemplates,
            String parentFormItemId,
            JSONObject fieldGrids,
            List<String> extraBoDefIds,
            List<String> defaults) {
        JSONObject existing = spec.getJSONObject("_existingGrid");
        if (existing == null && template == null) {
            throw new McpServiceException(
                    "GRID_TEMPLATE_REQUIRED", "子表需要 gridTemplate（模板表单的 grids[0]）");
        }
        String boDefId = text(spec.get("boDefId"));
        String boDefName = text(spec.get("boDefName"));
        if (boDefId.isEmpty() || boDefName.isEmpty()) {
            throw new McpServiceException(
                    "INVALID_ARGUMENT", "子表缺少 boDefId/boDefName");
        }
        JSONObject base = existing != null ? existing : template;
        JSONObject grid = JSON.parseObject(JSON.toJSONString(base));
        // 子表 BO 的字段类型：用于推断每列的组件
        Map<String, JSONObject> subBoItems = indexBoItems(spec.getJSONObject("_boMetadata"));
        String gridId = existing != null && !text(existing.get("id")).isEmpty()
                ? text(existing.get("id"))
                : UUID.randomUUID().toString();
        grid.put("id", gridId);
        grid.put("parentFormItemId", parentFormItemId);
        grid.put("boDefId", boDefId);
        grid.put("boDefName", boDefName);
        grid.put("boTitle", firstNonEmpty(text(spec.get("boTitle")), boDefName));
        grid.put("entityType", "TABLE");
        if(grid.get("rules") instanceof JSONArray rules && rules.isEmpty())grid.put("rules",new JSONObject(true));
        else if(grid.get("rules")!=null && !(grid.get("rules") instanceof JSONObject))throw new McpServiceException("INVALID_ARGUMENT","子表rules必须为对象，不能传数组");
        if (spec.get("pageLimit") != null) {
            grid.put("pageLimit", spec.get("pageLimit"));
        }
        if (spec.get("pageModel") instanceof JSONObject pageModel) {
            grid.put("pageModel", pageModel);
        }
        if (spec.get("hiddenHead") != null) {
            grid.put("hiddenHead", spec.get("hiddenHead"));
        }
        if (spec.get("summaryControl") instanceof JSONArray summary) {
            grid.put("summaryControl", summary);
        }
        if (spec.get("gridSetting") instanceof JSONObject override) {
            JSONObject setting = grid.getJSONObject("gridSetting");
            if (setting == null) {
                setting = new JSONObject(true);
                grid.put("gridSetting", setting);
            }
            for (String key : override.keySet()) {
                setting.put(key, override.get(key));
            }
        }

        if (existing != null && !spec.containsKey("fields")) return grid;
        if (existing != null && (!(spec.get("fields") instanceof JSONArray entries) || entries.isEmpty()))
            throw new McpServiceException("UNSUPPORTED_FORM_CHANGE","子表列清单为空，请省略 fields 保留原列");

        JSONArray columns = new JSONArray();
        for (Object element : array(base.get("columnModel"))) {
            if (element instanceof JSONObject column
                    && Boolean.TRUE.equals(column.getBoolean("isSysField"))) {
                columns.add(JSON.parseObject(JSON.toJSONString(column)));
            }
        }
        JSONObject bizTemplate = firstBusinessColumn(base);
        if (bizTemplate == null) {
            bizTemplate = firstBusinessColumn(template);
        }
        if (bizTemplate == null) {
            throw new McpServiceException(
                    "GRID_TEMPLATE_REQUIRED", "子表没有业务列可克隆");
        }
        // 复用已有 grid 时按字段名保留列 id/boItemId，未列出的列即被移除。
        Map<String, JSONObject> existingColumns = new LinkedHashMap<>();
        for (Object element : array(base.get("columnModel"))) {
            if (element instanceof JSONObject column
                    && !Boolean.TRUE.equals(column.getBoolean("isSysField"))) {
                existingColumns.put(upper(text(column.get("fieldName"))), column);
            }
        }
        JSONArray policy = new JSONArray();
        Set<String> kept = new LinkedHashSet<>();
        for (Object element : array(spec.get("fields"))) {
            if (!(element instanceof JSONObject field)) {
                continue;
            }
            String name = upper(text(field.get("name")));
            if (name.isEmpty()) {
                throw new McpServiceException("INVALID_ARGUMENT", "子表字段缺少 name");
            }
            JSONObject existingColumn = existingColumns.get(name);
            if (kept.contains(name)) throw new McpServiceException("INVALID_ARGUMENT","子表重复列");
            String label = firstNonEmpty(text(field.get("title")),
                    existingColumn == null ? "" : text(existingColumn.get("label")), name);
            JSONObject column = JSON.parseObject(JSON.toJSONString(
                    existingColumn != null ? existingColumn : bizTemplate));
            column.remove("columnModel");
            column.put("fieldName", name);
            column.put("label", label);
            // 组件优先级：入参显式 component > 子表 BO 字段类型推断 > 模板列
            //
            // 早期只取入参 component，没给就整列沿用模板（都是 AWSUI.Text），
            // 于是数字/日期字段在子表里也变成单行文本。这里补上按 BO 类型推断。
            String declaredComponent = componentIdOf(text(field.get("component")));
            JSONObject childBoItem = subBoItems.get(name);
            TypeDefaults inferred = childBoItem == null
                    ? null : typeDefaults(field, childBoItem, null);
            String componentId = firstNonEmpty(
                    declaredComponent,
                    existingColumn == null ? "" : text(existingColumn.get("componentId")),
                    inferred == null ? "" : inferred.componentId());
            if (existingColumn != null && !componentId.equals(text(existingColumn.get("componentId"))))
                throw new McpServiceException("UNSUPPORTED_FORM_CHANGE","已有子表列不能隐式切换组件");
            if (!componentId.isEmpty()) {
                column.put("componentId", componentId);
                JSONObject cs = column.getJSONObject("componentSetting");
                if (cs == null) {
                    cs = new JSONObject(true);
                } else {
                    cs = JSON.parseObject(cs.toJSONString());
                }
                // 组件换了类型时，旧组件的专属设置不再适用
                if (existingColumn == null && !componentId.equals(text(bizTemplate == null
                        ? null : bizTemplate.get("componentId")))) {
                    cs = new JSONObject(true);
                }
                column.put("componentSetting", cs);
            }
            String fieldType = firstNonEmpty(
                    upper(text(field.get("type"))), upper(text(field.get("columnType"))),
                    existingColumn == null ? "" : text(existingColumn.get("fieldType")),
                    inferred == null ? "" : inferred.fieldType());
            if (fieldType.isEmpty() && !componentId.isEmpty()) {
                fieldType = typeOfComponent(componentId);
            }
            if (!fieldType.isEmpty()) {
                column.put("fieldType", fieldType);
            }
            String length = text(field.get("length"));
            if (length.isEmpty() && existingColumn != null) length = text(existingColumn.get("fieldLength"));
            if (length.isEmpty()) {
                length = defaultLength(fieldType);
            }
            if (!length.isEmpty()) {
                column.put("fieldLength", length);
            }
            String columnId;
            if (existingColumn != null) {
                columnId = firstNonEmpty(
                        text(existingColumn.get("id")),
                        text(existingColumn.get("boItemId")),
                        UUID.randomUUID().toString());
            } else {
                columnId = firstNonEmpty(
                        text(field.get("boItemId")), UUID.randomUUID().toString());
            }
            column.put("id", columnId);
            String width = firstNonEmpty(
                    text(field.get("columnWidth")), text(field.get("width")));
            if (!width.isEmpty()) {
                column.put("columnWidth", width);
            }
            if (field.get("align") != null) {
                column.put("align", text(field.get("align")));
            }
            column.remove("isSysField");
            column.put("mapType", "ENTITY");
            for (String state : List.of("readonly", "required", "isDisplay"))
                if (field.containsKey(state)) column.put(state, field.getBooleanValue(state));
            if (field.containsKey("readonly")) column.put("editable", !field.getBooleanValue("readonly"));
            JSONObject security=column.getJSONObject("security");
            if (security!=null) for (String flag : List.of("readonly","required","isDisplay"))
                if (field.containsKey(flag)) security.put("isDisplay".equals(flag)?"display":flag,field.getBooleanValue(flag));
            JSONObject setting = column.getJSONObject("componentSetting");
            if (setting == null) {
                setting = new JSONObject(true);
            }
            setting.put("label", label);
            if ("AWSUI.File".equals(componentId)) FileControl7.defaults(setting);
            column.put("componentSetting", setting);
            JSONObject nestedSpec = field.getJSONObject("nestedGrid");
            if (nestedSpec != null) {
                JSONObject nestedTemplate = firstNestedTemplate(fieldGridTemplates);
                if (nestedTemplate == null && nestedSpec.getJSONObject("_existingGrid") == null) {
                    throw new McpServiceException(
                            "GRID_TEMPLATE_REQUIRED", "嵌套子表需要模板 fieldGrids");
                }
                JSONObject nested = buildGrid(nestedSpec, nestedTemplate, fieldGridTemplates,
                        gridId, fieldGrids, extraBoDefIds, defaults);
                fieldGrids.put(nested.getString("id"), nested);
                extraBoDefIds.add(nested.getString("boDefId"));
                setting.put("gridConfigRefId", nested.getString("boDefId"));
                setting.put("gridType", "AWSUI.CommonTable");
                column.put("componentId", "AWSUI.FieldTable");
                if ("AWSUI.File".equals(componentId)) FileControl7.defaults(setting);
            column.put("componentSetting", setting);
            }
            columns.add(column);
            kept.add(name);

            JSONObject display = new JSONObject(true);
            display.put("boItemId", columnId);
            display.put("title", label);
            policy.add(display);
        }
        grid.put("columnModel", columns);
        grid.put("displayPolicy", policy);
        if (existing != null) {
            Set<String> removed = new LinkedHashSet<>(existingColumns.keySet());
            removed.removeAll(kept);
            defaults.add("更新子表 " + boDefName + "：复用 grid id，保留 "
                    + kept.size() + " 列，移除 " + removed.size() + " 列");
        } else {
            defaults.add("子表 " + boDefName + "：克隆模板 grids[0]，重建 "
                    + columns.size() + " 列");
        }
        return grid;
    }

    private static String typeOfComponent(String componentId) {
        if ("AWSUI.Number".equals(componentId)) {
            return "NUMBER";
        }
        if ("AWSUI.DateTime".equals(componentId) || "AWSUI.Date".equals(componentId)) {
            return "DATE";
        }
        if ("AWSUI.HTMLEditor".equals(componentId)) {
            return "BIGTEXT";
        }
        return "TEXT";
    }

    private static String defaultLength(String fieldType) {
        return switch (fieldType) {
            case "NUMBER" -> "128";
            case "DATE" -> "";
            case "BIGTEXT" -> "40000";
            default -> "64";
        };
    }

    private static JSONObject firstNestedTemplate(JSONObject fieldGridTemplates) {
        if (fieldGridTemplates == null) {
            return null;
        }
        for (String key : fieldGridTemplates.keySet()) {
            Object value = fieldGridTemplates.get(key);
            if (value instanceof JSONObject object) {
                return object;
            }
        }
        return null;
    }

    private static JSONObject firstBusinessColumn(JSONObject template) {
        for (Object element : array(template.get("columnModel"))) {
            if (element instanceof JSONObject column
                    && !Boolean.TRUE.equals(column.getBoolean("isSysField"))) {
                return column;
            }
        }
        return null;
    }

    private static void rejectSubforms(JSONObject minimal) {
        for (String key : List.of("subForms", "gridFields")) {
            Object value = minimal.get(key);
            if (value instanceof JSONArray array && !array.isEmpty()) {
                throw new McpServiceException(
                        "UNSUPPORTED_SUBFORM",
                        "apply 暂不支持子表/栅格（" + key + "），请用设计器配置");
            }
        }
    }

    private static int layoutColumns(JSONObject minimal) {
        Object value = minimal.get("layoutColumns");
        int columns = 1;
        if (value instanceof Number number) {
            columns = number.intValue();
        } else {
            try {
                columns = Integer.parseInt(text(value));
            } catch (NumberFormatException ignored) {
                columns = 1;
            }
        }
        return Math.min(3, Math.max(1, columns));
    }

    /** PC 端按 columns 分组；移动端固定单列。 */
    private static JSONArray layoutOf(List<JSONObject> items, int columns) {
        JSONArray result = new JSONArray();
        int size = Math.max(1, columns);
        for (int i = 0; i < items.size(); i += size) {
            int end = Math.min(items.size(), i + size);
            JSONArray children = new JSONArray();
            for (int j = i; j < end; j++) {
                JSONObject item = items.get(j);
                JSONObject child = new JSONObject(true);
                child.put("componentId", item.getString("componentId"));
                child.put("numPart", 1);
                child.put("uiStructure", "item");
                child.put("id", item.getString("id"));
                child.put("fieldName", item.getString("fieldName"));
                children.add(child);
            }
            JSONObject container = new JSONObject(true);
            container.put("id", UUID.randomUUID().toString());
            container.put("totalPart", end - i);
            container.put("children", children);
            result.add(container);
        }
        return result;
    }

    // ------------------------------------------------------------- 业务字段

    private static JSONObject businessField(
            JSONObject field,
            String name,
            String boDefId,
            String boDefName,
            JSONObject boItem,
            JSONObject template) {

        TypeDefaults type = typeDefaults(field, boItem, template);
        String componentId = firstNonEmpty(
                text(field.get("componentId")),
                componentIdOf(text(field.get("component"))),
                template == null ? "" : text(template.get("componentId")),
                type.componentId());
        String fieldType = firstNonEmpty(
                text(field.get("fieldType")),
                text(field.get("type")),
                boItem == null ? "" : text(boItem.get("FIELD_TYPE")),
                template == null ? "" : text(template.get("fieldType")),
                type.fieldType());
        String length = firstNonEmpty(
                text(field.get("fieldLength")),
                text(field.get("length")),
                boItem == null ? "" : text(boItem.get("FIELD_LENGTH")),
                template == null ? "" : text(template.get("fieldLength")),
                type.length());
        String label = firstNonEmpty(
                text(field.get("title")),
                boItem == null ? "" : text(boItem.get("FIELD_TITLE")),
                template == null ? "" : text(template.get("label")),
                name);

        JSONObject componentSetting = template == null
                ? null : template.getJSONObject("componentSetting");
        JSONObject setting = componentSetting == null
                ? new JSONObject(true) : JSON.parseObject(JSON.toJSONString(componentSetting));
        setting.put("label", label);
        setting.putIfAbsent("dataSource", new JSONObject(true));
        JSONObject dataSource = setting.getJSONObject("dataSource");
        if (dataSource == null) {
            dataSource = new JSONObject(true);
            setting.put("dataSource", dataSource);
        }
        dataSource.putIfAbsent("type", "");

        if (field.containsKey("addressPicker")) {
            componentId=AddressPicker7.component(field);
            setting=AddressPicker7.settings(field,label);
            fieldType="TEXT";
            if (!field.containsKey("length") && !field.containsKey("fieldLength") && boItem==null)
                length=field.getJSONObject("addressPicker").getBooleanValue("multiple")?"512":"128";
        }
        if ("AWSUI.File".equals(componentId)) FileControl7.defaults(setting);
        JSONObject security = template == null
                ? null : template.getJSONObject("security");
        JSONObject sec = security == null
                ? visibleSecurity() : JSON.parseObject(JSON.toJSONString(security));
        sec.put("display", bool(field.get("isDisplay"), Boolean.TRUE));
        sec.put("required", bool(field.get("required"), Boolean.FALSE));
        sec.put("readonly", bool(field.get("readonly"), Boolean.FALSE));

        JSONObject item = new JSONObject(true);
        item.put("fieldName", name);
        item.put("componentId", componentId);
        item.put("extendCode", text(field.get("extendCode")));
        item.put("defaultValue", text(field.get("defaultValue")));
        item.put("helpInfo", text(field.get("helpInfo")));
        item.put("boDefId", boDefId);
        item.put("componentSetting", setting);
        item.put("label", label);
        item.put("isDisplay", bool(field.get("isDisplay"), Boolean.TRUE));
        item.put("required", bool(field.get("required"), Boolean.FALSE));
        item.put("security", sec);
        item.put("showRule", text(field.get("showRule")));
        item.put("readonly", bool(field.get("readonly"), Boolean.FALSE));
        item.put("iconFont", iconFont(template, componentId));
        item.put("columnWidth", columnWidth(field, boItem, template));
        item.put("id", firstNonEmpty(text(field.get("id")), UUID.randomUUID().toString()));
        item.put("boDefName", boDefName);
        item.put("fieldType", fieldType);
        item.put("fieldLength", length);
        return item;
    }

    private static TypeDefaults typeDefaults(
            JSONObject field, JSONObject boItem, JSONObject template) {
        String component = text(field.get("component"));
        if (!component.isEmpty() && !component.startsWith("AWSUI.")) {
            TypeDefaults byName = COMPONENTS.get(component.toLowerCase(Locale.ROOT));
            if (byName != null) {
                return byName;
            }
        }
        String componentId = componentIdOf(component);
        if (!componentId.isEmpty() && componentId.startsWith("AWSUI.")) {
            for (TypeDefaults candidate : COMPONENTS.values()) {
                if (candidate.componentId().equals(componentId)) {
                    return candidate;
                }
            }
        }
        // Explicit logical type participates in the same defaults as component.
        String logicalType = text(field.get("type"));
        if (logicalType.isEmpty()) logicalType = text(field.get("columnType"));
        if (!logicalType.isEmpty()) {
            TypeDefaults byType = COMPONENTS.get(logicalType.toLowerCase(Locale.ROOT));
            if (byType != null) return byType;
            throw new McpServiceException("INVALID_ARGUMENT", "不支持的表单字段类型: " + logicalType);
        }
        if (boItem != null) {
            for (TypeDefaults candidate : COMPONENTS.values()) {
                if (candidate.fieldType().equals(upper(text(boItem.get("FIELD_TYPE"))))) {
                    return candidate;
                }
            }
        }
        if (template != null) {
            for (TypeDefaults candidate : COMPONENTS.values()) {
                if (candidate.componentId().equals(text(template.get("componentId")))) {
                    return candidate;
                }
            }
        }
        return COMPONENTS.get("text");
    }

    // ------------------------------------------------------------- 系统字段

    private static void appendSystemFields(
            JSONArray fields,
            JSONObject fieldHasMap,
            JSONObject baseFc,
            String boDefId,
            String boDefName,
            List<String> defaults) {

        Map<String, JSONObject> baseline = new LinkedHashMap<>();
        if (baseFc != null) {
            for (Object element : array(baseFc.get("fields"))) {
                if (element instanceof JSONObject field
                        && SYSTEM_FIELD_SET.contains(text(field.get("fieldName")))) {
                    baseline.put(text(field.get("fieldName")), field);
                }
            }
        }
        for (String name : SYSTEM_FIELDS) {
            JSONObject source = baseline.get(name);
            JSONObject item = source == null
                    ? systemField(name, boDefId, boDefName)
                    : JSON.parseObject(JSON.toJSONString(source));
            item.put("boDefId", boDefId);
            item.put("boDefName", boDefName);
            // 平台按这两个标记跳过系统字段，否则会把它当成业务字段去加列。
            item.put("isSysField", Boolean.TRUE);
            item.putIfAbsent("isHidden", Boolean.TRUE);
            fields.add(item);
            fieldHasMap.put(name, visible(false));
        }
        if (baseline.isEmpty()) {
            defaults.add("未提供基线表单：系统字段按平台常量生成");
        }
    }

    private static JSONObject systemField(String name, String boDefId, String boDefName) {
        String component;
        String fieldType;
        String length;
        boolean readonly = true;
        switch (name) {
            case "CREATEDATE", "UPDATEDATE" -> {
                component = "AWSUI.DateTime";
                fieldType = "DATE";
                length = "";
            }
            case "CREATEUSER", "UPDATEUSER" -> {
                component = "AWSUI.AddressUser";
                fieldType = "TEXT";
                length = "64";
            }
            default -> {
                component = "AWSUI.Text";
                fieldType = "TEXT";
                length = "64";
                readonly = name.equals("ISEND");
            }
        }
        String label = switch (name) {
            case "CREATEDATE" -> "创建日期";
            case "CREATEUSER" -> "创建人";
            case "UPDATEDATE" -> "更新日期";
            case "UPDATEUSER" -> "更新人";
            case "ISEND" -> "是否结束";
            case "ORGID" -> "组织ID";
            case "ID" -> "记录ID";
            case "BINDID" -> "实例ID";
            default -> name;
        };
        JSONObject security = visibleSecurity();
        security.put("readonly", readonly);
        JSONObject item = new JSONObject(true);
        item.put("fieldName", name);
        item.put("componentId", component);
        item.put("extendCode", "");
        item.put("defaultValue", "");
        item.put("helpInfo", "");
        item.put("boDefId", boDefId);
        item.put("componentSetting", labelSetting(label));
        item.put("label", label);
        item.put("isDisplay", Boolean.TRUE);
        item.put("required", Boolean.FALSE);
        item.put("security", security);
        item.put("showRule", "");
        item.put("readonly", readonly);
        item.put("iconFont", defaultIcon());
        item.put("columnWidth", 150);
        item.put("id", name);
        item.put("boDefName", boDefName);
        item.put("fieldType", fieldType);
        item.put("fieldLength", length);
        item.put("isSysField", Boolean.TRUE);
        item.put("isHidden", Boolean.TRUE);
        return item;
    }

    // ---------------------------------------------------------------- 基线

    private static JSONObject findTemplate(JSONObject baseFc, String name, String component) {
        if (baseFc == null) {
            return null;
        }
        JSONObject byComponent = null;
        String wanted = componentIdOf(component);
        for (Object element : array(baseFc.get("fields"))) {
            if (!(element instanceof JSONObject field)) {
                continue;
            }
            String fieldName = text(field.get("fieldName"));
            if (SYSTEM_FIELD_SET.contains(fieldName)) {
                continue;
            }
            if (name.equals(fieldName)) {
                return field;
            }
            if (byComponent == null && !wanted.isEmpty()
                    && wanted.equals(text(field.get("componentId")))) {
                byComponent = field;
            }
        }
        return byComponent;
    }

    // ---------------------------------------------------------------- 工具

    private record TypeDefaults(String componentId, String fieldType, String length) {
    }

    private static JSONObject container(JSONObject item) {
        JSONObject child = new JSONObject(true);
        child.put("componentId", item.getString("componentId"));
        child.put("numPart", 1);
        child.put("uiStructure", "item");
        child.put("id", item.getString("id"));
        child.put("fieldName", item.getString("fieldName"));

        JSONArray children = new JSONArray();
        children.add(child);
        JSONObject container = new JSONObject(true);
        container.put("id", UUID.randomUUID().toString());
        container.put("totalPart", 1);
        container.put("children", children);
        return container;
    }

    private static JSONObject indexs(String boDefId, String childBoDefId) {
        JSONObject indexs = new JSONObject(true);
        indexs.put(boDefId, new JSONArray());
        if (childBoDefId != null && !childBoDefId.isEmpty()) {
            indexs.put(childBoDefId, new JSONArray());
        }
        return indexs;
    }

    // Metadata is resolved by ModelApplyService, never by this pure define builder.
    // Loading platform Cache here initializes AWSServerConf and may System.exit outside the server.

    private static Map<String, JSONObject> indexBoItems(JSONObject bo) {
        Map<String, JSONObject> result = new LinkedHashMap<>();
        if (bo == null) {
            return result;
        }
        JSONObject items = bo.getJSONObject("items");
        if (items == null) {
            return result;
        }
        for (String key : items.keySet()) {
            Object value = items.get(key);
            if (value instanceof JSONObject item) {
                result.put(upper(firstNonEmpty(text(item.get("FIELD_NAME")), key)), item);
            }
        }
        return result;
    }

    private static JSONObject defaultFormConfig() {
        JSONObject config = new JSONObject(true);
        config.put("size", "fullScreenSize");
        config.put("fieldDistribution", "compact");
        config.put("mobileFieldDistribution", "compact");
        config.put("hideRequiredAsterisk", Boolean.FALSE);
        config.put("labelWidth", 122);
        config.put("labelWidth_m", "6.2em");
        config.put("labelPosition", "left");
        JSONObject theme = new JSONObject(true);
        theme.put("mobileStyle", "");
        theme.put("mobileBackNum", 0);
        theme.put("style", "default");
        theme.put("color", "blue");
        config.put("theme", theme);
        config.put("header", color("blue"));
        config.put("background", color("blue"));
        config.put("mobileBackground", color("blue"));
        config.put("tableLine", Boolean.TRUE);
        config.put("event", new JSONObject(true));
        config.put("labelBackground", Boolean.TRUE);
        config.put("pcNavConfig", nav());
        config.put("mobileNavConfig", nav());

        JSONObject formConfig = new JSONObject(true);
        formConfig.put("config", config);
        formConfig.put("event", event());
        JSONObject ai = new JSONObject(true);
        ai.put("isEnableCopilot", Boolean.TRUE);
        JSONArray copilotList = new JSONArray();
        JSONObject copilot = new JSONObject(true);
        copilot.put("uploadFileIds", new JSONArray());
        copilotList.add(copilot);
        ai.put("copilotList", copilotList);
        formConfig.put("extendAICopilotConfig", ai);
        formConfig.put("extendConfig", new JSONObject(true));
        return formConfig;
    }

    private static JSONObject nav() {
        JSONObject nav = new JSONObject(true);
        nav.put("enable", Boolean.FALSE);
        nav.put("position", "left");
        JSONArray links = new JSONArray();
        links.add("audit");
        links.add("approval");
        links.add("comment");
        nav.put("linkList", links);
        return nav;
    }

    private static JSONObject event() {
        JSONObject event = new JSONObject(true);
        event.put("data", new JSONArray());
        event.put("relation", new JSONObject(true));
        return event;
    }

    private static JSONObject color(String value) {
        JSONObject object = new JSONObject(true);
        object.put("type", value);
        object.put("color", "");
        return object;
    }

    private static JSONObject visible(boolean value) {
        JSONObject object = new JSONObject(true);
        object.put("pc", value);
        object.put("m", value);
        return object;
    }

    private static JSONObject visibleSecurity() {
        JSONObject security = new JSONObject(true);
        security.put("readonly", Boolean.FALSE);
        security.put("display", Boolean.TRUE);
        security.put("required", Boolean.FALSE);
        return security;
    }

    private static JSONObject labelSetting(String label) {
        JSONObject setting = new JSONObject(true);
        setting.put("label", label);
        JSONObject dataSource = new JSONObject(true);
        dataSource.put("type", "");
        setting.put("dataSource", dataSource);
        return setting;
    }

    private static JSONObject iconFont(JSONObject template, String componentId) {
        if (template != null && template.getJSONObject("iconFont") != null) {
            return JSON.parseObject(JSON.toJSONString(template.getJSONObject("iconFont")));
        }
        if ("AWSUI.Number".equals(componentId)) {
            JSONObject icon = defaultIcon();
            icon.put("code", "&#xe77a;");
            return icon;
        }
        return defaultIcon();
    }

    private static JSONObject defaultIcon() {
        JSONObject icon = new JSONObject(true);
        icon.put("code", "&#xe86b;");
        icon.put("color", "#0c6e9f");
        return icon;
    }

    private static int columnWidth(JSONObject field, JSONObject boItem, JSONObject template) {
        Integer explicit = integer(field.get("columnWidth"));
        if (explicit != null) {
            return explicit;
        }
        if (boItem != null) {
            Integer width = integer(boItem.get("COLUMN_WIDTH"));
            if (width != null) {
                return width;
            }
        }
        if (template != null) {
            Integer width = integer(template.get("columnWidth"));
            if (width != null) {
                return width;
            }
        }
        return 150;
    }

    private static String componentIdOf(String component) {
        String value = text(component);
        if (value.isEmpty()) {
            return "";
        }
        return value.startsWith("AWSUI.") ? value : "AWSUI." + value;
    }

    private static JSONArray array(Object value) {
        if (value instanceof JSONArray array) {
            return array;
        }
        if (value instanceof List<?> list) {
            JSONArray array = new JSONArray();
            array.addAll(list);
            return array;
        }
        return new JSONArray();
    }

    private static Boolean bool(Object explicit, Boolean fallback) {
        if (explicit instanceof Boolean value) {
            return value;
        }
        if (explicit != null) {
            String text = text(explicit);
            if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
                return Boolean.FALSE;
            }
        }
        return fallback;
    }

    private static Integer integer(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            String text = text(value);
            return text.isEmpty() ? null : Integer.valueOf(text);
        } catch (NumberFormatException e) {
            return null;
        }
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
