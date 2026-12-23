package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition;
import com.actionsoft.bpms.bpmn.engine.model.def.UserTaskModel;
import com.actionsoft.bpms.bpmn.engine.model.def.ext.FormSetModel;
import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.dw.design.cache.DWCache;
import com.actionsoft.bpms.dw.design.model.DWModel;
import com.actionsoft.bpms.dw.design.model.awsdw.DataViewModel;
import com.actionsoft.bpms.dw.design.model.awsdw.dataView.DataGridModel;
import com.actionsoft.bpms.dw.design.model.awsdw.dataView.datagrid.ColumnModel;
import com.actionsoft.bpms.dw.design.model.awsdw.dataView.searcher.LikeconditionModel;
import com.actionsoft.bpms.dw.design.model.awsdw.dataView.toolbar.ButtonModel;
import com.actionsoft.bpms.form.design.cache.FormCache;
import com.actionsoft.bpms.form.design.model.FormItemModel;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.config.ModelBoFields;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 7平台的数据视图规格与缓存回读。模型ID取子视图ID；写入由7专用JSON设计器处理。 */
final class DwModelService {
    static final String FORMAT = "platform-dw-view-json";
    static final String REPORT = "REPORT";
    static final String PROCESS = "PROCESS";
    static final String CREATED_AT = "_CREATEDATE";
    private static final Pattern IDENTIFIER = Pattern.compile("[A-Za-z_][A-Za-z0-9_]*");
    private static final Pattern GROUP_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final Pattern INSTANCE_ID = Pattern.compile(
            "[0-9a-fA-F]{8}-(?:[0-9a-fA-F]{4}-){3}[0-9a-fA-F]{12}");

    private DwModelService() {
    }

