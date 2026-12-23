package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.dw.design.cache.DWCache;
import com.actionsoft.bpms.dw.design.web.DesignConfigDataGrid;
import com.actionsoft.bpms.dw.design.model.DWModel;
import com.actionsoft.bpms.dw.design.model.awsdw.DataViewModel;
import com.actionsoft.bpms.dw.design.model.awsdw.dataView.DataGridModel;
import com.actionsoft.bpms.dw.design.model.awsdw.dataView.datagrid.ColumnModel;
import com.actionsoft.bpms.dw.design.model.awsdw.dataView.searcher.LikeconditionModel;
import com.actionsoft.bpms.util.JavascriptEscape;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Applies presentation changes to a specific existing 6.3 common BO view. */
final class DwUpdateService {
    private static final String COLUMN_DATA = "CONSOLE_M_DW_DESIGN_DATAGRID_DATASOURCE_COLUMN_DATA_JSON";

    private DwUpdateService() { }

    static JSONObject plan(String id, Object request) {
        DWModel window = DWCache.getInstance().getModelByDwViewId(id);
        DataViewModel view = window == null ? null : window.getViewById(id);
        if (view == null) {
            throw new McpServiceException("MODEL_NOT_FOUND", "数据窗口子视图不存在: " + id);
        }
        String source = view.getDatagrid() == null ? "" : raw(view.getDatagrid().getDatasource());
        if (!((window.getDwType() == 0 && view.getDwReportType() == 0) || (window.getDwType() == 2 && view.getDwReportType() == 1))
                || !"com.actionsoft.bpms.dw.design.dataview.CommonDataView".equals(view.getImplClassName())
                || !source.startsWith("bo:") || view.getSearcher() == null) {
            throw invalid("该更新只适用于普通 BO 报表或流程子视图");
        }
        BOModel bo = BOCache.getInstance().getModelByEntityName(source.substring(3));
        if (bo == null || bo.isDeleted()) {
            throw invalid("原视图的数据源 BO 不可读");
        }
        Map<String, JSONObject> fields = DwModelService.fields(bo);
        JSONObject spec = resolve(view, request, fields);
        spec.put("sourceChecksum", ModelSnapshotService.checksum(fields));
        spec.put("dwViewId", id);
        spec.put("processGroupId", window.getProcessGroupId());
        spec.put("appId", window.getAppId());
        spec.put("title", view.getLabel());
        spec.put("windowTitle", window.getProcessGroupName());
        spec.put("configurationChecksum", ModelSnapshotService.checksum(JSON.toJSON(view)));
        return spec;
    }

