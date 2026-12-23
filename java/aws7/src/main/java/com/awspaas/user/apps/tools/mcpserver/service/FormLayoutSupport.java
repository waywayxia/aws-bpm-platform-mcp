package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.*;
import java.util.*;

/** Explicit PC rows with 24-part spans. Targets refer to existing fields/grids, never native IDs. */
final class FormLayoutSupport {
 private FormLayoutSupport(){}
 static void apply(JSONObject fc,JSONObject input){
  if(!input.containsKey("layoutRows"))return;
  if(input.containsKey("layoutColumns"))throw error("layoutRows和layoutColumns不能同时提供");
  if(!(input.get("layoutRows") instanceof JSONArray requested)||requested.isEmpty()||requested.size()>100)throw error("layoutRows必须为1至100行的数组");
  Object containers=fc.get("containers");
  if(containers instanceof JSONArray a&&!a.isEmpty() || containers instanceof JSONObject o&&!o.isEmpty())throw new McpServiceException("UNSUPPORTED_LAYOUT_CHANGE","显式行布局暂不重排包含页签/分组容器的表单");
  Map<String,JSONObject> fields=new LinkedHashMap<>(),grids=new LinkedHashMap<>();
  for(Object v:array(fc,"fields"))if(v instanceof JSONObject f&&!f.getBooleanValue("isSysField"))fields.put(f.getString("fieldName"),f);
  for(Object v:array(fc,"grids"))if(v instanceof JSONObject g){String name=g.getString("boDefName");if(grids.put(name,g)!=null)throw error("同一BO重复子表不支持名称定位布局");}
  JSONArray rows=new JSONArray(),mobile=new JSONArray();Set<String> seen=new HashSet<>();
  for(Object rowValue:requested){
   if(!(rowValue instanceof JSONArray parts)||parts.isEmpty())throw error("每一行必须包含布局项");
   JSONArray children=new JSONArray();int total=0;
   for(Object value:parts){
    if(!(value instanceof JSONObject spec))throw error("布局项必须是对象");
    for(String key:spec.keySet())if(!Set.of("field","grid","span").contains(key))throw error("未知布局参数："+key);
    boolean field=spec.containsKey("field");if(field==spec.containsKey("grid"))throw error("布局项需要且只需field或grid之一");
    String name=spec.getString(field?"field":"grid");if(name==null)throw error("布局目标不能为空");name=name.toUpperCase(Locale.ROOT);
    JSONObject target=(field?fields:grids).get(name);if(target==null)throw new McpServiceException("LAYOUT_TARGET_NOT_FOUND","找不到布局目标："+name);
    String identity=(field?"F:":"G:")+name;if(!seen.add(identity))throw error("布局目标重复："+name);
    int span=spec.containsKey("span")?spec.getIntValue("span"):24;
    if(span<1||span>24||(total+=span)>24)throw error("span需为1至24且每行合计不超过24");
    if(!field&&(parts.size()!=1||span!=24))throw error("子表必须独占一行，span为24");
    JSONObject child=new JSONObject(true);child.put("id",target.getString("id"));child.put("componentId",field?target.getString("componentId"):"AWSUI.AjaxTable");
    if(field)child.put("fieldName",name);child.put("numPart",span);child.put("uiStructure",field?"item":"grid");children.add(child);
    JSONObject mobileChild=JSON.parseObject(child.toJSONString());mobileChild.put("numPart",1);mobile.add(row(new JSONArray(List.of(mobileChild)),1));
   }
   rows.add(row(children,24));
  }
  if(seen.size()!=fields.size()+grids.size())throw error("layoutRows必须且只能列出全部业务字段和主子表，避免隐式遗漏");
  fc.put("layout",rows);fc.put("layoutMobile",mobile);
 }
 private static JSONObject row(JSONArray children,int total){JSONObject r=new JSONObject(true);r.put("id",UUID.randomUUID().toString());r.put("totalPart",total);r.put("children",children);return r;}
 private static JSONArray array(JSONObject fc,String key){Object v=fc.get(key);return v instanceof JSONArray a?a:new JSONArray();}
 private static McpServiceException error(String message){return new McpServiceException("INVALID_ARGUMENT",message);}
}
