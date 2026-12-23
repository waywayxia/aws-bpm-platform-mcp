package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** PC 6.3. The catch event has no form or assignee. Its correlation is always this process instance. */
final class SignalWait63 {
    static final String SHAPE="signalIntermediateCatchEvent";
    private SignalWait63() {}

    static void validate(JSONObject input) {
        if (input.containsKey("signalWait")) throw invalid("signalWait 须放在 tasks[] 中");
        JSONArray tasks=input.getJSONArray("tasks");
        if (tasks==null) return;
        collect(tasks,new LinkedHashSet<String>(),true);
    }

    // Only direct paths of a top-level exclusive fork have a single active subscription.
    private static void collect(JSONArray tasks,Set<String> names,boolean main) {
        for(int i=0;i<tasks.size();i++) {
            if (!(tasks.get(i) instanceof JSONObject)) continue;
            JSONObject task=tasks.getJSONObject(i);
            if (main && task.get("branch") instanceof JSONObject) {
                JSONObject fork=task.getJSONObject("branch");
                if ((!fork.containsKey("type") || "exclusive".equalsIgnoreCase(ModelPlanService.text(fork.get("type")))) && fork.get("paths") instanceof JSONArray)
                    for(Object item:fork.getJSONArray("paths")) if(item instanceof JSONObject && ((JSONObject)item).get("tasks") instanceof JSONArray)
                        collect(((JSONObject)item).getJSONArray("tasks"),names,false);
            }
            if (!task.containsKey("signalWait")) continue;
            if (i==0 || i==tasks.size()-1 || !(tasks.get(i-1) instanceof JSONObject) || !(tasks.get(i+1) instanceof JSONObject)
                    || tasks.getJSONObject(i-1).containsKey("signalWait") || tasks.getJSONObject(i+1).containsKey("signalWait")
                    || task.size()!=2 || !(task.get("title") instanceof String) || task.getString("title").trim().isEmpty()
                    || !(task.get("signalWait") instanceof JSONObject))
                throw invalid("等待须位于主线或排他路径的人工任务之间，仅传 title 和 signalWait，不能连续等待");
            JSONObject spec=task.getJSONObject("signalWait");
            if (spec.size()!=1 || !(spec.get("name") instanceof String) || !spec.getString("name").matches("[A-Za-z][A-Za-z0-9_.-]{0,99}")
                    || !names.add(spec.getString("name")))
                throw invalid("signalWait 只接收唯一的 name 编码，固定关联当前实例");
        }
    }
    static JSONObject properties(String id,String modelId,JSONObject task,int no) {
        JSONObject ext=new JSONObject(true);
        ext.put("name",task.getJSONObject("signalWait").getString("name"));ext.put("range","processInstId");
        ext.put("meAt","");ext.put("inMapping","[]");ext.put("cancelActivityck",false);
        JSONObject def=new JSONObject(true);
        def.put("id","ICSED_"+id);def.put("name","");def.put("itemDefinition","");def.put("extension",ext);
        JSONArray defs=new JSONArray();defs.add(def);
        JSONObject p=new JSONObject(true);
        p.put("id",id);p.put("processDefId",modelId);p.put("name",task.getString("title"));p.put("no",no);
        p.put("processElemenetType","intermediateCatchEvent");p.put("eventDefinitions",defs);
        p.put("incoming",new JSONArray());p.put("outgoing",new JSONArray());p.put("processDefinition",new JSONObject());
        return p;
    }
    static void declare(JSONArray tasks,JSONObject props) {
        JSONArray signals=props.getJSONArray("signals");
        if (signals==null) signals=new JSONArray();
        Set<String> present=new HashSet<>();
        for (Object value:signals) if (value instanceof JSONObject) present.add(((JSONObject)value).getString("name"));
        Set<String> names=new LinkedHashSet<>();
        collect(tasks,names,true);
        for (String name:names) {
            if (present.add(name)) {
                JSONObject entry=new JSONObject(true);entry.put("name",name);
                entry.put("id","obj_"+UUID.randomUUID().toString().replace("-",""));signals.add(entry);
            }
        }
        if (!signals.isEmpty()) props.put("signals",signals);
    }
    private static McpServiceException invalid(String reason) {return new McpServiceException("INVALID_SIGNAL_WAIT",reason);}
}
