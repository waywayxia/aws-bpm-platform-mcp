package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.dw.design.cache.DWCache;
import com.actionsoft.bpms.dw.design.model.DWModel;
import com.actionsoft.bpms.dw.design.model.awsdw.*;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.bpms.util.JavascriptEscape;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.*;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import java.util.*;

/** Native 7 JSON designer save, with explicit form binding and preserved sibling views. */
public final class Dw7DesignService {
    private final PlatformCmdClient platform=new PlatformCmdClient();
    static final String COMMON="com.actionsoft.bpms.dw.design.dataview.CommonDataView|普通视图";
    static final Set<String> UPDATES=Set.of("columns","sort","rangeField","pageSize","sumFields");
    static Map<String,String> designerParams(JSONObject spec,String group,boolean process) {
        Map<String,String> params=new LinkedHashMap<>();
        params.put("appId",spec.getString("appId"));
        params.put("processGroupId",group);
        params.put("processGroupName",spec.getString("windowTitle"));
        params.put("title",spec.getString("windowTitle"));
        params.put("categoryName",spec.getString("categoryName"));
        params.put("isCreate","true");
        if(!process)params.put("mutualType","table");
        return params;
    }
    static int newWindowType(boolean process){return process?0:1;}
    static boolean supportedWindowType(int type){return type==0||type==1||type==2;}
    static class Write {String groupId="",viewId="",entityModelId="";boolean started;}
    public static void requireAdmin(UserContext user){if(!SDK.getPermAPI().isSystemAdministrator(user.getUID()))throw new McpServiceException("FORBIDDEN","数据视图建模需要管理员会话");}
    static int pageSize(Object value){if(value==null)return 15;String v=String.valueOf(value);if(!v.matches("[1-9][0-9]?|100"))throw invalid("pageSize为1至100");return Integer.parseInt(v);}
    static String id(){return "obj_"+UUID.randomUUID().toString().replace("-","");}
    static String windowChecksum(DWModel model){JSONObject j=(JSONObject)JSON.toJSON(model);j.remove("updateTime");j.remove("updateUser");j.remove("signature");j.remove("dependencyModelSet");return ModelSnapshotService.checksum(j);}
    static DWModel window(String viewId){DWModel w=DWCache.getInstance().getModelByDwViewId(viewId);if(w==null||w.getViewById(viewId)==null)throw new McpServiceException("MODEL_NOT_FOUND","数据视图不存在: "+viewId);return w;}
    static JSONObject updatePlan(String viewId,Object value){
        if(!(value instanceof Map<?,?> patch)||patch.isEmpty())throw invalid("UPDATE至少传columns/rangeField/sort/pageSize/sumFields之一");
        for(Object k:patch.keySet())if(!UPDATES.contains(String.valueOf(k))||patch.get(k)==null)throw invalid("不支持的DW更新参数或空值: "+k);
        DWModel w=window(viewId);JSONObject view=(JSONObject)JSON.toJSON(w.getViewById(viewId));assertSimple(w,view);
        String boName=view.getJSONObject("datagrid").getString("datasource").substring(3);BOModel bo=BOCache.getInstance().getModelByEntityName(boName);if(bo==null)throw invalid("源BO不存在");
        Map<String,JSONObject> available=DwModelService.fields(bo);JSONObject before=settings(view),target=JSON.parseObject(before.toJSONString());
        if(patch.containsKey("columns")) {
            List<String> requested=DwModelService.strings(patch.get("columns"),"columns");Set<String> columns=new LinkedHashSet<>();
            for(String field:requested){field=field.toUpperCase(Locale.ROOT);if(!available.containsKey(field)||!DwModelService.simpleType(available.get(field).getString("type"))||!columns.add(field))throw invalid("未知、重复或非基础类型的列: "+field);}
            if(columns.isEmpty())throw invalid("columns至少一列");target.put("columns",new JSONArray(new ArrayList<Object>(columns)));
        }
        List<String> visible=target.getJSONArray("columns").toJavaList(String.class);
        if(patch.containsKey("rangeField")){if(!(patch.get("rangeField") instanceof String))throw invalid("rangeField是字符串，空串表示清除");String field=String.valueOf(patch.get("rangeField")).toUpperCase(Locale.ROOT);if(!field.isEmpty()&&(!visible.contains(field)||!"NUMBER".equals(available.getOrDefault(field,new JSONObject()).getString("type"))))throw invalid("rangeField须为可见数字列");target.put("rangeField",field);}
        if(!target.getString("rangeField").isEmpty()&&!visible.contains(target.getString("rangeField")))throw invalid("隐藏区间字段时需更换或清空rangeField");
        if(patch.containsKey("sort")) {
            if(!(patch.get("sort") instanceof Map<?,?> sort)||sort.isEmpty())throw invalid("sort至少提供field或direction");
            JSONObject merged=JSON.parseObject(before.getJSONObject("sort").toJSONString());sort.forEach((k,v)->merged.put(String.valueOf(k),v));target.put("sort",DwModelService.sort(merged,merged.getString("field"),visible));
        } else DwModelService.sort(target.getJSONObject("sort"),target.getJSONObject("sort").getString("field"),visible);
        if(patch.containsKey("pageSize"))target.put("pageSize",pageSize(patch.get("pageSize")));
        if(patch.containsKey("sumFields")){
            List<String> numeric=visible.stream().filter(k->"NUMBER".equals(available.get(k).get("type"))).toList();
            target.put("sumFields",DwModelService.totals(patch.get("sumFields"),numeric));
        }
        JSONObject resolved=new JSONObject(true);resolved.put("appId",w.getAppId());resolved.put("processGroupId",w.getProcessGroupId());resolved.put("dwViewId",viewId);resolved.put("title",view.getString("label"));resolved.put("boName",boName);resolved.put("boModelId",bo.getId());resolved.put("sourceChecksum",ModelSnapshotService.checksum(available));resolved.put("windowChecksum",windowChecksum(w));resolved.put("before",before);resolved.put("target",target);return resolved;
    }
    static JSONObject settings(JSONObject view){
        JSONObject out=new JSONObject(true),g=view.getJSONObject("datagrid");JSONArray visible=new JSONArray();JSONObject sort=new JSONObject(Map.of("field","_CREATEDATE","direction","desc"));
        List<JSONObject> columns=new ArrayList<>();for(Object v:g.getJSONArray("column"))columns.add((JSONObject)v);columns.sort(Comparator.comparingInt(v->v.getIntValue("orderindex")));
        for(JSONObject c:columns){if(!c.getBooleanValue("ishidden")&&!c.getBooleanValue("backHide"))visible.add(c.getString("field"));if(!ModelPlanService.text(c.get("sort")).isEmpty())sort=new JSONObject(Map.of("field",c.getString("field"),"direction",c.getString("sort")));}
        out.put("columns",visible);out.put("sort",sort);out.put("pageSize",g.getIntValue("pagesize"));out.put("rangeField","");JSONArray filters=view.getJSONObject("searcher").getJSONArray("likecondition");
        if(filters!=null)for(Object v:filters){JSONObject f=(JSONObject)v;if("NUMBER".equals(f.getString("uiname"))&&"范围".equals(f.getString("uicomponent")))out.put("rangeField",f.getString("field"));}
        return out;
    }
    private static void assertSimple(DWModel w,JSONObject v){
        if(!supportedWindowType(w.getDwType())||!v.getString("implClassName").equals(COMMON.split("\\|")[0])||!v.getJSONObject("datagrid").getString("datasource").startsWith("bo:"))throw invalid("只支持普通BO报表/流程视图的安全更新");
        JSONObject g=v.getJSONObject("datagrid");if(!ModelPlanService.text(g.get("multiHeader")).isEmpty()&& !"[]".equals(g.getString("multiHeader")))throw invalid("多级表头需在原生设计器更新");
        if(g.getJSONArray("orderList")!=null&&!g.getJSONArray("orderList").isEmpty())throw invalid("有独立排序方案，需在设计器更新");
        JSONArray filters=v.getJSONObject("searcher").getJSONArray("likecondition");if(filters!=null&&filters.size()>1)throw invalid("多筛选条件暂不由最小更新覆盖");
        if(filters!=null)for(Object o:filters){JSONObject f=(JSONObject)o;if(!"NUMBER".equals(f.getString("uiname"))||!"范围".equals(f.getString("uicomponent"))||f.getBooleanValue("required")||!ModelPlanService.text(f.get("security")).isEmpty()||!ModelPlanService.text(f.get("event")).isEmpty()||!ModelPlanService.text(f.get("uidefault")).isEmpty())throw invalid("已有筛选不是标准空值数字区间，需在设计器更新");}
    }
    private static final Set<String> WRITING=java.util.concurrent.ConcurrentHashMap.newKeySet();
    ModelSnapshot apply(UserContext user,JSONObject spec,boolean create,Write write){
        String key=spec.getString("appId")+":"+(create&&DwModelService.REPORT.equals(spec.getString("viewType"))?spec.getString("title"):spec.getString("processGroupId"));
        if(!WRITING.add(key))throw new McpServiceException("DW_BUSY","同一目标窗口已有保存操作");
        try{return applyLocked(user,spec,create,write);}finally{WRITING.remove(key);}
    }
    private ModelSnapshot applyLocked(UserContext user,JSONObject spec,boolean create,Write write){
        requireAdmin(user);String app=spec.getString("appId");if(!ApplyPolicy.isAppAllowed(app))throw new McpServiceException("APP_NOT_ALLOWED","目标应用不在apply白名单");
        boolean process=create&&DwModelService.PROCESS.equals(spec.getString("viewType"));JSONObject config;JSONObject view;
        if(create) {
            DwModelService.assertAvailable(spec);write.groupId=process?spec.getString("processGroupId"):"";
            if(!process){
                // Native Vue Data View creation also creates an engineType=1 form entity.
                // A standalone dwType=1 XML without that definition opens in the designer
                // but runtime rejects it with "process model not found".
                write.started=true;
                JSONObject created=platform.call(user.getSessionId(),"CONSOLE_M_DW_BO_PROCESS_CREATE",Map.of(
                        "appId",app,"processGroupName",spec.getString("windowTitle"),"processName",spec.getString("windowTitle"),
                        "groupName",spec.getString("categoryName"),"dwType","1","formModelId",spec.getString("formId"),"initStepName","默认"));
                write.groupId=created.getString("processGroupId");write.entityModelId=created.getString("processDefId");
                if(write.groupId==null||write.groupId.isEmpty()||write.entityModelId==null||write.entityModelId.isEmpty())
                    throw new McpServiceException("DW_CREATE_FAILED","新版数据视图未返回关联实体模型和窗口组ID");
                requireReportEntity(app,write.groupId);
            }
            DWModel existing=DWCache.getInstance().getModel(app,write.groupId);
            boolean freshWindow=existing==null;
            if(process && spec.getBooleanValue("existingWindow") == freshWindow)
                throw new McpServiceException("STALE_BASELINE","流程窗口已变化，请重新规划");
            if(freshWindow) {
                write.started=true;
                // Both dwType 0 (process group) and 1 (form entity) use the 7.1 designer.
                String page=platform.callPage(user.getSessionId(),"CONSOLE_M_DW_DESIGNER_CONFIG_OPEN",
                        designerParams(spec,write.groupId,process));
                if(page==null || !page.contains("designer-plus") || page.contains("AWS JQuery兼容模式"))
                    throw new McpServiceException("DW_DESIGNER_UNAVAILABLE","新版视图设计器未就绪，请先核对窗口，勿重复创建");
                existing=DWCache.getInstance().getModel(app,write.groupId);
            }
            config=existing==null?template("dw7-window-template.json"):(JSONObject)JSON.toJSON(existing);
            if(freshWindow || !process)config.put("dataView",new JSONArray()); // Replace only this fresh scaffold's default view.
            config.put("id",write.groupId);config.put("processGroupId",write.groupId);config.put("processGroupName",spec.getString("windowTitle"));config.put("appId",app);config.put("categoryName",spec.getString("categoryName"));config.put("dwType",newWindowType(process));
            config.put("title",new JSONObject(Map.of("id",id(),"label",spec.getString("windowTitle"),"extendcode","","event","")));
            view=template("dw7-view-template.json");assignIds(view);write.viewId=id();view.put("id",write.viewId);view.put("label",spec.getString("title"));view.put("processGroupId",write.groupId);view.put("dwReportType",process?0:1);
            JSONObject grid=view.getJSONObject("datagrid");grid.put("datasource","bo:"+spec.getString("boName"));grid.put("sourceConfig",formSource(spec));
            grid.put("column",sourceColumns(spec));
            if(config.getJSONArray("dataView")==null)config.put("dataView",new JSONArray());
            config.getJSONArray("dataView").add(view);
            JSONObject target=new JSONObject(true);target.put("columns",new JSONArray(spec.getJSONArray("columns").stream().map(v->(Object)((JSONObject)v).getString("field")).toList()));target.put("sort",spec.get("sort"));target.put("rangeField",spec.get("rangeField"));target.put("pageSize",spec.get("pageSize"));
            patch(view,target);
            JSONObject g=view.getJSONObject("datagrid");g.put("extendsql",scope(spec));g.put("showCheckBox",false);g.put("ismultiple",false);g.put("autoSearch",true);g.put("tableConfig",spec.containsKey("sumFields")?"{\"tablePattern\":\"standard\"}":"{}");
            JSONObject behavior=new JSONObject(Map.of("behavior",process?"openreadonlyform":"","behaviorMobile",process?"openreadonlyform":"","target",process?"blankwin":"","title",process?"单据详情":""));g.put("behaviorConfig",JavascriptEscape.escape(behavior.toJSONString()));g.put("refbehaviorid",process?"openreadonlyform":"");g.put("behaviortarget",process?"blankwin":"");
            view.put("dataParams","");
            if(process)for(Object o:g.getJSONArray("column")){JSONObject c=(JSONObject)o;if(!c.getBooleanValue("ishidden")){c.put("colrefbehaviorid","openreadonlyform");c.put("colbehaviortarget","blankwin");break;}}
            for(Object o:view.getJSONObject("toolbar").getJSONArray("button")){JSONObject b=(JSONObject)o;b.put("isshow","refresh".equals(b.getString("refbuttonid")));b.put("mobileShow",false);b.put("selectShow",false);}
            if(spec.getBooleanValue("maintenance"))maintenance(view,spec.getBooleanValue("allowDelete"));
        } else {
            write.viewId=spec.getString("dwViewId");DWModel w=window(write.viewId);write.groupId=w.getProcessGroupId();if(!windowChecksum(w).equals(spec.getString("windowChecksum")))throw new McpServiceException("STALE_BASELINE","窗口已变化，请重新计划");
            config=(JSONObject)JSON.toJSON(w);view=findView(config,write.viewId);patch(view,spec.getJSONObject("target"));
        }
        JSONObject counts=create?spec:spec.getJSONObject("target");
        if(counts.containsKey("sumFields"))setSums(view.getJSONObject("datagrid"),counts.getJSONArray("sumFields"));
        config.put("version","1.0");
        write.started=true;
        platform.call(user.getSessionId(),"CONSOLE_M_DW_DESIGNER_JSON_SAVE",Map.of("appId",app,"processGroupId",write.groupId,"v","true","config",JavascriptEscape.escape(config.toJSONString()),"extend",JavascriptEscape.escape("{}")));
        ModelSnapshot read=DwModelService.discover(write.viewId);DWModel after=window(write.viewId);
        if(after.getDwType()==1)requireReportEntity(app,write.groupId);
        if(after.getDwType()!=config.getIntValue("dwType")||!"1.0".equals(after.getVersion()))throw new McpServiceException("DW_READBACK_MISMATCH","窗口类型/版本回读不一致，不能确认设计器与运行页版本");JSONObject actual=(JSONObject)JSON.toJSON(after.getViewById(write.viewId));JSONObject wanted=settings(view);
        if(!wanted.equals(settings(actual))||!Objects.equals(view.getJSONObject("datagrid").get("extendsql"),actual.getJSONObject("datagrid").get("extendsql")))throw new McpServiceException("DW_READBACK_MISMATCH","数据视图已保存但列/排序/筛选/范围回读不一致");
        if(create && spec.getBooleanValue("maintenance")){
            Set<String> buttons=new HashSet<>(DwModelService.visibleButtons(after.getViewById(write.viewId)));
            Set<String> expected=new HashSet<>(List.of("new","refresh"));
            if(spec.getBooleanValue("allowDelete"))expected.add("delete");
            if(!buttons.equals(expected) || !Objects.equals(actual.getJSONObject("datagrid").get("behaviorConfig"),view.getJSONObject("datagrid").get("behaviorConfig")))
                throw new McpServiceException("DW_READBACK_MISMATCH","维护按钮或表单打开方式回读不一致");
        }
        if(counts.containsKey("sumFields")){
            Set<String> sums=new HashSet<>();
            for(Object value:actual.getJSONObject("datagrid").getJSONArray("column")){
                JSONObject c=(JSONObject)value;
                if(c.getBooleanValue("count") && c.getJSONArray("countType").containsAll(List.of("sum","total")))sums.add(c.getString("field"));
            }
            if(!sums.equals(new HashSet<>(counts.getJSONArray("sumFields"))))throw new McpServiceException("DW_READBACK_MISMATCH","合计列回读不一致");
        }
        JSONObject afterWindow=(JSONObject)JSON.toJSON(after);
        for(Object value:config.getJSONArray("dataView")){
            JSONObject sibling=(JSONObject)value;
            if(!write.viewId.equals(sibling.getString("id"))&&!sibling.equals(findView(afterWindow,sibling.getString("id"))))throw new McpServiceException("DW_READBACK_MISMATCH","其他子视图配置发生变化，需检查窗口");
        }
        if(!create && (!Objects.equals(view.get("security"),actual.get("security"))||!Objects.equals(view.get("event"),actual.get("event"))||!Objects.equals(view.get("toolbar"),actual.get("toolbar"))||!Objects.equals(view.get("dataParams"),actual.get("dataParams"))))throw new McpServiceException("DW_READBACK_MISMATCH","更新后权限/事件/工具栏/单据配置未保持");
        return read;
    }
    private static void requireReportEntity(String app,String group){
        var entity=com.actionsoft.bpms.bpmn.engine.cache.ProcessDefCache.getInstance().getFirstProcessByGroupId(group);
        if(entity==null||entity.getEngineType()!=1||!app.equals(entity.getAppId()))
            throw new McpServiceException("DW_ENTITY_NOT_VERIFIED","新版独立数据视图缺少同应用实体模型，不能只修改dwType冒充完成创建");
    }
    static JSONObject template(String name){try(var in=Dw7DesignService.class.getResourceAsStream("/"+name)){if(in==null)throw new IllegalStateException("missing 7 DW template: "+name);return JSON.parseObject(new String(in.readAllBytes(),java.nio.charset.StandardCharsets.UTF_8));}catch(java.io.IOException e){throw new IllegalStateException(e);}}
    static void assignIds(Object value){if(value instanceof JSONObject o){if(o.containsKey("id"))o.put("id",id());for(Object child:o.values())assignIds(child);}else if(value instanceof JSONArray rows)for(Object child:rows)assignIds(child);}
    static JSONObject formSource(JSONObject spec){return new JSONObject(Map.of("type","RELATEFORM","name","关联表单","config",new JSONObject(),"sortFirstMenuList",new JSONArray(),"formDataSetting",new JSONObject(Map.of("formItems",List.of(Map.of("appId",spec.getString("appId"),"name",spec.getString("formId"),"id",spec.getString("formId"))),"joins",new JSONArray(),"filters",new JSONArray(),"orders",new JSONArray(),"dataSetLocationShowValue",new JSONObject(),"dataSetLocationValue",new JSONObject())),"colTableList",List.of(Map.of("isGrid",false,"children",new JSONArray(),"boDefId",spec.getString("boModelId"),"label",spec.getString("title"),"colTable",spec.getString("boName")))));}
    static JSONArray sourceColumns(JSONObject spec){
        BOModel bo=BOCache.getInstance().getModel(spec.getString("boModelId"));JSONArray out=new JSONArray();
        for(var item:bo.getBoItems())if(!item.isDeleted()&&Set.of("TEXT","NUMBER","DATE").contains(item.getColumnType())){
            String name=item.getName();boolean system=FormDefineBuilder.SYSTEM_FIELDS.contains(name);
            JSONObject c=template("dw7-column-template.json");c.put("id",id());c.put("field",system?"_"+name:name);c.put("label",item.getTitle());c.put("colTable",bo.getName());c.put("datatype",item.getColumnType());c.put("length",item.getLength());c.put("boType",switch(item.getColumnType()){case "NUMBER"->"AWSUI.Number";case "DATE"->"AWSUI.DateTime";default->"AWSUI.Text";});c.put("ishidden",system);c.put("backHide",system);c.put("orderindex",out.size());out.add(c);
        }
        Set<String> existing=new HashSet<>();for(Object row:out)existing.add(((JSONObject)row).getString("field"));
        for(String name:FormDefineBuilder.SYSTEM_FIELDS)if(!existing.contains("_"+name)){
            JSONObject c=template("dw7-column-template.json");String type=name.endsWith("DATE")?"DATE":name.equals("ISEND")?"NUMBER":"TEXT";
            c.put("id",id());c.put("field","_"+name);c.put("label",name.equals("CREATEDATE")?"记录创建时间":name);c.put("colTable",bo.getName());c.put("datatype",type);c.put("length","64");c.put("boType",type.equals("DATE")?"AWSUI.DateTime":type.equals("NUMBER")?"AWSUI.Number":"AWSUI.Text");c.put("ishidden",true);c.put("backHide",true);c.put("orderindex",out.size());out.add(c);
        }
        return out;
    }
    static JSONObject findView(JSONObject window,String id){for(Object o:window.getJSONArray("dataView"))if(o instanceof JSONObject v&&id.equals(v.getString("id")))return v;throw new McpServiceException("MODEL_NOT_FOUND","子视图不存在");}
    static void patch(JSONObject view,JSONObject target){
        JSONObject g=view.getJSONObject("datagrid");JSONArray all=g.getJSONArray("column"),out=new JSONArray();Map<String,JSONObject> by=new LinkedHashMap<>();for(Object o:all)by.put(((JSONObject)o).getString("field"),(JSONObject)o);
        JSONObject sort=target.getJSONObject("sort");int index=0;
        for(Object name:target.getJSONArray("columns")){JSONObject c=by.remove(String.valueOf(name));if(c==null)throw invalid("原生列不存在: "+name);c.put("ishidden",false);c.put("backHide",false);c.put("orderindex",index++);out.add(c);}
        for(JSONObject c:by.values()){c.put("ishidden",true);c.put("backHide",true);c.put("orderindex",index++);out.add(c);}
        for(Object o:out){JSONObject c=(JSONObject)o;c.put("sort",sort.getString("field").equals(c.getString("field"))?sort.getString("direction"):"");}
        g.put("column",out);g.put("pagesize",target.getIntValue("pageSize"));
        JSONObject search=view.getJSONObject("searcher");JSONArray filters=new JSONArray();String field=target.getString("rangeField");
        if(field!=null&&!field.isEmpty()){
            JSONObject old=null;JSONArray previous=search.getJSONArray("likecondition");if(previous!=null)for(Object v:previous)if(field.equals(((JSONObject)v).getString("field")))old=(JSONObject)v;
            JSONObject c=old==null?range(field,findColumn(out,field).getString("label")):old;filters.add(c);
        }
        search.put("likecondition",filters);search.put("isshow",!filters.isEmpty());
    }
    static JSONObject findColumn(JSONArray all,String field){for(Object o:all)if(field.equals(((JSONObject)o).getString("field")))return (JSONObject)o;throw invalid("未知列");}
    static JSONObject range(String field,String label){JSONObject c=new JSONObject(true);c.put("id",id());c.put("field",field);c.put("coltable","");c.put("label",label);c.put("uiname","NUMBER");c.put("uicomponent","范围");c.put("comparetype","=");c.put("relationship","AND");c.put("uidefault","");c.put("security","");c.put("event","");c.put("required",false);c.put("orderindex",0);c.put("uiref","{\"type\":\"range\",\"coui\":\"文本\",\"datas\":[{\"linkString\":\"\",\"Compare\":\">=\",\"UIDEFAULT\":\"\",\"width\":\"120\",\"ORDERINDEX\":1},{\"linkString\":\"-\",\"Compare\":\"<=\",\"UIDEFAULT\":\"\",\"width\":\"120\",\"ORDERINDEX\":2}]}");return c;}
    static void maintenance(JSONObject view,boolean delete){
        JSONObject grid=view.getJSONObject("datagrid");
        grid.put("showCheckBox",delete);
        grid.put("ismultiple",false);
        JSONObject behavior=new JSONObject(Map.of("behavior","openform","target","blankwin","behaviorMobile","","title","档案维护"));
        grid.put("behaviorConfig",JavascriptEscape.escape(behavior.toJSONString()));
        grid.put("refbehaviorid","openmodifyform");grid.put("behaviortarget","blankwin");
        JSONArray buttons=view.getJSONObject("toolbar").getJSONArray("button");
        for(String key:delete?List.of("new","delete"):List.of("new")){
            JSONObject button=JSON.parseObject(buttons.getJSONObject(0).toJSONString());
            button.put("id",id());button.put("refbuttonid",key);button.put("isshow",true);
            button.put("orderindex",key.equals("new")?2:3);button.put("selectShow",key.equals("delete"));
            buttons.add(button);
        }
    }