    static JSONObject plan(Object content) {
        if (!(content instanceof Map<?, ?>)) {
            throw invalid("DW 的 desiredContent 必须是对象");
        }
        Map<?, ?> input = (Map<?, ?>) content;
        checkKeys(input, "formId", "processDefId", "viewType", "title", "appId", "categoryName",
                "columns", "rangeField", "sort", "finishedOnly", "instanceIds", "pageSize", "normalEndOnly", "requiredValueField", "sumFields", "maintenance", "allowDelete");
        String processId = text(input.get("processDefId"));
        boolean workflow = !processId.isEmpty();
        String kind = workflow ? PROCESS : REPORT;
        String viewType = text(input.get("viewType")).toUpperCase(Locale.ROOT);
        if (!viewType.isEmpty() && !kind.equals(viewType)) {
            throw invalid("REPORT 需要 formId，PROCESS 需要 processDefId");
        }
        ProcessDefinition process = workflow ? process(processId) : null;
        String formId = text(input.get("formId"));
        if (workflow) {
            formId = processForm(process, formId);
        }
        if (formId.isEmpty()) {
            throw invalid("普通报表至少传 formId，流程视图至少传 processDefId");
        }
        FormModel form = FormCache.getInstance().getModel(formId);
        FormItemModel main = form == null || form.isDeleted() ? null
                : FormCache.getInstance().getMastFormItemModel(formId);
        BOModel bo = main == null ? null : BOCache.getInstance().getModel(main.getBoModelId());
        if (bo == null || bo.isDeleted()) {
            throw invalid("表单不存在或未绑定主表 BO: " + formId);
        }
        String appId = workflow ? process.getAppId() : form.getAppId();
        String requestedApp = text(input.get("appId"));
        if (!requestedApp.isEmpty() && !requestedApp.equals(appId)) {
            throw invalid("appId 必须与来源模型所属应用一致: " + appId);
        }
        if(!appId.equals(form.getAppId())||!appId.equals(bo.getAppId()))throw invalid("最小数据视图只支持同应用的表单和主BO");
        if(!"TABLE".equals(bo.getEntityType())||!com.actionsoft.bpms.bo.design.util.BOUtil.isLocal(bo.getTarget()))throw invalid("最小视图只支持同应用本地实体BO，视图/远程数据源需原生设计器");
        String boName = bo.getName();
        if (!IDENTIFIER.matcher(boName).matches()) {
            throw invalid("主表 BO 名称不适用于数据窗口: " + boName);
        }
        String groupId = workflow ? text(process.getProcessGroupId()) : "";
        if (workflow && !GROUP_ID.matcher(groupId).matches()) {
            throw invalid("流程定义缺少合法的流程组 ID: " + processId);
        }
        DWModel existing = workflow ? DWCache.getInstance().getModel(appId, groupId) : null;
        boolean finishedOnly = booleanValue(input, "finishedOnly", workflow);
        if (!workflow && input.containsKey("finishedOnly")) {
            throw invalid("finishedOnly 仅适用于流程视图");
        }
        String defaultTitle = workflow ? (finishedOnly ? "已办结" : "流程记录") : form.getTitle() + "台账";
        String title = fallback(text(input.get("title")), defaultTitle);
        String windowTitle = !workflow ? title : existing != null ? fallback(text(existing.getProcessGroupName()),existing.getTitle()==null?"":text(existing.getTitle().getLabel()))
                : fallback(text(process.getProcessGroupName()), text(form.getTitle())) + "流程视图";
        String inheritedCategory = workflow ? process.getCategoryName() : form.getCategoryName();
        String category = fallback(text(input.get("categoryName")),
                fallback(text(existing == null ? inheritedCategory : existing.getCategoryName()), "默认"));
        if (existing != null && input.containsKey("categoryName") && !category.equals(existing.getCategoryName())) {
            throw invalid("已有流程数据窗口沿用分类: " + existing.getCategoryName());
        }
        validateName(title, "title");
        validateName(windowTitle, "数据窗口名称");
        validateName(category, "categoryName");

        Map<String, JSONObject> available = fields(bo);
        List<String> requestedFields = strings(input.get("columns"), "columns");
        JSONArray columns = new JSONArray();
        if (requestedFields.isEmpty()) {
            available.values().stream().filter(column -> !CREATED_AT.equals(column.getString("field")))
                    .filter(column -> simpleType(column.getString("type"))).forEach(columns::add);
            columns.add(available.get(CREATED_AT));
        } else {
            Set<String> seen = new LinkedHashSet<>();
            for (String field : requestedFields) {
                String name = field.toUpperCase(Locale.ROOT);
                JSONObject column = available.get(name);
                if (column == null || !simpleType(column.getString("type")) || !seen.add(name)) {
                    throw invalid("columns 含未知、非基础类型或重复列: " + field);
                }
                columns.add(column);
            }
        }
        List<String> numeric = new ArrayList<>();
        List<String> displayed = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            JSONObject column = columns.getJSONObject(i);
            String name = column.getString("field");
            displayed.add(name);
            if ("NUMBER".equals(column.getString("type"))) {
                numeric.add(name);
            }
        }
        String range = input.containsKey("rangeField") ? text(input.get("rangeField")).toUpperCase(Locale.ROOT)
                : numeric.size() == 1 ? numeric.get(0) : "";
        if (!range.isEmpty() && !numeric.contains(range)) {
            throw invalid("rangeField 必须是可见的数值列: " + range);
        }
        JSONObject sort = sort(input.get("sort"), range.isEmpty() ? CREATED_AT : range, displayed);
        Set<String> instances = new LinkedHashSet<>();
        for (String id : strings(input.get("instanceIds"), "instanceIds")) {
            if (!INSTANCE_ID.matcher(id).matches()) {
                throw invalid("instanceIds 必须使用流程实例 UUID");
            }
            instances.add(id);
        }

