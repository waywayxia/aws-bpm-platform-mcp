package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** Process flags and visible, process-local lifecycle events for a minimal 6.3 definition. */
final class FlowControl63 {
    private FlowControl63() {}
    static final List<String> EVENTS=Arrays.asList("PROCESS_AFTER_RESTART","PROCESS_AFTER_TERMINATE","PROCESS_AFTER_COMPLETE");
    static boolean configured(Map<?,?> input) {
        return input.containsKey("allowTaskUndo") || input.containsKey("allowProcessRevocation") || input.containsKey("processListeners");
    }
    static void apply(JSONObject input, JSONObject props) {
        if (!configured(input)) return;
        if (!(input.get("tasks") instanceof JSONArray) || input.getJSONArray("tasks").isEmpty())
            throw invalid("流程控制参数需要 tasks 数组");
        flag(input,props,"allowTaskUndo","isCancelTask");
        flag(input,props,"allowProcessRevocation","isCancelProcess");
        if (input.containsKey("processListeners")) {
            if (!(input.get("processListeners") instanceof JSONArray) || input.getJSONArray("processListeners").isEmpty())
                throw invalid("processListeners 需要非空事件数组");
            JSONArray entries=input.getJSONArray("processListeners");
            Set<String> events=new HashSet<>();
            for(Object v:entries) {
                if (!(v instanceof JSONObject)) throw invalid("流程事件需要 event 和 clazz");
                JSONObject e=(JSONObject)v;
                if(e.size()!=2 || !EVENTS.contains(e.get("event")) || !events.add(e.getString("event"))
                   || !(e.get("clazz") instanceof String) || !TaskListeners63.validClass(e.getString("clazz")))
                    throw invalid("流程事件类型不支持、重复或类名无效");
            }
            JSONArray result=new JSONArray();
            if (props.containsKey("executionListeners")) {
                JSONArray old=props.getJSONArray("executionListeners");
                if(old!=null) for(Object o:old) {
                    if(!(o instanceof JSONObject) || events.contains(((JSONObject)o).getString("event")))
                        throw invalid("既有流程事件冲突，请先读取原定义");
                    result.add(o);
                }
            }
            result.addAll(entries);props.put("executionListeners",result);
        }
    }
    static void validateMenu(JSONObject task) {
        if (!task.containsKey("terminateAction")) return;
        if (task.containsKey("commentModels") || task.containsKey("returnAction") || task.containsKey("branch")
                || task.containsKey("signalWait") || !(task.get("terminateAction") instanceof JSONObject))
            throw invalid("terminateAction 仅限人工节点，不能与自定义菜单、退回快捷方式同时使用");
        JSONObject spec=task.getJSONObject("terminateAction");
        if(!Collections.singleton("name").containsAll(spec.keySet())) throw invalid("terminateAction 只支持 name");
        if (spec.containsKey("name")) {
            String name=ModelPlanService.text(spec.get("name"));
            if (!(spec.get("name") instanceof String) || !name.matches("[\\p{L}\\p{N} _-]{1,40}")
                    || "提交".equals(name) || "同意".equals(name)) throw invalid("终止菜单名称无效或与正常提交冲突");
        }
    }
    static JSONArray menu(JSONObject task) {
        validateMenu(task);
        JSONObject spec=task.getJSONObject("terminateAction");
        String name=spec.containsKey("name") ? spec.getString("name").trim() : "终止";
        JSONArray result=new JSONArray();
        result.add(ProcessDefineBuilder.comment("提交","",true));
        result.add(ProcessDefineBuilder.comment(name,"TERMINATE_EVENT",false));
        return result;
    }
    private static void flag(JSONObject input,JSONObject props,String key,String dest) {
        if (!input.containsKey(key)) return;
        if (!(input.get(key) instanceof Boolean)) throw invalid(key+" 需要布尔值");
        props.put(dest,input.get(key));
    }
    private static McpServiceException invalid(String detail) {return new McpServiceException("INVALID_FLOW_CONTROL",detail);}
}
