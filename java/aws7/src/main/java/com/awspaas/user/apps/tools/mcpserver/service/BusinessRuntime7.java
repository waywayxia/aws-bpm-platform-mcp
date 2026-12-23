package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.dw.design.cache.DWCache;
import com.alibaba.fastjson.*;
import java.math.BigDecimal;
import java.util.*;
import java.util.function.BiFunction;

/** Native task forms and DW. All commands, bindings and actor context are server selected. */
public final class BusinessRuntime7 {
    private static final String FLAGS="FORM_EDITGRID_DATA_ATTR_COLUMN";
    private static final Set<String> SYSTEM=Set.of("ID","BINDID","PROCESSDEFID","CREATEUSER","CREATEDATE",
            "UPDATEUSER","UPDATEDATE","ORGID","ISEND","ROWSTATE",FLAGS);
    private static final Set<String> BASIC=Set.of("AWSUI.Text","AWSUI.Number","AWSUI.Textarea","AWSUI.TextArea",
            "AWSUI.Date","AWSUI.DateTime","AWSUI.Select","AWSUI.Radio");
    private final BiFunction<String,Map<String,String>,JSONObject> api;
    public BusinessRuntime7(String sid) {
        var client=new PlatformCmdClient(25);
        api=(cmd,p)->{
            JSONObject response=client.callEnvelope(sid,cmd,p);
            require("ok".equals(response.getString("result")) && !Boolean.FALSE.equals(response.get("success")),
                    "NATIVE_UNCONFIRMED","平台未确认操作，请先回读");
            return response.getJSONObject("data");
        };
    }
    BusinessRuntime7(BiFunction<String,Map<String,String>,JSONObject> api){this.api=api;}
    private static void require(boolean ok,String code,String msg){if(!ok)throw new McpServiceException(code,msg);}
    private static void allow(boolean ok){require(ok,"FORBIDDEN","当前任务、字段或明细不允许该操作");}
    private static void valid(boolean ok){require(ok,"INVALID_ARGUMENT","请核对业务字段、行号、分页或确认参数");}
    private void write(String cmd,Map<String,String> params){
        try {api.apply(cmd,params);}
        catch(RuntimeException e){throw new McpServiceException("OUTCOME_UNKNOWN","未能确认原生保存结果，请先回读当前任务，不要重放",e);}
    }
    private static void confirmed(boolean ok){require(ok,"OUTCOME_UNKNOWN","保存结果未核实，请先回读，勿重复提交");}
    private static String str(Map<?,?> m,String key){return Objects.toString(m.get(key),"");}
    private static boolean yes(Map<?,?> m,String key){return Boolean.TRUE.equals(m.get(key));}
    private static boolean no(Map<?,?> m,String key){return Boolean.FALSE.equals(m.get(key));}
    private static int number(Map<String,Object> p,String k,int fallback,int max){
        if(!p.containsKey(k))return fallback;
        String n=str(p,k);valid(n.matches("[1-9][0-9]{0,4}") && Integer.parseInt(n)<=max);return Integer.parseInt(n);
    }
    private static String json(Object value){return JSON.toJSONString(value).replace(" ","\\u0020");}
    private static JSONObject object(JSONObject obj,String key){
        require(obj!=null && obj.get(key) instanceof JSONObject,"UNSUPPORTED_RUNTIME","运行数据不完整: "+key);
        return obj.getJSONObject(key);
    }
    private static JSONArray array(JSONObject obj,String key){
        require(obj!=null && obj.get(key) instanceof JSONArray,"UNSUPPORTED_RUNTIME","缺少运行列表: "+key);
        return obj.getJSONArray(key);
    }
    private static Map<String,Object> project(Map<?,?> data,Collection<String> names){
        Map<String,Object> out=new LinkedHashMap<>();
        for(String name:names){Object v=data.get(name);if(v instanceof String || v instanceof Number || v instanceof Boolean)out.put(name,v);}
        return out;
    }
    private static void current(Map<String,Object> args,String actual){
        require(actual.equals(args.get("revision")),"STALE_REVISION","记录已变化，请重新读取后提交");
    }
    private static String revision(String tid,String row,Map<String,Object> values){
        return ModelSnapshotService.checksum(List.of(tid,row,new TreeMap<>(values)));
    }
    private static boolean matches(Map<String,Object> values,Map<String,Object> patch){
        for(var e:patch.entrySet()){
            Object actual=values.get(e.getKey());
            if(actual==null)return false;
            if(actual.toString().equals(e.getValue().toString()))continue;
            if(!(e.getValue() instanceof Number))return false;
            try {if(new BigDecimal(actual.toString()).compareTo(new BigDecimal(e.getValue().toString()))!=0)return false;}
            catch(NumberFormatException bad){return false;}
        }
        return true;
    }
    static Map<String,Boolean> fields(JSONArray specs,boolean readonly){
        var access=new LinkedHashMap<String,Boolean>();
        for(Object raw:specs){
            JSONObject field=(JSONObject)raw;String name=str(field,"fieldName");
            JSONObject security=field.getJSONObject("security");
            if(!name.matches("[A-Z][A-Z0-9_]{0,127}") || SYSTEM.contains(name) || security==null
                    || !yes(security,"display") || yes(field,"isHidden") || yes(field,"encrypt")
                    || yes(field,"isSysField") || !BASIC.contains(str(field,"componentId")))continue;
            access.merge(name,!readonly && no(security,"readonly"),Boolean::logicalAnd);
        }
        return access;
    }
    static Map<String,Object> changes(Map<String,Object> args,Map<String,Boolean> access){
        valid(args.get("values") instanceof Map<?,?>);
        Map<?,?> values=(Map<?,?>)args.get("values");valid(!values.isEmpty() && values.size()<=100);
        var out=new LinkedHashMap<String,Object>();
        values.forEach((k,v)->{allow(Boolean.TRUE.equals(access.get(k)));
            valid(v instanceof Number || v instanceof Boolean || (v instanceof String s && s.length()<=8192));
            out.put((String)k,v);});
        return out;
    }