        JSONObject desired = new JSONObject(true);
        maintenanceOptions(input,workflow,desired);
        if (booleanValue(input,"normalEndOnly",false)) {
            if (!workflow || !finishedOnly) throw invalid("normalEndOnly 仅限已办结流程视图");
            desired.put("normalEndOnly",true);
        }
        if (input.containsKey("requiredValueField")) {
            String field=text(input.get("requiredValueField")).toUpperCase(Locale.ROOT);
            if (!IDENTIFIER.matcher(field).matches() || !displayed.contains(field) || !"TEXT".equals(available.get(field).get("type")))
                throw invalid("requiredValueField 仅限可见主表文本列");
            desired.put("requiredValueField",field);
        }
        if (input.containsKey("sumFields")) desired.put("sumFields",totals(input.get("sumFields"),numeric));
        desired.put("viewType", kind);
        desired.put("title", title);
        desired.put("windowTitle", windowTitle);
        desired.put("categoryName", category);
        desired.put("appId", appId);
        desired.put("formId", formId);
        desired.put("boName", boName);
        desired.put("processDefId", processId);
        desired.put("processGroupId", groupId);
        desired.put("existingWindow", existing != null);
        desired.put("columns", columns);
        desired.put("rangeField", range);
        desired.put("sort", sort);
        desired.put("instanceIds", new ArrayList<>(instances));
        desired.put("finishedOnly", finishedOnly);
        desired.put("pageSize", Dw7DesignService.pageSize(input.get("pageSize")));
        desired.put("sourceChecksum", ModelSnapshotService.checksum(fields(bo)));
        desired.put("boModelId",bo.getId());
        desired.put("windowChecksum",existing==null?"":Dw7DesignService.windowChecksum(existing));
        desired.put("readOnlyForm", workflow);
        return desired;
    }

    static void maintenanceOptions(Map<?,?> input,boolean workflow,JSONObject desired) {
        boolean edit=booleanValue(input,"maintenance",false),delete=booleanValue(input,"allowDelete",false);
        if(delete && !edit)throw invalid("allowDelete 必须同时启用 maintenance");
        if(edit && (workflow || input.containsKey("requiredValueField") || input.containsKey("instanceIds")))
            throw invalid("维护仅支持无固定行范围的普通表单视图");
        if(edit){desired.put("maintenance",true);desired.put("allowDelete",delete);}
    }

    static JSONArray totals(Object raw,List<String> numeric) {
        Set<String> fields=new LinkedHashSet<>();
        for(String value:strings(raw,"sumFields")) {
            String name=value.toUpperCase(Locale.ROOT);
            if(!numeric.contains(name)||!fields.add(name))throw invalid("sumFields 需要不重复的可见数值字段");
        }
        if(fields.isEmpty())throw invalid("sumFields 不能为空");
        return new JSONArray(new ArrayList<>(fields));
    }

    static JSONObject checked(JSONObject stored, String checksum) {
        JSONObject desired = stored == null ? null : stored.getJSONObject("desired");
        if (desired == null || !ModelSnapshotService.checksum(desired).equals(checksum)) {
            throw new McpServiceException("INVALID_PLAN_CONTENT", "数据窗口计划缺失或与目标摘要不一致");
        }
        JSONObject current = plan(stored.get("requested"));
        assertAvailable(current);
        if (!ModelSnapshotService.checksum(current).equals(checksum)) {
            throw new McpServiceException("STALE_BASELINE", "表单、主表 BO 或流程数据窗口配置已变化，请重新规划");
        }
        return desired;
    }

    static void assertAvailable(JSONObject spec) {
        String appId = spec.getString("appId");
        String title = spec.getString("title");
        if (PROCESS.equals(spec.getString("viewType"))) {
            DWModel current = DWCache.getInstance().getModel(appId, spec.getString("processGroupId"));
            if (current == null) {
                return;
            }
            if (current.getDwType() != 0 || views(current).stream().anyMatch(v -> title.equals(v.getLabel()))) {
                throw new McpServiceException("DW_ALREADY_EXISTS", "该流程组已有同名视图或窗口类型不匹配: " + title);
            }
            return;
        }
        Map<String, DWModel> models = DWCache.getInstance().getListByApp(appId);
        if (models != null && models.values().stream().anyMatch(model -> title.equals(model.getProcessGroupName()))) {
            throw new McpServiceException("DW_ALREADY_EXISTS", "应用已有同名数据窗口: " + title);
        }
    }

    static List<Map<String, Object>> list(String appId) {
        List<Map<String, Object>> result = new ArrayList<>();
        Map<String, Map<String, DWModel>> applications = DWCache.getInstance().getList();
        if (applications == null) {
            return result;
        }
        applications.forEach((app, models) -> {
            if (models == null || (!appId.isEmpty() && !appId.equals(app))) {
                return;
            }
            models.values().forEach(model -> views(model).forEach(view -> {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("modelType", ModelBoFields.TYPE_DW);
                item.put("modelId", view.getId());
                item.put("name", view.getLabel());
                item.put("title", view.getLabel());
                item.put("windowTitle", model.getProcessGroupName());
                item.put("processGroupId", model.getProcessGroupId());
                item.put("viewType", kindOf(model));
                item.put("appId", app);
                item.put("categoryName", model.getCategoryName());
                result.add(item);
            }));
        });
        result.sort(Comparator.comparing((Map<String, Object> item) -> text(item.get("appId")))
                .thenComparing(item -> text(item.get("windowTitle")))
                .thenComparing(item -> text(item.get("name"))));
        return result;
    }

    static ModelSnapshot discover(String viewId) {
        DWModel model = DWCache.getInstance().getModelByDwViewId(viewId);
        DataViewModel view = model == null ? null : model.getViewById(viewId);
        if (view == null) {
            throw new McpServiceException("MODEL_NOT_FOUND", "数据窗口子视图不存在: " + viewId);
        }
        JSONObject content = new JSONObject(true);
        content.put("appId", model.getAppId());
        content.put("title", view.getLabel());
        content.put("windowTitle", model.getProcessGroupName());
        content.put("categoryName", model.getCategoryName());
        content.put("processGroupId", model.getProcessGroupId());
        content.put("viewType", kindOf(model));
        content.put("dwType", model.getDwType());
        content.put("dwReportType", view.getDwReportType());
        content.put("visible", view.isShow());
        DataGridModel grid = view.getDatagrid();
        if (grid != null) {
            content.put("dataSource", text(grid.getDatasource()).startsWith("bo:") ? grid.getDatasource() : "");
            content.put("scopeChecksum", ModelSnapshotService.checksum(text(grid.getExtendsql())));
            content.put("pageSize", grid.getPagesize());
            content.put("rowAction", text(grid.getBehaviortarget()));
            JSONArray columns = new JSONArray();
            for (ColumnModel column : sortedColumns(grid)) {
                JSONObject node = column(column.getField(), column.getLabel(), column.getDatatype());
                node.put("visible", !column.isIshidden() && !column.isBackHide());
                node.put("sort", text(column.getSort()));
                node.put("width", text(column.getWidth()));
                if(column.isCount())node.put("countType",column.getCountType());
                columns.add(node);
            }
            content.put("columns", columns);
        }
        JSONArray filters = new JSONArray();
        if (view.getSearcher() != null && view.getSearcher().getLikecondition() != null) {
            for (LikeconditionModel filter : view.getSearcher().getLikecondition()) {
                JSONObject entry = column(filter.getField(), filter.getLabel(), filter.getUiname());
                entry.put("component", filter.getUicomponent());
                entry.put("operator", filter.getComparetype());
                filters.add(entry);
            }
        }
        content.put("filters", filters);
        content.put("configurationChecksum",Dw7DesignService.windowChecksum(model));
        content.put("configuration",com.alibaba.fastjson.JSON.toJSON(model));
        content.put("visibleButtons", visibleButtons(view));
        JSONObject preview = new JSONObject(true);
        preview.put("cmd", "CLIENT_DW_PORTAL");
        preview.put("appId", model.getAppId());
        preview.put("processGroupId", model.getProcessGroupId());
        preview.put("dwViewId", viewId);
        content.put("preview", preview);
        return new ModelSnapshot(ModelBoFields.TYPE_DW, viewId, view.getLabel(), FORMAT,
                text(model.getUpdateTime()), ModelSnapshotService.checksum(content), content,
                Collections.emptyList(), Instant.now().toString());
    }

    static List<ColumnModel> sortedColumns(DataGridModel grid) {
        if (grid.getColumn() == null) {
            return Collections.emptyList();
        }
        List<ColumnModel> columns = new ArrayList<>(grid.getColumn());
        columns.sort(Comparator.comparing(ColumnModel::getOrderindex,
                Comparator.nullsLast(Comparator.naturalOrder())));
        return columns;
    }

    static List<String> visibleButtons(DataViewModel view) {
        List<String> result = new ArrayList<>();
        if (view.getToolbar() != null && view.getToolbar().getButton() != null) {
            for (ButtonModel button : view.getToolbar().getButton()) {
                if (button.getIsshow()) {
                    result.add(button.getRefbuttonid());
                }
            }
        }
        return result;
    }

    private static ProcessDefinition process(String id) {
        try {
            ProcessDefinition process = SDK.getRepositoryAPI().getProcessDefinition(id);
            if (process != null) {
                return process;
            }
        } catch (RuntimeException e) {
            throw new McpServiceException("MODEL_NOT_FOUND", "无法读取流程定义: " + id, e);
        }
        throw new McpServiceException("MODEL_NOT_FOUND", "流程定义不存在: " + id);
    }

    private static String processForm(ProcessDefinition process, String requested) {
        Set<String> forms = new LinkedHashSet<>();
        if (process.getUserTaskList() != null) {
            for (UserTaskModel task : process.getUserTaskList()) {
                if (task.getFormSets() != null) {
                    for (FormSetModel set : task.getFormSets()) {
                        if (!text(set.getFormId()).isEmpty()) {
                            forms.add(set.getFormId());
                        }
                    }
                }
            }
        }
        if (!requested.isEmpty() && forms.contains(requested)) {
            return requested;
        }
        if (requested.isEmpty() && forms.size() == 1) {
            return forms.iterator().next();
        }
        throw invalid(forms.isEmpty() ? "流程未绑定主表单" : "请从流程绑定的表单中显式指定 formId: " + forms);
    }

    static Map<String, JSONObject> fields(BOModel bo) {
        Map<String, JSONObject> fields = new LinkedHashMap<>();
        if (bo.getBoItems() != null) {
            for (BOItemModel item : bo.getBoItems()) {
                if (item == null || item.isDeleted()) {
                    continue;
                }
                String field = text(item.getName()).toUpperCase(Locale.ROOT);
                if (IDENTIFIER.matcher(field).matches() && !systemField(field)) {
                    fields.put(field, column(field, fallback(text(item.getTitle()), field),
                            text(item.getColumnType()).toUpperCase(Locale.ROOT)));
                }
            }
        }
        fields.put(CREATED_AT, column(CREATED_AT, "记录创建时间", "DATE"));
        return fields;
    }

    private static boolean systemField(String field) {
        return field.startsWith("_") || java.util.Arrays.asList("ID", "BINDID", "ORGID", "CREATEDATE",
                "CREATEUSER", "UPDATEDATE", "UPDATEUSER", "ISEND").contains(field);
    }

    static boolean simpleType(String type) {
        return "TEXT".equals(type) || "NUMBER".equals(type) || "DATE".equals(type);
    }

    private static JSONObject column(String field, String label, String type) {
        JSONObject column = new JSONObject(true);
        column.put("field", field);
        column.put("label", label);
        column.put("type", type);
        return column;
    }

    static JSONObject sort(Object raw, String defaultField, List<String> displayed) {
        if (raw != null && !(raw instanceof Map<?, ?>)) {
            throw invalid("sort 必须是 {field, direction}");
        }
        Map<?, ?> input = raw == null ? Collections.emptyMap() : (Map<?, ?>) raw;
        checkKeys(input, "field", "direction");
        String field = fallback(text(input.get("field")).toUpperCase(Locale.ROOT), defaultField);
        String direction = fallback(text(input.get("direction")).toLowerCase(Locale.ROOT), "desc");
        if ((!displayed.contains(field) && !CREATED_AT.equals(field))
                || !("asc".equals(direction) || "desc".equals(direction))) {
            throw invalid("sort.field 使用可见列或 _CREATEDATE，direction 使用 asc 或 desc");
        }
        JSONObject sort = new JSONObject(true);
        sort.put("field", field);
        sort.put("direction", direction);
        return sort;
    }

    static List<String> strings(Object raw, String field) {
        List<String> values = new ArrayList<>();
        if (raw == null) {
            return values;
        }
        if (!(raw instanceof List<?>)) {
            throw invalid(field + " 必须是字符串数组");
        }
        for (Object item : (List<?>) raw) {
            if (!(item instanceof String) || text(item).isEmpty()) {
                throw invalid(field + " 必须是非空字符串数组");
            }
            values.add(text(item));
        }
        return values;
    }

    private static boolean booleanValue(Map<?, ?> input, String field, boolean defaultValue) {
        if (!input.containsKey(field)) {
            return defaultValue;
        }
        Object value = input.get(field);
        if (!(value instanceof Boolean)) {
            throw invalid(field + " 必须是布尔值");
        }
        return (Boolean) value;
    }

    private static void checkKeys(Map<?, ?> input, String... allowed) {
        for (Object key : input.keySet()) {
            if (!java.util.Arrays.asList(allowed).contains(key)) {
                throw invalid("不支持的 DW 参数: " + key);
            }
        }
    }

    private static List<DataViewModel> views(DWModel window) {
        return window.getDataView() == null ? Collections.emptyList() : window.getDataView();
    }

    private static String kindOf(DWModel model) { return kindOfType(model.getDwType()); }

    static String kindOfType(int type) {
        return type == 0 ? PROCESS : (type == 1 || type == 2) ? REPORT : "DATA";
    }

    private static void validateName(String value, String field) {
        if (value.isEmpty() || value.length() > 100 || value.matches("(?s).*[\\p{Cntrl}<>\\\"'|;].*")) {
            throw invalid(field + " 需为 1–100 字符的有效名称");
        }
    }

    private static McpServiceException invalid(String message) {
        return new McpServiceException("INVALID_DW_SPEC", message);
    }

    private static String fallback(String value, String defaultValue) {
        return value.isEmpty() ? defaultValue : value;
    }

    private static String text(Object value) {
        return ModelPlanService.text(value);
    }
}
