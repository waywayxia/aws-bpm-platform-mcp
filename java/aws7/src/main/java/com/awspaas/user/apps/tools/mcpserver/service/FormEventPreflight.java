package com.awspaas.user.apps.tools.mcpserver.service;
import com.actionsoft.bpms.server.UserContext;
import com.alibaba.fastjson.*;
import java.util.*;

/** Resolve existing event targets during plan/validate; no model or data writes. */
final class FormEventPreflight {
 private FormEventPreflight(){}
 static void check(UserContext user,String formId,Object baseline,JSONObject request){
  FormScriptSupport.validateInput(request);
  if(!request.containsKey("scripts")&&!request.containsKey("scriptPatch"))return;
  // A simultaneously introduced field/grid receives its native ID in apply's candidate build.
  if(request.containsKey("fields")||request.containsKey("grids"))return;
  JSONObject model=JSON.parseObject(JSON.toJSONString(baseline));
  Map<String,String> params=new LinkedHashMap<>();params.put("appId",model.getString("appId"));params.put("categoryName",model.getString("categoryName"));params.put("formDefId",formId);
  for(String key:List.of("formTitle","templateId","formDataSource","formItemId","extParam"))params.put(key,"");
  JSONObject data=new PlatformCmdClient().call(user.getSessionId(),"CONSOLE_M_FORM_DESIGNER_PLUS_GETJSON",params);
  JSONObject context=data.getJSONObject("formContext");if(context==null)context=data.getJSONObject("formDesignContext");
  if(context==null||context.getJSONObject("formConfig")==null)throw new McpServiceException("FORM_BASELINE_UNAVAILABLE","无法读取原生表单事件基线");
  FormScriptSupport.apply(JSON.parseObject(context.getJSONObject("formConfig").toJSONString()),request);
 }
}