    private record Form(JSONObject ctx,JSONObject config,JSONObject data,boolean readonly) {
        Map<String,Boolean> access(){return fields(array(config,"fields"),readonly);}
        Map<String,Object> values(){return project(data,access().keySet());}
        String rev(){return revision(str(ctx,"taskInstId"),yes(ctx,"isCreate")?"new":str(ctx,"boId"),values());}
        Map<String,String> params(){
            Map<String,String> p=new LinkedHashMap<>();
            for(String k:List.of("processInstId","taskInstId","currentPage","boId"))p.put(k,str(ctx,k));
            p.put("openState","1");return p;
        }
        Map<String,Object> view(){
            List<String> grids=new ArrayList<>();
            if(config.get("grids") instanceof JSONArray list)for(Object o:list){JSONObject g=(JSONObject)o;
                if(visibleGrid(g))grids.add(str(g,"boDefName"));}
            return new LinkedHashMap<>(Map.of("formDefId",str(ctx,"formDefId"),"isCreate",yes(ctx,"isCreate"),
                    "readonly",readonly,"editable",access(),"values",values(),"grids",grids,"revision",rev()));
        }
    }
    private Form load(String iid,String tid){
        var d=api.apply("CLIENT_BPM_FORM_MAIN_PAGE_JSON",Map.of("processInstId",iid,"taskInstId",tid,"currentPage","1",
                "openState","1","formDefId","","boId","","displayToolbar","true","extParam","{}","lang",""));
        var c=object(d,"processContext");var f=object(d,"formContext");var cfg=object(f,"formConfig");
        allow(iid.equals(c.get("processInstId")) && tid.equals(c.get("taskInstId")) && !str(c,"formDefId").isBlank()
                && !str(c,"boDefId").isBlank() && c.get("boDefId").equals(cfg.get("boDefId"))
                && c.get("isCreate") instanceof Boolean && Set.of("","''").contains(str(d,"afterLoadEventErrorMsg")));
        return new Form(c,cfg,object(f,"data"),!no(c,"readonly") || !no(f,"readonly"));
    }
    public Map<String,Object> form(String code,String iid,String tid,Map<String,Object> args){
        Form f=load(iid,tid);
        if(code.equals("form.runtime.get"))return f.view();
        if(code.equals("form.runtime.save")){
            allow(!f.readonly);current(args,f.rev());var patch=changes(args,f.access());
            var values=new LinkedHashMap<String,Object>();
            f.access().forEach((key,write)->{if(write && f.data.containsKey(key))values.put(key,f.data.get(key));});
            values.putAll(patch);var p=f.params();
            for(String k:List.of("boDefId","formDefId","isCreate","oldFormData"))p.put(k,str(f.ctx,k));
            p.put("formData",json(values));p.put("commentInfo","{}");p.put("isTransact","false");p.put("isValidateForm","true");
            write("CLIENT_BPM_FORM_PAGE_P_SAVE_DATA",p);
            Form after=load(iid,tid);
            confirmed(no(after.ctx,"isCreate") && f.ctx.get("formDefId").equals(after.ctx.get("formDefId")) && matches(after.values(),patch));
            return Map.of("saved",true,"revision",after.rev(),"formDefId",str(after.ctx,"formDefId"));
        }
        return grid(code,f,args);
    }