    static JSONObject resolve(DataViewModel view, Object request, Map<String, JSONObject> available) {
        if (!(request instanceof Map) || ((Map<?, ?>) request).isEmpty()) {
            throw invalid("至少指定 columns、rangeField 或 sort 中的一项");
        }
        Map<?, ?> patch = (Map<?, ?>) request;
        for (Object key : patch.keySet()) {
            if (!Arrays.asList("columns", "sort", "rangeField").contains(key) || patch.get(key) == null) {
                throw invalid("不支持的 DW UPDATE 参数或空值: " + key);
            }
        }
        JSONObject before = settings(view);
        JSONObject target = JSON.parseObject(before.toJSONString());
        if (patch.containsKey("columns")) {
            List<String> columns = DwModelService.strings(patch.get("columns"), "columns");
            Set<String> names = new LinkedHashSet<>();
            for (String field : columns) {
                String name = field.toUpperCase(Locale.ROOT);
                JSONObject info = available.get(name);
                if (info == null || !DwModelService.simpleType(info.getString("type")) || !names.add(name)) {
                    throw invalid("未知、重复或非基础类型的显示列: " + name);
                }
            }
            if (names.isEmpty()) {
                throw invalid("columns 至少需要一列");
            }
            target.put("columns", new ArrayList<>(names));
        }
        List<String> visible = target.getJSONArray("columns").toJavaList(String.class);
        if (patch.containsKey("rangeField")) {
            if (!(patch.get("rangeField") instanceof String)) {
                throw invalid("rangeField 需要字段名，空字符串表示移除区间筛选");
            }
            String range = ((String) patch.get("rangeField")).trim().toUpperCase(Locale.ROOT);
            if (!range.isEmpty() && (!available.containsKey(range) || !"NUMBER".equals(available.get(range).getString("type")))) {
                throw invalid("rangeField 需要数值列: " + range);
            }
            if (!range.equals(before.getString("rangeField"))) {
                LikeconditionModel existing = rangeFilter(view);
                if (!range.isEmpty() && view.getSearcher().getLikecondition() != null
                        && view.getSearcher().getLikecondition().stream().anyMatch(c -> c != existing && range.equals(c.getField()))) {
                    throw invalid("该字段已有另一项查询条件: " + range);
                }
                if (existing != null && (existing.isRequired() || !raw(existing.getSecurity()).isEmpty()
                        || !raw(existing.getEvent()).isEmpty() || !raw(existing.getUidefault()).isEmpty())) {
                    throw invalid("已有区间查询含必填、权限、事件或默认值，请在设计器调整");
                }
            }
            target.put("rangeField", range);
        }
        if (patch.containsKey("sort")) {
            Object changes = patch.get("sort");
            if (!(changes instanceof Map) || ((Map<?, ?>) changes).isEmpty()) {
                throw invalid("sort 至少指定 field 或 direction");
            }
            JSONObject sort = new JSONObject(new LinkedHashMap<>(before.getJSONObject("sort")));
            for (Map.Entry<?, ?> entry : ((Map<?, ?>) changes).entrySet()) {
                if (!(entry.getValue() instanceof String) || ((String) entry.getValue()).trim().isEmpty()) {
                    throw invalid("sort 的字段和方向需要非空字符串");
                }
                sort.put(String.valueOf(entry.getKey()), entry.getValue());
            }
            target.put("sort", DwModelService.sort(sort, DwModelService.CREATED_AT, visible));
        }
        String range = target.getString("rangeField");
        String sortField = target.getJSONObject("sort").getString("field");
        if (!range.isEmpty() && !visible.contains(range) && (patch.containsKey("rangeField") || patch.containsKey("columns"))) {
            throw invalid("显示列缺少区间查询字段，请同时调整 rangeField: " + range);
        }
        if (sortField != null && !DwModelService.CREATED_AT.equals(sortField) && !visible.contains(sortField)
                && (patch.containsKey("sort") || patch.containsKey("columns"))) {
            throw invalid("显示列缺少排序字段，请同时调整 sort: " + sortField);
        }
        DataGridModel grid = view.getDatagrid();
        if (!before.get("columns").equals(target.get("columns")) && !raw(grid.getMultiHeader()).isEmpty()) {
            throw invalid("该视图有多级表头，请在设计器调整列顺序");
        }
        if (!before.get("sort").equals(target.get("sort")) && grid.getOrderList() != null && !grid.getOrderList().isEmpty()) {
            throw invalid("该视图有独立排序方案，请在设计器修改排序");
        }
        JSONObject spec = new JSONObject(true);
        spec.put("before", before);
        spec.put("target", target);
        return spec;
    }

    static JSONObject checked(String id, JSONObject stored, String expectedChecksum) {
        JSONObject spec = stored == null ? null : stored.getJSONObject("desired");
        if (spec == null || !id.equals(spec.getString("dwViewId")) || !ModelSnapshotService.checksum(spec).equals(expectedChecksum)) {
            throw new McpServiceException("INVALID_PLAN_CONTENT", "视图更新计划与目标 ID 或摘要不一致");
        }
        JSONObject current = plan(id, stored.get("requested"));
        if (!ModelSnapshotService.checksum(current).equals(expectedChecksum)) {
            throw new McpServiceException("STALE_BASELINE", "原视图或数据源已变化，请重新生成计划");
        }
        return spec;
    }

    static JSONObject settings(DataViewModel view) {
        List<String> visible = new ArrayList<>();
        JSONObject sort = new JSONObject(true);
        for (ColumnModel col : DwModelService.sortedColumns(view.getDatagrid())) {
            if (!col.isBackHide() && !col.isIshidden()) {
                visible.add(col.getField());
            }
            if (!raw(col.getSort()).isEmpty()) {
                if (!"asc".equalsIgnoreCase(col.getSort()) && !"desc".equalsIgnoreCase(col.getSort())) {
                    throw invalid("该视图的排序方向无法识别: " + col.getField());
                }
                if (!sort.isEmpty()) {
                    throw invalid("该视图使用多字段排序，请在设计器调整");
                }
                sort.put("field", col.getField());
                sort.put("direction", col.getSort().toLowerCase(Locale.ROOT));
            }
        }
        LikeconditionModel range = rangeFilter(view);
        JSONObject value = new JSONObject(true);
        value.put("columns", visible);
        value.put("sort", sort);
        value.put("rangeField", range == null ? "" : range.getField());
        return value;
    }

