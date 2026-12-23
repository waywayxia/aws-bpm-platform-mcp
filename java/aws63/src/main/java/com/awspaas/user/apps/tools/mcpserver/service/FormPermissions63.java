package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.form.design.model.FormItemModel;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** 6.3 stores operatingAuthorization as JSON text keyed by form and form-item IDs. */
final class FormPermissions63 {
    private FormPermissions63() {}
    static void validateTasks(JSONObject input) {
        if (input.containsKey("fieldAccess")) throw invalid("请在 tasks[] 人工节点设置 fieldAccess");
        walk(input.getJSONArray("tasks"), input.getString("formId"));
    }
    private static void walk(JSONArray tasks, String fallback) {
        if(tasks==null)return;
        for(Object v:tasks) if(v instanceof JSONObject) {
            JSONObject task=(JSONObject)v;
            if(task.containsKey("formPermissions")) {
                String id=ModelPlanService.text(task.get("formId"));
                if (task.containsKey("signalWait")) throw invalid("仅人工任务支持formPermissions");
                forTask(id.isEmpty()?fallback:id,task);
            }
            if (task.containsKey("fieldAccess")) {
                if (task.containsKey("signalWait")) throw invalid("仅人工节点可配置 fieldAccess");
                String id = ModelPlanService.text(task.get("formId"));
                FieldAccess63.forTask(id.isEmpty() ? fallback : id, task);
            }
            JSONObject route = task.getJSONObject("route");
            if (route != null && "formUser".equals(route.getString("type"))) {
                if (task.containsKey("signalWait")) throw invalid("仅人工节点可配置 formUser");
                String id = ModelPlanService.text(task.get("formId"));
                AddressPicker63.route(id.isEmpty() ? fallback : id, route);
            }
            JSONObject branch=task.getJSONObject("branch");
            if(branch!=null && branch.getJSONArray("paths")!=null)
                for(Object p:branch.getJSONArray("paths"))walk(((JSONObject)p).getJSONArray("tasks"),fallback);
        }
    }
    static JSONArray forTask(String id,JSONObject task) {
        return forTask(id,task,new JSONArray());
    }
    static JSONArray forTask(String id, JSONObject task, JSONArray exchanges) {
        if(id==null || id.trim().isEmpty() || !(task.get("formPermissions") instanceof JSONObject)) throw invalid("需要有效formId和formPermissions对象");
        Map<String,String> gridIds=new LinkedHashMap<>();
        Map<String,FormItemModel> items=new HashMap<>();
        for(FormItemModel item:FormSourceService.FormCacheHolder.subItems(id)) {
            BOModel bo=BOCache.getInstance().getModel(item.getBoModelId());
            if(bo==null || bo.isDeleted() || gridIds.put(bo.getName().toUpperCase(Locale.ROOT),item.getId())!=null)
                throw invalid("子表BO不存在或重复，无法唯一定位");
            items.put(item.getId(),item);
        }
        JSONArray permissions=compile(id,gridIds,effectivePermissions(task),exchanges);
        for (Object value : exchanges) {
            JSONObject action=(JSONObject)value;
            FormItemModel item=items.get(action.getString("sourceId"));
            String setting=item.getGridSetting();
            if (setting==null || !setting.trim().startsWith("{") || !"grid".equals(JSON.parseObject(setting).getString("renderType")))
                throw invalid("复制、Excel 操作仅支持已绑定的 Ajax 子表");
            if ("Copy".equals(action.getString("actionType"))) {
                BOModel bo=BOCache.getInstance().getModel(item.getBoModelId());
                if (bo.getBoItems()==null || bo.getBoItems().stream().noneMatch(f -> f!=null && !f.isDeleted() && f.isCopy()))
                    throw invalid("子表 BO 未启用任何可复制字段");
            }
        }
        return permissions;
    }
    static JSONObject effectivePermissions(JSONObject task) {
        JSONObject spec = task.getJSONObject("formPermissions");
        // When a field allowlist explicitly asks for edits, 6.3 also needs the main form switch.
        // Keep older grids-only payloads unchanged. Never override an explicit readonly flag.
        if (spec.containsKey("grids") && !spec.containsKey("readonly") && task.get("fieldAccess") instanceof JSONObject) {
            Object editable = task.getJSONObject("fieldAccess").get("editable");
            if (editable instanceof JSONArray && !((JSONArray) editable).isEmpty()) {
                JSONObject copy = new JSONObject(true);
                copy.putAll(spec);
                copy.put("readonly", false);
                return copy;
            }
        }
        return spec;
    }
    static JSONArray compile(String form,Map<String,String> gridIds,JSONObject spec) {
        return compile(form,gridIds,spec,new JSONArray());
    }
    static JSONArray compile(String form,Map<String,String> gridIds,JSONObject spec,JSONArray exchanges) {
        if(spec.isEmpty() || !Arrays.asList("readonly","grids").containsAll(spec.keySet())) throw invalid("仅支持readonly、grids");
        JSONObject group=new JSONObject(true);group.put("mainFormID",form);
        boolean readonly=flag(spec,"readonly",false);
        if(spec.containsKey("readonly")) {
            JSONObject main=new JSONObject(true);
            for(String k:Arrays.asList("isFormDataAdd","isFormDataModify","isFormDataRemove"))main.put(k,!readonly);
            main.put("isFormDataSnapshot",false);main.put("isFormDataSnapshotList",false);
            main.put("isSaveRequired",true);main.put("isEditSecurity",false);group.put(form,main);
        }
        if(readonly) for(String grid:gridIds.values())group.put(grid,flags(false,false,false,false));
        if(spec.containsKey("grids")) {
            if(!(spec.get("grids") instanceof JSONArray) || spec.getJSONArray("grids").isEmpty())throw invalid("grids需为非空数组");
            Set<String> seen=new HashSet<>();
            for(Object v:spec.getJSONArray("grids")) {
                if(!(v instanceof JSONObject))throw invalid("子表权限必须为对象");
                JSONObject row=(JSONObject)v;
                if(!Arrays.asList("boName","add","remove","reference","saveMainBeforeAdd","copy","importExcel","exportExcel").containsAll(row.keySet()))throw invalid("未知子表权限键");
                String name=ModelPlanService.text(row.get("boName")).toUpperCase(Locale.ROOT);
                if(!gridIds.containsKey(name)||!seen.add(name))throw invalid("子表不存在或重复："+name);
                boolean add=flag(row,"add",false),remove=flag(row,"remove",false),ref=flag(row,"reference",false);
                boolean copy=flag(row,"copy",false),imp=flag(row,"importExcel",false),exp=flag(row,"exportExcel",false);
                if (readonly && (copy||imp||exp)) throw invalid("本版不在只读节点启用子表复制或 Excel 操作");
                if ((copy||imp) && !add) throw invalid("复制或导入需要显式启用子表 add");
                String itemId=gridIds.get(name);
                if (copy) exchange(exchanges,itemId,"Copy","Record");
                if (imp) exchange(exchanges,itemId,"Import","Excel");
                if (exp) exchange(exchanges,itemId,"Export","Excel");
                if(readonly&&(add||remove||ref))throw invalid("只读节点不能放开子表操作");
                group.put(gridIds.get(name),flags(add,remove,ref,flag(row,"saveMainBeforeAdd",false)));
            }
        }
        JSONArray result=new JSONArray();result.add(group);return result;
    }
    private static void exchange(JSONArray actions,String itemId,String action,String type) {
        JSONObject entry=new JSONObject(true);
        entry.put("id",""); entry.put("sourceId",itemId);
        entry.put("actionType",action); entry.put("exchangeType",type);
        actions.add(entry);
    }
    private static JSONObject flags(boolean add,boolean remove,boolean ref,boolean save) {
        JSONObject flags=new JSONObject(true);flags.put("isFormDataAdd",add);flags.put("isFormDataRemove",remove);
        flags.put("isFIRefBtn",ref);flags.put("isFISaveMainWhenAdded",save);return flags;
    }
    private static boolean flag(JSONObject o,String k,boolean fallback) {
        if(!o.containsKey(k))return fallback;
        if(!(o.get(k) instanceof Boolean))throw invalid(k+"必须是布尔值");return o.getBooleanValue(k);
    }
    private static McpServiceException invalid(String msg){return new McpServiceException("INVALID_FORM_PERMISSIONS",msg);}
}