    private static boolean visibleGrid(JSONObject g){
        return !yes(g,"isHidden") && !no(g,"display") && !no(g,"isShow") && !no(g,"isDisplay")
                && g.get("gridSetting") instanceof JSONObject setting && "AWSUI.AjaxTable".equals(setting.get("componentId"));
    }
    private static boolean button(JSONObject g,String action){
        var toolbar=object(object(g,"gridSetting"),"toolbar");
        for(Object raw:array(toolbar,"generalBtn")){
            var b=(JSONObject)raw;
            if(("Grid_Btn_"+action).equals(b.get("function")) && !no(b,"display") && !yes(b,"disabled"))return true;
        }
        return false;
    }
    private record Grid(Form f,JSONObject spec,Map<String,Boolean> access,boolean readonly){
        Map<String,String> params(){
            var p=f.params();p.put("formItemDefId",str(spec,"id"));p.put("fieldTableBindId",str(f.ctx,"fieldTableBindId"));return p;
        }
        boolean canAdd(){return no(f.ctx,"isCreate") && !readonly && !no(object(spec,"gridSecurity"),"isAdd") && button(spec,"Add");}
        boolean canRemove(){return no(f.ctx,"isCreate") && !readonly && yes(object(spec,"gridSecurity"),"isRemove") && button(spec,"Remove");}
        Map<String,Object> row(JSONObject row){
            var flags=object(row,FLAGS);
            allow(no(flags,"isCreate") && f.ctx.get("processInstId").equals(row.get("BINDID")) && !str(row,"ID").isBlank());
            var data=project(row,access.keySet());String id=str(row,"ID");
            return Map.of("rowId",id,"values",data,"revision",revision(str(f.ctx,"taskInstId"),id,data),
                    "editable",!readonly && no(flags,"readonly"),"removable",canRemove() && yes(flags,"remove"));
        }
    }
    private static Grid resolve(Form f,String name){
        JSONObject spec=null;
        for(Object raw:array(f.config,"grids")){
            var g=(JSONObject)raw;
            if(name.equals(g.get("boDefName")) && visibleGrid(g)){allow(spec==null);spec=g;}
        }
        allow(spec!=null && !name.isBlank() && !str(spec,"id").isBlank() && !str(spec,"boDefId").isBlank());
        var hidden=object(spec,"hiddenInfo");
        allow(spec.get("id").equals(hidden.get("AWSGridFormItemDefID-"+name))
                && spec.get("boDefId").equals(hidden.get("AWSGridBoDefID-"+name)));
        boolean readonly=f.readonly || !no(spec,"readonly");
        return new Grid(f,spec,fields(array(spec,"columnModel"),readonly),readonly);
    }
    private JSONObject rows(Grid grid,int page,int limit){
        var p=grid.params();p.put("start",String.valueOf(page));p.put("limit",String.valueOf(limit));p.put("condition","");
        var data=api.apply("CLIENT_BPM_FORM_PAGE_S_EDITGRID_GET_DATA_JSON",p);
        require(data!=null && data.containsKey("totalRecords") && data.getIntValue("curPage")==page
                && array(data,"data").size()<=limit,"PAGE_UNAVAILABLE","当前页已变化或记录数超限，请重新读取");
        return data;
    }
    private static JSONObject find(JSONArray list,String id){
        JSONObject found=null;
        for(Object raw:list){JSONObject row=(JSONObject)raw;if(id.equals(row.get("ID"))){allow(found==null);found=row;}}
        return found;
    }
    private Map<String,Object> grid(String code,Form f,Map<String,Object> args){
        var grid=resolve(f,str(args,"boName"));
        int page=number(args,"page",1,10000),size=number(args,"pageSize",20,100);
        if(code.equals("form.grid.list")){
            var data=rows(grid,page,size);List<Map<String,Object>> items=new ArrayList<>();
            for(Object raw:array(data,"data"))items.add(grid.row((JSONObject)raw));
            return Map.of("items",items,"page",page,"pageSize",size,"total",data.getIntValue("totalRecords"),
                    "editable",grid.access,"canAdd",grid.canAdd(),"canRemove",grid.canRemove());
        }
        boolean remove=code.equals("form.grid.remove"),add=!args.containsKey("rowId");
        valid(remove || code.equals("form.grid.save"));allow(!grid.readonly && no(f.ctx,"isCreate"));
        valid(!remove || (!add && "REMOVE_ROW".equals(args.get("confirm"))));
        var p=grid.params();String id=str(args,"rowId");JSONObject row;
        var result=new LinkedHashMap<String,Object>();
        int previousCount=0;
        if(add){
            valid(!args.containsKey("revision"));allow(grid.canAdd());
            row=api.apply("CLIENT_BPM_FORM_EDITGRID_GET_DEFAULT_ROWDATA",Map.of("processInstId",p.get("processInstId"),
                    "taskInstId",p.get("taskInstId"),"boDefId",str(grid.spec,"boDefId")));
            allow(yes(object(row,FLAGS),"isCreate") && p.get("processInstId").equals(row.get("BINDID")));
            id=str(row,"ID");allow(!id.isBlank());
        }else{
            var beforePage=rows(grid,page,size);previousCount=beforePage.getIntValue("totalRecords");
            row=find(array(beforePage,"data"),id);allow(row!=null);
            var before=grid.row(row);allow(yes(before,remove?"removable":"editable"));current(args,str(before,"revision"));
        }
        valid(id.matches("[A-Za-z0-9_-]{1,128}"));
        result.put("rowId",id);
        if(remove){
            p.put("ids",id+",");write("CLIENT_BPM_FORM_PAGE_S_EDITGRID_REMOVE_DATA",p);
            int lastPage=Math.max(1,(previousCount-1+size-1)/size);
            var after=rows(grid,Math.min(lastPage,page),size);
            confirmed(after.getIntValue("totalRecords")==previousCount-1 && find(array(after,"data"),id)==null);result.put("removed",true);
        }else{
            var patch=changes(args,grid.access);
            p.put("oldData",add?"[]":json(List.of(row)));row.putAll(patch);
            p.put("boDefId",str(grid.spec,"boDefId"));p.put("gridData",json(List.of(row)));
            write("CLIENT_BPM_FORM_PAGE_S_EDITGRID_SAVE_DATA",p);
            var after=rows(grid,page,size);var saved=find(array(after,"data"),id);
            confirmed(saved!=null && matches(project(saved,grid.access.keySet()),patch));
            result.put("revision",grid.row(saved).get("revision"));result.put("saved",true);result.put("created",add);
        }
        return result;
    }

