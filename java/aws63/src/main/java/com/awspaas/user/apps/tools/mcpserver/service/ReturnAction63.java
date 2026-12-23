package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/** Compile one non-default return menu on a linear 6.3 user-task chain. */
final class ReturnAction63 {
    private ReturnAction63() {}
    static void validate(JSONObject spec) {
        if (spec.containsKey("returnAction")) throw invalid("returnAction 请放在 tasks[] 的人工节点上");
        JSONArray tasks=spec.getJSONArray("tasks");
        if (tasks==null || !usesReturn(tasks)) return;
        for (int i=0;i<tasks.size();i++) {
            JSONObject task=tasks.getJSONObject(i);
            String sign=ModelPlanService.text(task.get("sign"));
            if (task.containsKey("branch") || task.containsKey("signalWait") || (!sign.isEmpty() && !"-1".equals(sign)))
                throw invalid("returnAction 仅适用于无网关、无会签、无等待的顺序人工任务");
            if (!task.containsKey("returnAction")) continue;
            if (i==0 || task.containsKey("commentModels") || !(task.get("returnAction") instanceof JSONObject))
                throw invalid("首节点不能退回，returnAction 需要对象且与 commentModels 互斥");
            JSONObject action=task.getJSONObject("returnAction");
            if (!Arrays.asList("name","target","resume").containsAll(action.keySet())) throw invalid("退回配置包含未知参数");
            if (action.containsKey("resume") && !(action.get("resume") instanceof Boolean)) throw invalid("resume 须为布尔值");
            if (action.getBooleanValue("resume") && !action.containsKey("target")) throw invalid("补正直送需指定 target");
            String name=name(action);
            if (!name.matches("[\\p{L}\\p{N} _-]{1,40}") || "提交".equals(name) || "同意".equals(name))
                throw invalid("退回菜单请使用与提交、同意不同的简短名称");
            if (action.containsKey("target")) targetIndex(tasks,i,action);
        }
    }
    private static boolean usesReturn(JSONArray tasks) {
        for (Object value:tasks) {
            if (!(value instanceof JSONObject)) continue;
            JSONObject task=(JSONObject)value;
            if (task.containsKey("returnAction")) return true;
            JSONObject branch=task.getJSONObject("branch");
            if (branch!=null && branch.getJSONArray("paths")!=null)
                for (Object path:branch.getJSONArray("paths")) if (path instanceof JSONObject) {
                    JSONArray inner=((JSONObject)path).getJSONArray("tasks");
                    if (inner!=null && usesReturn(inner)) return true;
                }
        }
        return false;
    }
    private static int targetIndex(JSONArray tasks,int index,JSONObject action) {
        String title=string(action,"target");
        int match=-1;
        for (int j=0;j<tasks.size();j++) if (title.equals(ModelPlanService.text(tasks.getJSONObject(j).get("title")))) {
            if (match!=-1) throw invalid("退回目标节点名重复："+title);
            match=j;
        }
        if (match<0 || match>=index) throw invalid("target 须是当前节点之前的唯一人工节点名称");
        return match;
    }
    static JSONObject bind(JSONObject task,JSONArray tasks,int index,Map<Integer,String> previous) {
        if (!task.containsKey("returnAction")) return task;
        JSONObject action=task.getJSONObject("returnAction");
        String type="BACK_TO_PRE_USERTASK",target="";
        if (action.containsKey("target")) {
            String id=previous.get(targetIndex(tasks,index,action));
            if (id==null) throw invalid("无法定位目标人工节点");
            boolean resume=action.getBooleanValue("resume");
            type=resume?"JUMP_TO_USERTASK":"JUMP_TO_SPECIFY_USERTASK";
            target=resume?id:"%"+id;
        }
        JSONObject back=ProcessDefineBuilder.comment(name(action),type,false);
        back.put("targetDefId",target);
        back.put("validateForm",false);back.put("isValidateForm",false);
        JSONArray menus=new JSONArray();menus.add(ProcessDefineBuilder.comment("提交","",true));menus.add(back);
        JSONObject result=new JSONObject(true);result.putAll(task);result.put("commentModels",menus);
        return result;
    }
    private static String name(JSONObject a) {return a.containsKey("name")?string(a,"name"):"退回";}
    private static String string(JSONObject a,String key) {
        if (!(a.get(key) instanceof String) || a.getString(key).trim().isEmpty()) throw invalid(key+" 须为非空文本");
        return a.getString(key).trim();
    }
    private static McpServiceException invalid(String message) {return new McpServiceException("INVALID_RETURN_ACTION",message);}
}
