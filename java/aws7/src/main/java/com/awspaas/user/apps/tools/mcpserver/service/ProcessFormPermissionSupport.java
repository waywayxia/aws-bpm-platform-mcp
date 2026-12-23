package com.awspaas.user.apps.tools.mcpserver.service;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.bpms.form.design.cache.FormCache;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.alibaba.fastjson.*;
import java.util.*;

/** Compile per-node form operation permissions to the native operatingAuthorization map. */
final class ProcessFormPermissionSupport {
 private ProcessFormPermissionSupport(){}
 static JSONObject prepare(JSONObject input,UserContext user){
  ReviewMenu7.validate(input);
  MultiApproval7.validateScope(input);
  JSONObject copy=JSON.parseObject(input.toJSONString());walk(copy.getJSONArray("tasks"),copy.getString("formId"),user,copy.getString("appId"));return copy;
 }
 private static void walk(JSONArray tasks,String fallback,UserContext user,String app){
  if(tasks==null)return;
  for(Object v:tasks)if(v instanceof JSONObject task){
   task.remove("_operatingAuthorization");task.remove("_exchanges");
   JSONObject route=task.getJSONObject("route");
   if(route!=null && "formUser".equals(route.getString("type"))){
    String fid=task.getString("formId");if(fid==null||fid.isBlank())fid=fallback;
    route.put("_qualified",AddressPicker7.resolve(user,app,fid,route));
   }
   if(task.containsKey("fieldAccess")){
    String fid=task.getString("formId");if(fid==null||fid.isBlank())fid=fallback;
    task.put("fieldPermissions",FieldAccess7.forTask(app,fid,task));
   }
   if(task.containsKey("formPermissions")){
    if(!(task.get("formPermissions") instanceof JSONObject permission))throw error("formPermissions必须为对象");
    String id=task.getString("formId");if(id==null||id.isBlank())id=fallback;
    FormModel form=id==null?null:FormCache.getInstance().getModel(id);if(form==null)throw error("formPermissions需要有效formId");
    Map<String,String> params=new LinkedHashMap<>();params.put("appId",form.getAppId());params.put("categoryName",form.getCategoryName());params.put("formDefId",id);
    for(String k:List.of("formTitle","templateId","formDataSource","formItemId","extParam"))params.put(k,"");
    JSONObject data=new PlatformCmdClient().call(user.getSessionId(),"CONSOLE_M_FORM_DESIGNER_PLUS_GETJSON",params);
    JSONObject context=data.getJSONObject("formContext");if(context==null)context=data.getJSONObject("formDesignContext");
    if(context==null||context.getJSONObject("formConfig")==null)throw error("无法读取节点表单原生配置");
    JSONArray exchanges=new JSONArray();
    task.put("_operatingAuthorization",compile(id,context.getJSONObject("formConfig"),permission,exchanges));
    task.put("_exchanges",exchanges);
   }
   JSONObject branch=task.getJSONObject("branch");if(branch!=null&&branch.getJSONArray("paths")!=null)for(Object p:branch.getJSONArray("paths"))if(p instanceof JSONObject path)walk(path.getJSONArray("tasks"),fallback,user,app);
  }
 }
 static JSONArray compile(String formId,JSONObject fc,JSONObject permission){
  return compile(formId,fc,permission,new JSONArray());
 }
 static JSONArray compile(String formId,JSONObject fc,JSONObject permission,JSONArray exchanges){
  for(String key:permission.keySet())if(!Set.of("readonly","grids").contains(key))throw error("未知formPermissions参数："+key);
  if(permission.containsKey("readonly")&&!(permission.get("readonly") instanceof Boolean))throw error("readonly必须为布尔值");
  boolean readonly=permission.getBooleanValue("readonly");JSONObject group=new JSONObject(true);group.put("mainFormID",formId);
  if(permission.containsKey("readonly"))group.put(formId,new JSONObject(Map.of("isFormDataModify",!readonly,"isEditSecurity",true,"isSaveRequired",true,"isFormDataSnapshot",false,"isFormDataSnapshotList",false)));
  Map<String,JSONObject> grids=new LinkedHashMap<>();JSONArray all=fc.getJSONArray("grids");if(all!=null)for(Object v:all)if(v instanceof JSONObject grid){String name=grid.getString("boDefName");if(grids.put(name,grid)!=null)throw error("同一BO多个子表需要原生配置明确区分");if(permission.containsKey("readonly")&&readonly)group.put(grid.getString("id"),gridFlags(false,false,false,false));}
  if(permission.containsKey("grids")){
   if(!(permission.get("grids") instanceof JSONArray requested))throw error("formPermissions.grids必须为数组");Set<String> seen=new HashSet<>();
   for(Object v:requested){
    if(!(v instanceof JSONObject row))throw error("子表权限必须为对象");for(String key:row.keySet())if(!Set.of("boName","add","remove","reference","saveMainBeforeAdd","copy","importExcel","exportExcel").contains(key))throw error("未知子表权限："+key);
    String name=row.getString("boName");if(name!=null)name=name.toUpperCase(Locale.ROOT);JSONObject grid=grids.get(name);if(grid==null||!seen.add(name))throw error("子表权限目标不存在或重复："+name);
    for(String key:List.of("add","remove","reference","saveMainBeforeAdd","copy","importExcel","exportExcel"))if(row.containsKey(key)&&!(row.get(key) instanceof Boolean))throw error(key+"必须为布尔值");
    boolean add=row.containsKey("add")?row.getBooleanValue("add"):!readonly,remove=row.containsKey("remove")?row.getBooleanValue("remove"):!readonly,reference=row.containsKey("reference")?row.getBooleanValue("reference"):!readonly;
    if(readonly&&(add||remove||reference))throw error("readonly节点不能同时放开子表增删/关联录入");
    for(String key:List.of("copy","importExcel","exportExcel"))if(row.getBooleanValue(key)){
     if(readonly || grid.getJSONObject("gridSetting")==null || !"AWSUI.AjaxTable".equals(grid.getJSONObject("gridSetting").getString("componentId")))throw error("复制和 Excel 仅支持非只读的 Ajax 子表节点");
     if(!key.equals("exportExcel") && !row.getBooleanValue("add"))throw error("复制和导入需显式启用 add");
     String action=switch(key){case "copy"->"Copy";case "importExcel"->"Import";default->"Export";};
     exchanges.add(new JSONObject(Map.of("id","","actionType",action,"exchangeType",key.equals("copy")?"Record":"Excel","sourceId",grid.getString("id"))));
    }
    group.put(grid.getString("id"),gridFlags(add,remove,reference,row.getBooleanValue("saveMainBeforeAdd")));
   }
  }
  JSONArray result=new JSONArray();result.add(group);return result;
 }
 private static JSONObject gridFlags(boolean add,boolean remove,boolean ref,boolean save){return new JSONObject(Map.of("isFormDataAdd",add,"isFormDataRemove",remove,"isFIRefBtn",ref,"isFISaveMainWhenAdded",save));}
 private static McpServiceException error(String message){return new McpServiceException("INVALID_FORM_PERMISSIONS",message);}
}