    private static LikeconditionModel rangeFilter(DataViewModel view) {
        LikeconditionModel result = null;
        if (view.getSearcher().getLikecondition() != null) {
            for (LikeconditionModel filter : view.getSearcher().getLikecondition()) {
                if ("范围".equals(filter.getUicomponent()) && "NUMBER".equalsIgnoreCase(filter.getUiname())) {
                    if (result != null) {
                        throw invalid("已有多个数值区间查询，请在设计器选择要修改的查询");
                    }
                    result = filter;
                }
            }
        }
        return result;
    }

    static ModelSnapshot apply(PlatformCmdClient platform, String sid, JSONObject spec, DwDesignService.Creation write) {
        String app = spec.getString("appId");
        write.groupId = spec.getString("processGroupId");
        write.viewId = spec.getString("dwViewId");
        DataViewModel view = view(app, write);
        if (!spec.getString("configurationChecksum").equals(ModelSnapshotService.checksum(JSON.toJSON(view)))) {
            throw new McpServiceException("STALE_BASELINE", "子视图已变化，请重新生成计划");
        }
        JSONObject before = spec.getJSONObject("before");
        JSONObject target = spec.getJSONObject("target");
        boolean editGrid = !before.get("columns").equals(target.get("columns")) || !before.get("sort").equals(target.get("sort"));
        boolean editRange = !before.get("rangeField").equals(target.get("rangeField"));
        Map<String, String> scope = DwDesignService.params("appId", app, "processGroupId", write.groupId,
                "dwViewId", write.viewId, "processGroupName", spec.getString("windowTitle"));
        String preserved = preserved(view, editGrid, editRange);
        String beforeRangeWrite = editGrid && editRange ? preserved(view, true, false) : preserved;
        Map<String, String> originalColumns = columnSettings(DwModelService.sortedColumns(view.getDatagrid()));
        LikeconditionModel originalRange = rangeFilter(view);
        String originalRangeProperties = filterProperties(originalRange);
        if (editGrid) {
            DataGridModel grid = view.getDatagrid();
            Map<String, String> args = gridArgs(scope, view);
            args.put("columnType", "0");
            JSONObject current = platform.callEnvelope(sid, COLUMN_DATA, args);
            args.put("columnType", "1");
            JSONObject available = platform.callEnvelope(sid, COLUMN_DATA, args);
            args.remove("columnType");
            JSONArray patched = patchColumns(current, available, grid, target);
            String columnJson = patched.toJSONString();
            // The designer reconstructs ColumnModel instances. Check its own parser before any write.
            Map<String, String> roundTrip = columnSettings(DesignConfigDataGrid.getColumnJsonArrayToHash(columnJson));
            if (!roundTrip.entrySet().containsAll(originalColumns.entrySet())) {
                throw invalid("设计器保存会改变已有列属性，更新已停止");
            }
            args.put("column", columnJson);
            write.writeStarted = true;
            JSONObject saved = platform.call(sid, "CONSOLE_M_DW_DESIGN_DATAGRID_SAVE", args);
            if ("-1".equals(saved.getString("ids"))) {
                throw new McpServiceException("DW_GRID_SAVE_FAILED", "平台拒绝保存数据窗口列");
            }
            view = view(app, write);
            JSONObject gridSettings = settings(view);
            if (!gridSettings.get("columns").equals(target.get("columns")) || !gridSettings.get("sort").equals(target.get("sort"))
                    || !beforeRangeWrite.equals(preserved(view, true, false))
                    || !columnSettings(DwModelService.sortedColumns(view.getDatagrid())).entrySet().containsAll(originalColumns.entrySet())) {
                throw new McpServiceException("DW_READBACK_MISMATCH", "表格保存后，列、排序或原有配置未通过回读: " + write.viewId);
            }
        }
        if (editRange) {
            Map<String, String> args = new LinkedHashMap<>(scope);
            String command = rangeCommand(view, target.getString("rangeField"), args);
            write.writeStarted = true;
            platform.call(sid, command, args);
            view = view(app, write);
        }
        LikeconditionModel savedRange = rangeFilter(view);
        boolean sameRangeProperties = !editRange || savedRange == null || (originalRange != null
                ? originalRangeProperties.equals(filterProperties(savedRange))
                : standardRange(savedRange));
        if (!sameRangeProperties || !settings(view).equals(target) || !preserved.equals(preserved(view, editGrid, editRange))
                || (editRange && !columnSettings(DwModelService.sortedColumns(view.getDatagrid())).entrySet().containsAll(originalColumns.entrySet()))) {
            throw new McpServiceException("DW_READBACK_MISMATCH", "回读的列、筛选、排序或原有配置与计划不一致: " + write.viewId);
        }
        return DwModelService.discover(write.viewId);
    }

