package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.dw.design.cache.DWCache;
import com.actionsoft.bpms.dw.design.model.DWModel;
import com.actionsoft.bpms.dw.design.model.awsdw.DataViewModel;
import com.actionsoft.bpms.dw.design.model.awsdw.dataView.DataGridModel;
import com.actionsoft.bpms.dw.design.model.awsdw.dataView.datagrid.ColumnModel;
import com.actionsoft.bpms.dw.design.model.awsdw.dataView.searcher.LikeconditionModel;
import com.actionsoft.bpms.dw.design.model.awsdw.dataView.toolbar.ButtonModel;
import com.actionsoft.bpms.util.JavascriptEscape;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 保存 DW 时复用 6.3GA 原生设计器命令，然后核对平台缓存。 */
final class DwDesignService {
    private static final String COMMON_VIEW = "com.actionsoft.bpms.dw.design.dataview.CommonDataView|普通视图";
    private static final Set<String> WRITING = ConcurrentHashMap.newKeySet();
    private final PlatformCmdClient platform;

    DwDesignService(PlatformCmdClient platform) {
        this.platform = platform;
    }

    static final class Creation {
        String groupId = "";
        String viewId = "";
        boolean writeStarted;
    }

    ModelSnapshot create(String sid, JSONObject desired, Creation created) {
        boolean workflow = DwModelService.PROCESS.equals(desired.getString("viewType"));
        boolean append = desired.getBooleanValue("existingWindow");
        String app = desired.getString("appId");
        String title = desired.getString("title");
        String category = desired.getString("categoryName");
        String windowTitle = desired.getString("windowTitle");
        String groupId = desired.getString("processGroupId");
        String target = app + ":" + (workflow ? "process:" + groupId : "report:" + title);
        if (!WRITING.add(target)) {
            throw new McpServiceException("DW_BUSY", "目标数据窗口已有创建操作进行中");
        }
        try {
            DwModelService.assertAvailable(desired);
            if (workflow && append != (DWCache.getInstance().getModel(app, groupId) != null)) {
                throw new McpServiceException("STALE_BASELINE", "流程数据窗口已变化，请重新生成计划");
            }
            created.writeStarted = true;
            created.groupId = workflow ? groupId : createReport(sid, app, title, category, desired.getString("formId"));
            if (workflow && !append) {
                platform.call(sid, "CONSOLE_M_DW_PROCESS_VIEW_CREATE", params("appId", app,
                        "title", windowTitle, "processDefId", desired.getString("processDefId"), "categoryName", category));
            }
            Map<String, String> model = params("appId", app, "processGroupId", created.groupId,
                    "processGroupName", windowTitle);
            if (!append) {
                // 首次打开设计器会初始化窗口 XML，之后才可保存子视图。
                Map<String, String> page = new LinkedHashMap<>(model);
                page.putAll(params("title", windowTitle, "categoryName", category,
                        "dwType", workflow ? "0" : "2", "dtt", workflow ? "-1" : "1"));
                String html = platform.callPage(sid, "CONSOLE_M_DW_DESIGN_PAGE", page);
                if (!html.contains(created.groupId) || !html.contains("dwViewId")) {
                    throw new McpServiceException("DW_INIT_FAILED", "数据窗口设计器未返回初始化页面: " + created.groupId);
                }
            }
            Map<String, String> view = new LinkedHashMap<>(model);
            view.putAll(params("label", title, "dwType", workflow ? "0" : "2", "dwReportType", workflow ? "0" : "1",
                    "categoryName", category, "group", COMMON_VIEW));
            if (append) {
                view.put("isCopy", "false");
                view.put("dwViewId", "");
            }
            JSONObject reply = platform.call(sid,
                    append ? "CONSOLE_M_DW_DESIGN_SAVE" : "CONSOLE_M_DW_DESIGN_CONTINUOUS_SAVE", view);
            created.viewId = text(reply.get("dwViewId"));
            DataViewModel modelView = getView(app, created, title);
            model.put("dwViewId", created.viewId);
            String scope = scope(desired);
            saveGrid(sid, model, modelView, desired, scope);
            saveToolbar(sid, model, modelView);
            saveRange(sid, model, modelView, desired);
            verify(app, created, desired, scope);
            return DwModelService.discover(created.viewId);
        } finally {
            WRITING.remove(target);
        }
    }