    public Map<String,Object> query(Map<String,Object> args){
        String id=str(args,"dwViewId");var window=DWCache.getInstance().getModelByDwViewId(id);
        allow(window!=null);var view=window.getViewById(id);
        allow(view!=null && view.isShow() && view.getDatagrid()!=null);
        Set<String> names=new LinkedHashSet<>();
        for(var col:view.getDatagrid().getColumn()){
            if(!col.isIshidden() && !col.isBackHide() && col.getField()!=null)names.add(col.getField());
        }
        int page=number(args,"page",1,10000),limit=number(args,"pageSize",20,100);
        return queryPage(window.getAppId(),window.getProcessGroupId(),id,names,page,limit);
    }
    Map<String,Object> queryPage(String app,String group,String id,Set<String> names,int page,int limit){
        var data=api.apply("CLIENT_DW_DATA_GRIDJSON",Map.of("dwViewId",id,"appId",app,
                "processGroupId",group,"pageNow",String.valueOf(page),"limit",String.valueOf(limit),"condition","{}"));
        return visiblePage(object(data,"maindata"),names,page,limit);
    }
    static Map<String,Object> visiblePage(JSONObject data,Set<String> names,int page,int limit){
        var info=object(data,"pageInfo");var items=array(data,"items");
        valid(items.size()<=limit && info.containsKey("total"));
        List<Map<String,Object>> results=new ArrayList<>();
        for(Object row:items)results.add(project((JSONObject)row,names));
        var sums=new LinkedHashMap<String,Object>();
        if(info.get("totalsum") instanceof JSONObject stats)for(String key:names){
            if(stats.get(key) instanceof JSONObject values)sums.put(key,project(values,List.of("sum","total")));
        }
        return Map.of("page",page,"pageSize",limit,"total",info.getIntValue("total"),"items",results,"totals",sums);
    }
}