    static String rangeCommand(DataViewModel view, String field, Map<String, String> args) {
        LikeconditionModel old = rangeFilter(view);
        args.put("ccid", view.getSearcher().getId());
        JSONObject wrapper = new JSONObject(true);
        if (field.isEmpty()) {
            if (old == null || raw(old.getId()).isEmpty()) {
                throw invalid("原区间查询已变化，请重新规划");
            }
            JSONObject id = new JSONObject(true);
            id.put("ID", old.getId());
            wrapper.put("likeconditions", Collections.singletonList(id));
            args.put("conditions", wrapper.toJSONString());
            return "CONSOLE_M_DW_DESIGN_SEARCHER_REMOVE";
        }
        ColumnModel col = DwModelService.sortedColumns(view.getDatagrid()).stream()
                .filter(c -> field.equals(c.getField())).findFirst()
                .orElseThrow(() -> invalid("无法回读区间字段: " + field));
        JSONObject condition = DwDesignService.rangeCondition(field, col.getLabel());
        if (old != null) {
            condition.put("ID", old.getId());
            condition.put("ORDERINDEX", old.getOrderindex());
            condition.put("RSHIP", old.getRelationship());
            condition.put("COMPARETYPE", old.getComparetype());
            condition.put("UIREF", JavascriptEscape.escape(raw(old.getUiref())));
        } else if (view.getSearcher().getLikecondition() != null) {
            int next = view.getSearcher().getLikecondition().stream()
                    .mapToInt(c -> c.getOrderindex() == null ? 0 : c.getOrderindex()).max().orElse(0) + 1;
            condition.put("ORDERINDEX", next);
        }
        wrapper.put("likeconditions", Collections.singletonList(condition));
        args.put("conditions", DwDesignService.base64(wrapper.toJSONString()));
        return "CONSOLE_M_DW_DESIGN_SEARCHER_SAVE";
    }

    private static DataViewModel view(String app, DwDesignService.Creation write) {
        DWModel window = DWCache.getInstance().getModel(app, write.groupId);
        DataViewModel result = window == null ? null : window.getViewById(write.viewId);
        if (result == null) {
            throw new McpServiceException("MODEL_NOT_FOUND", "数据窗口子视图不存在: " + write.viewId);
        }
        return result;
    }

    static Map<String, String> gridArgs(Map<String, String> scope, DataViewModel view) {
        DataGridModel g = view.getDatagrid();
        Map<String, String> args = new LinkedHashMap<>(scope);
        args.putAll(DwDesignService.params("ccId", g.getId(), "dataSourceType", "bo", "sqlDataSourceType", "awsdf", "ccUUID", "",
                "dataSource", DwDesignService.base64(g.getDatasource().substring(3)), "dataBaseConn", raw(g.getDataBaseConn()),
                "pageSize", String.valueOf(g.getPagesize()), "rowDefHeight", String.valueOf(g.getRowDefHeight()),
                "isMultiple", flag(g.getIsmultiple()), "isShowNumberCol", flag(g.getIsshownumbercol()),
                "showNumberColWidth", raw(g.getShownumbercolwidth()), "numberCellTotal", flag(g.isNumberCellTotal()),
                "freezeCols", String.valueOf(g.getFreezeCols()), "wrap", flag(g.isWrap()), "nowrapTitle", flag(g.isNowrapTitle()),
                "customSet", flag(g.isCustomSet()), "isSelect", flag(g.isSelect()), "countSql", DwDesignService.base64(raw(g.getCountSql())),
                "extendSql", DwDesignService.base64(raw(g.getExtendsql())), "iDentifier", raw(g.getIdentifier()),
                "behavior", raw(g.getRefbehaviorid()), "behaviorTarget", raw(g.getBehaviortarget()), "behaviorConfig", raw(g.getBehaviorConfig()),
                "reportExtend", JavascriptEscape.unescape(raw(view.getReportSetting())), "dataParams", raw(view.getDataParams())));
        return args;
    }