    private String createReport(String sid, String app, String title, String category, String formId) {
        JSONObject report = platform.call(sid, "CONSOLE_M_DW_BO_PROCESS_CREATE", params(
                "appId", app, "processGroupName", title, "processName", title, "groupName", category,
                "dwType", "2", "dwReportType", "1", "formModelId", formId,
                "type", "0", "isDw", "true", "initStepName", "默认"));
        String groupId = text(report.get("processGroupId"));
        if (groupId.isEmpty()) {
            throw new McpServiceException("DW_CREATE_NOT_VERIFIED", "平台未返回新建报表的数据窗口 ID");
        }
        return groupId;
    }

    private DataViewModel getView(String app, Creation created, String title) {
        DWModel model = DWCache.getInstance().getModel(app, created.groupId);
        DataViewModel view = model == null ? null : model.getViewById(created.viewId);
        if (view == null || !title.equals(view.getLabel())) {
            throw new McpServiceException("DW_READBACK_FAILED", "无法回读新建的数据窗口子视图: " + created.viewId);
        }
        return view;
    }

    private void saveGrid(String sid, Map<String, String> scope, DataViewModel view, JSONObject desired, String where) {
        String bo = desired.getString("boName");
        boolean workflow = desired.getBooleanValue("readOnlyForm");
        String ccId = view.getDatagrid().getId();
        Map<String, String> args = new LinkedHashMap<>(scope);
        args.putAll(params("ccId", ccId, "dataBaseConn", "", "dataSourceType", "bo",
                "dataSource", base64(bo), "sqlDataSourceType", "awsdf", "ccUUID", ""));
        Map<String, String> readColumns = new LinkedHashMap<>(args);
        readColumns.put("columnType", "1");
        JSONObject meta = platform.callEnvelope(sid, "CONSOLE_M_DW_DESIGN_DATAGRID_DATASOURCE_COLUMN_DATA_JSON", readColumns);
        JSONArray columns = gridColumns(meta, desired);
        JSONObject behavior = new JSONObject();
        behavior.put("behavior", workflow ? "openreadonlyform" : "");
        behavior.put("behaviorMobile", workflow ? "openreadonlyform" : "");
        behavior.put("target", workflow ? "blankwin" : "");
        behavior.put("title", workflow ? "单据详情" : "");
        String encoded = JavascriptEscape.escape(behavior.toJSONString());
        args.putAll(params("pageSize", desired.getString("pageSize"), "rowDefHeight", "35",
                "isMultiple", "0", "isShowNumberCol", "1", "showNumberColWidth", "48px",
                "numberCellTotal", "0", "freezeCols", "0", "wrap", "0", "nowrapTitle", "0", "customSet", "0", "isSelect", "0",
                "countSql", "", "extendSql", base64(where), "iDentifier", "_ID", "dataParams", "{}",
                "reportExtend", "{\"mergeRows\":\"0\",\"color\":\"green\",\"scheme\":\"normal\"}",
                "behavior", encoded, "behaviorTarget", behavior.getString("target"), "behaviorConfig", encoded, "column", columns.toJSONString()));
        JSONObject result = platform.call(sid, "CONSOLE_M_DW_DESIGN_DATAGRID_SAVE", args);
        if ("-1".equals(result.getString("ids"))) {
            throw new McpServiceException("DW_GRID_SAVE_FAILED", "平台拒绝绑定主表 BO: " + bo);
        }
    }

    private static JSONArray gridColumns(JSONObject meta, JSONObject desired) {
        Map<String, JSONObject> available = new LinkedHashMap<>();
        for (String group : Arrays.asList("gridData", "sysHideRows", "sysRows")) {
            JSONArray items = meta.getJSONArray(group);
            if (items != null) {
                for (int i = 0; i < items.size(); i++) {
                    JSONObject column = items.getJSONObject(i);
                    available.putIfAbsent(column.getString("COLUMN_FIELD"), column);
                }
            }
        }
        JSONObject sort = desired.getJSONObject("sort");
        JSONArray columns = new JSONArray();
        JSONArray chosen = desired.getJSONArray("columns");
        for (int i = 0; i < chosen.size(); i++) {
            JSONObject spec = chosen.getJSONObject(i);
            String field = spec.getString("field");
            JSONObject source = available.remove(field);
            if (source == null) {
                throw new McpServiceException("DW_COLUMN_NOT_FOUND", "设计器数据源未返回列: " + field);
            }
            JSONObject selected=gridColumn(source, spec.getString("label"), false, sort, columns.size());
            if (desired.containsKey("sumFields")) selected.put("COLUMN_ISCOUNT",String.valueOf(desired.getJSONArray("sumFields").contains(field)));
            columns.add(selected);
        }
        for (JSONObject column : available.values()) {
            if ("1".equals(column.getString("HANDLETYPE"))) {
                columns.add(gridColumn(column, column.getString("COLUMN_LABEL"), true, sort, columns.size()));
            }
        }
        return columns;
    }

