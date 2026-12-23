package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.*;
import java.util.*;
public final class ProcessFormPermissionSupportTest {
 static int checks;
 static JSONObject fc(){return JSON.parseObject("{\"grids\":[{\"id\":\"grid-id\",\"boDefName\":\"BO_EU_ITEM\"}]}");}
 @org.junit.jupiter.api.Test void permissions(){
  JSONArray auth=ProcessFormPermissionSupport.compile("form-id",fc(),JSON.parseObject("{\"readonly\":true}"));JSONObject g=auth.getJSONObject(0);
  check(g.getString("mainFormID").equals("form-id"),"form context identity");check(!g.getJSONObject("form-id").getBooleanValue("isFormDataModify"),"main modification blocked");check(!g.getJSONObject("grid-id").getBooleanValue("isFormDataAdd"),"readonly grid add disabled");check(!g.getJSONObject("grid-id").getBooleanValue("isFormDataRemove"),"readonly grid remove disabled");check(!g.getJSONObject("grid-id").getBooleanValue("isFIRefBtn"),"readonly grid reference disabled");
  auth=ProcessFormPermissionSupport.compile("form-id",fc(),JSON.parseObject("{\"grids\":[{\"boName\":\"bo_eu_item\",\"add\":false,\"remove\":true,\"reference\":false,\"saveMainBeforeAdd\":true}]}"));g=auth.getJSONObject(0);check(!g.containsKey("form-id"),"unspecified main operation unchanged");check(!g.getJSONObject("grid-id").getBooleanValue("isFormDataAdd"),"selective add false");check(g.getJSONObject("grid-id").getBooleanValue("isFormDataRemove"),"selective remove true");check(g.getJSONObject("grid-id").getBooleanValue("isFISaveMainWhenAdded"),"save main before add mapped");
  for(String p:List.of("{\"readonly\":\"true\"}","{\"unknown\":true}","{\"grids\":{}}","{\"grids\":[{\"boName\":\"MISSING\"}]}","{\"readonly\":true,\"grids\":[{\"boName\":\"BO_EU_ITEM\",\"add\":true}]}","{\"grids\":[{\"boName\":\"BO_EU_ITEM\",\"remove\":\"false\"}]}","{\"grids\":[{\"boName\":\"BO_EU_ITEM\"},{\"boName\":\"BO_EU_ITEM\"}]}"))reject(()->ProcessFormPermissionSupport.compile("f",fc(),JSON.parseObject(p)));
  JSONObject input=JSON.parseObject("{\"title\":\"P\",\"appId\":\"app\",\"tasks\":[{\"title\":\"Review\",\"formId\":\"form-id\",\"_operatingAuthorization\":[{\"mainFormID\":\"form-id\",\"form-id\":{\"isFormDataModify\":false}}]}]}");
  JSONObject define=ProcessDefineBuilder.build(input,null,"obj_perm_test").define();boolean found=false;
  for(Object value:define.getJSONObject("elements").values())if(value instanceof JSONObject node)for(Object attr:node.getJSONArray("dataAttributes"))if(attr instanceof JSONObject a&&"AWSProperties".equals(a.getString("name"))){JSONObject props=JSON.parseObject(java.net.URLDecoder.decode(a.getString("value"),java.nio.charset.StandardCharsets.UTF_8));Object raw=props.get("operatingAuthorization");if(raw instanceof JSONArray rows&&!rows.isEmpty()){found=true;check(!rows.getJSONObject(0).getJSONObject("form-id").getBooleanValue("isFormDataModify"),"builder stores native operating authorization");}}
  check(found,"builder contains permission map");
  System.out.println("ProcessFormPermissionSupportTest passed: "+checks+" assertions");
 }
 static void check(boolean b,String s){checks++;if(!b)throw new AssertionError(s);}
 static void reject(Runnable f){try{f.run();throw new AssertionError("expected refusal");}catch(McpServiceException e){checks++;}}
}