    static JSONArray patchColumns(JSONObject configured, JSONObject available, DataGridModel grid, JSONObject target) {
        Map<String, JSONObject> current = catalog(configured);
        Map<String, JSONObject> candidates = catalog(available);
        Set<String> existing = new LinkedHashSet<>();
        for (ColumnModel col : DwModelService.sortedColumns(grid)) {
            JSONObject row = current.get(col.getField());
            if (row == null || !existing.add(col.getField()) || (!raw(row.getString("COLUMN_ID")).isEmpty()
                    && !raw(col.getId()).equals(row.getString("COLUMN_ID")))) {
                throw invalid("设计器列与配置基线不一致: " + col.getField());
            }
            JSONObject saved = new JSONObject(new LinkedHashMap<>(row));
            saved.put("COLUMN_ID", col.getId());
            saved.put("COLUMN_LABEL", col.getLabel());
            saved.put("COLUMN_ACTION", col.getColumnAction());
            saved.put("COLUMN_ISREQUIRED", col.getRequired());
            saved.put("COLUMN_SECURITY", col.getSecurity());
            saved.put("COLUMN_SECURITYLEVEL", col.getSecurityLevel());
            current.put(col.getField(), saved);
        }
        List<String> visible = target.getJSONArray("columns").toJavaList(String.class);
        Set<String> order = new LinkedHashSet<>(visible);
        order.addAll(existing);
        JSONObject sort = target.getJSONObject("sort");
        if (sort.containsKey("field")) {
            order.add(sort.getString("field"));
        }
        JSONArray result = new JSONArray();
        for (String name : order) {
            JSONObject source = existing.contains(name) ? current.get(name) : candidates.get(name);
            if (source == null) {
                throw invalid("设计器数据源缺少列: " + name);
            }
            JSONObject col = new JSONObject(new LinkedHashMap<>(source));
            if (!existing.contains(name)) {
                col.put("COLUMN_EXPORT", "false");
            }
            boolean show = visible.contains(name);
            boolean wasVisible = !col.getBooleanValue("COLUMN_ISHIDDEN") && !col.getBooleanValue("BACKHIDE");
            if (!existing.contains(name) || show != wasVisible) {
                col.put("COLUMN_ISHIDDEN", String.valueOf(!show));
                col.put("BACKHIDE", !show && "1".equals(col.getString("HANDLETYPE")) ? "1" : "0");
            }
            col.put("COLUMN_SORT", name.equals(sort.getString("field")) ? sort.getString("direction") : "");
            col.put("ORDERINDEX", result.size());
            result.add(col);
        }
        return result;
    }

    private static Map<String, JSONObject> catalog(JSONObject data) {
        Map<String, JSONObject> rows = new LinkedHashMap<>();
        for (String group : Arrays.asList("gridData", "sysHideRows", "sysRows")) {
            JSONArray list = data.getJSONArray(group);
            if (list != null) {
                for (int i = 0; i < list.size(); i++) {
                    JSONObject row = list.getJSONObject(i);
                    rows.putIfAbsent(row.getString("COLUMN_FIELD"), row);
                }
            }
        }
        return rows;
    }

    private static String filterProperties(LikeconditionModel filter) {
        if (filter == null) {
            return "";
        }
        JSONObject json = (JSONObject) JSON.toJSON(filter);
        json.remove("field");
        json.remove("label");
        return ModelSnapshotService.checksum(json);
    }

    private static boolean standardRange(LikeconditionModel filter) {
        JSONObject expected = DwDesignService.rangeCondition(filter.getField(), filter.getLabel());
        String ref = JavascriptEscape.unescape(expected.getString("UIREF"));
        return "=".equals(filter.getComparetype()) && !filter.isRequired()
                && raw(filter.getSecurity()).isEmpty() && JSON.parseObject(ref).equals(JSON.parseObject(filter.getUiref()));
    }

    static Map<String, String> columnSettings(List<ColumnModel> columns) {
        Map<String, String> value = new LinkedHashMap<>();
        for (ColumnModel c : columns) {
            JSONObject json = (JSONObject) JSON.toJSON(c);
            for (String key : Arrays.asList("sort", "orderindex", "ishidden", "backHide")) {
                json.remove(key);
            }
            value.put(c.getField(), ModelSnapshotService.checksum(json));
        }
        return value;
    }

    static String preserved(DataViewModel view, boolean editGrid, boolean editRange) {
        JSONObject json = (JSONObject) JSON.toJSON(view);
        if (editGrid) {
            json.getJSONObject("datagrid").remove("column");
        }
        if (editRange) {
            JSONObject searcher = json.getJSONObject("searcher");
            JSONArray conditions = searcher.getJSONArray("likecondition");
            if (conditions != null) {
                conditions.removeIf(value -> {
                    JSONObject item = (JSONObject) value;
                    return "范围".equals(item.getString("uicomponent")) && "NUMBER".equalsIgnoreCase(item.getString("uiname"));
                });
            } else {
                searcher.put("likecondition", new JSONArray());
            }
        }
        return ModelSnapshotService.checksum(json);
    }

    private static McpServiceException invalid(String message) {
        return new McpServiceException("INVALID_DW_SPEC", message);
    }

    private static String raw(String value) { return value == null ? "" : value; }
    private static String flag(boolean value) { return value ? "1" : "0"; }
}