    private static JSONObject gridColumn(JSONObject source, String label, boolean hidden, JSONObject sort, int index) {
        JSONObject column = new JSONObject(new LinkedHashMap<>(source));
        column.put("COLUMN_LABEL", label);
        column.put("COLUMN_ISHIDDEN", String.valueOf(hidden));
        column.put("BACKHIDE", hidden ? "1" : "0");
        column.put("COLUMN_SORT", sort.getString("field").equals(source.getString("COLUMN_FIELD"))
                ? sort.getString("direction") : "");
        column.put("COLUMN_EXPORT", "false");
        column.put("COLUMN_BEHAVIOR", "");
        column.put("COLUMN_BEHAVIORTARGET", "");
        column.put("ORDERINDEX", index);
        return column;
    }

    private void saveToolbar(String sid, Map<String, String> scope, DataViewModel view) {
        JSONArray buttons = new JSONArray();
        for (ButtonModel button : view.getToolbar().getButton()) {
            JSONObject entry = new JSONObject(true);
            String key = button.getRefbuttonid();
            entry.put("BID", button.getId());
            entry.put("BUTTON_ID", key);
            entry.put("ISSHOW", "refresh".equals(key));
            entry.put("SELECTSHOW", false);
            entry.put("MOBILESHOW", false);
            entry.put("CLS", text(button.getCls()));
            entry.put("CONFIG", text(button.getConfig()));
            entry.put("ORDERINDEX", button.getOrderindex());
            buttons.add(entry);
        }
        Map<String, String> args = new LinkedHashMap<>(scope);
        args.putAll(params("ccid", view.getToolbar().getId(), "buttons", buttons.toJSONString()));
        platform.call(sid, "CONSOLE_M_DW_DESIGN_BUTTON_SAVE", args);
    }

    private void saveRange(String sid, Map<String, String> scope, DataViewModel view, JSONObject desired) {
        String field = desired.getString("rangeField");
        if (field.isEmpty()) {
            return;
        }
        String label = field;
        JSONArray columns = desired.getJSONArray("columns");
        for (int i = 0; i < columns.size(); i++) {
            JSONObject column = columns.getJSONObject(i);
            if (field.equals(column.getString("field"))) {
                label = column.getString("label");
                break;
            }
        }
        JSONObject condition = rangeCondition(field, label);
        JSONObject conditions = new JSONObject();
        conditions.put("likeconditions", Collections.singletonList(condition));
        Map<String, String> args = new LinkedHashMap<>(scope);
        args.putAll(params("ccid", view.getSearcher().getId(), "conditions", base64(conditions.toJSONString())));
        platform.call(sid, "CONSOLE_M_DW_DESIGN_SEARCHER_SAVE", args);
    }

    static JSONObject rangeCondition(String field, String label) {
        JSONObject config = JSON.parseObject("{\"type\":\"range\",\"coui\":\"文本\",\"datas\":["
                + "{\"linkString\":\"\",\"Compare\":\">=\",\"UIDEFAULT\":\"\",\"width\":\"120\",\"ORDERINDEX\":1},"
                + "{\"linkString\":\"-\",\"Compare\":\"<=\",\"UIDEFAULT\":\"\",\"width\":\"120\",\"ORDERINDEX\":2}]}");
        JSONObject condition = new JSONObject(true);
        condition.putAll(params("FIELD", field, "LABEL", label, "RSHIP", "AND", "COMPARETYPE", "=", "UINAME", "NUMBER",
                "UICOMPONET", "范围", "UIDEFAULT", "", "UIREF", JavascriptEscape.escape(config.toJSONString()), "ID", "0"));
        condition.put("required", false);
        condition.put("ORDERINDEX", 1);
        return condition;
    }