    static void setSums(JSONObject grid,JSONArray fields){
        // 7.1 PC footer mode can fail on columns without a slots object.
        grid.put("showCountType","rightBottom");
        for(Object value:grid.getJSONArray("column")){
            JSONObject c=(JSONObject)value;
            boolean selected=fields.contains(c.getString("field"));
            if(c.getBooleanValue("count")){
                JSONArray old=c.getJSONArray("countType");
                if(old==null || old.stream().anyMatch(k->!Set.of("sum","total").contains(k)))
                    throw invalid("已有其他统计方式，请在设计器确认");
            }
            c.put("count",selected);
            c.put("countType",selected?new JSONArray(new ArrayList<>(List.of("sum","total"))):new JSONArray());
        }
    }
    static String scope(JSONObject spec){
        String bo=spec.getString("boName");List<String> parts=new ArrayList<>();
        if(DwModelService.PROCESS.equals(spec.getString("viewType"))){
            String end=spec.getBooleanValue("normalEndOnly")?" AND CONTROLSTATE = 'end'":"";
            parts.add(bo+".BINDID IN (SELECT ID FROM WFC_PROCESS WHERE PROCESSGROUPID = '"+spec.getString("processGroupId")+"'"+end+")");
            if(spec.getBooleanValue("finishedOnly"))parts.add(bo+".ISEND = 1");
        }
        if(spec.containsKey("requiredValueField")){
            String field=spec.getString("requiredValueField");
            if(!field.matches("[A-Z_][A-Z0-9_]*"))throw invalid("无效文本列");
            parts.add(bo+"."+field+" IS NOT NULL AND "+bo+"."+field+" <> ''");
        }
        JSONArray ids=spec.getJSONArray("instanceIds");
        if(ids!=null&&!ids.isEmpty())parts.add(bo+".BINDID IN ('"+String.join("','",ids.toJavaList(String.class))+"')");
        return String.join(" AND ",parts);
    }
    static McpServiceException invalid(String msg){return new McpServiceException("INVALID_DW_SPEC",msg);}
}