    private void verify(String app, Creation created, JSONObject desired, String where) {
        DataViewModel view = getView(app, created, desired.getString("title"));
        DataGridModel grid = view.getDatagrid();
        List<String> actualColumns = new ArrayList<>();
        List<String> sums=new ArrayList<>();
        String sorted = "";
        for (ColumnModel column : DwModelService.sortedColumns(grid)) {
            if (!column.isIshidden() && !column.isBackHide()) {
                actualColumns.add(column.getField());
                if (column.isCount()) sums.add(column.getField());
            }
            if (!text(column.getSort()).isEmpty()) {
                sorted += column.getField() + ":" + column.getSort();
            }
        }
        JSONArray columns = desired.getJSONArray("columns");
        List<String> expectedColumns = new ArrayList<>();
        for (int i = 0; i < columns.size(); i++) {
            expectedColumns.add(columns.getJSONObject(i).getString("field"));
        }
        JSONObject sort = desired.getJSONObject("sort");
        List<LikeconditionModel> filters = view.getSearcher().getLikecondition();
        String range = desired.getString("rangeField");
        boolean sameRange = range.isEmpty() ? filters == null || filters.isEmpty()
                : filters != null && filters.size() == 1 && range.equals(filters.get(0).getField())
                        && "范围".equals(filters.get(0).getUicomponent());
        boolean workflow = desired.getBooleanValue("readOnlyForm");
        boolean sameAction = workflow ? JavascriptEscape.unescape(text(grid.getBehaviorConfig())).contains("openreadonlyform")
                : text(grid.getBehaviortarget()).isEmpty();
        DWModel model = DWCache.getInstance().getModel(app, created.groupId);
        if (desired.containsKey("sumFields") && (sums.size()!=desired.getJSONArray("sumFields").size() || !sums.containsAll(desired.getJSONArray("sumFields"))))
            throw new McpServiceException("DW_READBACK_MISMATCH","合计列保存后与计划不一致");
        if (model.getDwType() != (workflow ? 0 : 2) || !sameAction || !sameRange
                || !expectedColumns.equals(actualColumns) || !sorted.equalsIgnoreCase(sort.getString("field") + ":" + sort.getString("direction"))
                || !where.equals(text(grid.getExtendsql())) || !DwModelService.visibleButtons(view).equals(Collections.singletonList("refresh"))
                || !desired.getInteger("pageSize").equals(grid.getPagesize()) || !grid.getDatasource().equals("bo:" + desired.getString("boName"))) {
            throw new McpServiceException("DW_READBACK_MISMATCH", "数据窗口已写入，回读配置与计划不一致: " + created.viewId);
        }
    }

    private static String scope(JSONObject spec) {
        String bo = spec.getString("boName");
        List<String> conditions = new ArrayList<>();
        if (DwModelService.PROCESS.equals(spec.getString("viewType"))) {
            // BO 可能被多个流程复用，因此按实例所属流程组限定范围。
            conditions.add(bo + ".BINDID IN (SELECT ID FROM WFC_PROCESS WHERE PROCESSGROUPID = '"
                    + spec.getString("processGroupId") + "'" + (spec.getBooleanValue("normalEndOnly") ? " AND CONTROLSTATE = 'end'" : "") + ")");
            if (spec.getBooleanValue("finishedOnly")) {
                conditions.add(bo + ".ISEND = 1");
            }
        }
        if (spec.containsKey("requiredValueField")) {
            String field=spec.getString("requiredValueField");
            if (!field.matches("[A-Z][A-Z0-9_]*")) throw new McpServiceException("INVALID_ARGUMENT","字段名无效");
            conditions.add(bo+"."+field+" IS NOT NULL AND "+bo+"."+field+" <> ''");
        }
        JSONArray ids = spec.getJSONArray("instanceIds");
        if (!ids.isEmpty()) {
            conditions.add(bo + ".BINDID IN ('" + String.join("','", ids.toJavaList(String.class)) + "')");
        }
        return String.join(" AND ", conditions);
    }

    static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static String text(Object value) {
        return ModelPlanService.text(value);
    }

    static Map<String, String> params(String... pairs) {
        Map<String, String> value = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            value.put(pairs[i], pairs[i + 1]);
        }
        return value;
    }
}
