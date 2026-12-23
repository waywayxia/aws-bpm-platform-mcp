package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 6.3 structured forks. Resolve sibling task IDs and join inputs only after all paths have been drawn. */
final class ParallelBranch63 {
    private ParallelBranch63() {}

    static void validate(JSONObject input) {
        if (input.containsKey("menuActions")) throw invalid("menuActions 应放在分流前的人工任务");
        if (input.containsKey("branchReturn")) throw invalid("branchReturn 应放在并行路径的人工节点上");
        JSONArray tasks=input.getJSONArray("tasks");
        if (tasks==null) return;
        int forks=0;
        boolean returning=false;
        for (Object value : tasks) {
            JSONObject task=object(value,"tasks[]");
            if (task.containsKey("branchReturn")) throw invalid("branchReturn 仅用于并行路径内的人工节点");
            if (task.containsKey("menuActions") && !task.containsKey("branch")) throw invalid("menuActions 需要后续分支");
            if (!task.containsKey("branch")) continue;
            forks++;
            JSONObject branch=object(task.get("branch"),"branch");
            String type=branch.containsKey("type") ? ModelPlanService.text(branch.get("type")).toLowerCase(Locale.ROOT) : "exclusive";
            if (!Arrays.asList("parallel","exclusive","inclusive").contains(type)) throw invalid("未知 branch.type，请用 parallel、exclusive 或 inclusive");
            boolean parallel="parallel".equals(type);
            JSONArray paths=array(branch.get("paths"),"branch.paths");
            ConditionalBranch63.validate(task,paths);
            if (parallel && paths.size()<2) throw invalid("并行网关至少需要两条独立路径");
            if (branch.containsKey("menuActions")) throw invalid("menuActions 应放在人工任务");
            if (branch.containsKey("branchReturn")) throw invalid("请在具体路径的 tasks[] 节点配置 branchReturn");
            boolean hasReturn=false;
            for (Object item : paths) {
                JSONObject path=object(item,"paths[]");
                if (path.containsKey("menuActions")) throw invalid("menuActions 应放在人工任务");
                if (path.containsKey("branchReturn")) throw invalid("请在路径内的人工节点配置 branchReturn");
                if (parallel && (path.containsKey("condition") || (path.containsKey("default") && !Boolean.FALSE.equals(path.get("default")))))
                    throw invalid("并行网关会执行全部路径，请移除条件和默认出线，按条件选路请用排他或包容网关");
                for (Object child : array(path.get("tasks"),"paths[].tasks")) {
                    JSONObject sub=object(child,"paths[].tasks[]");
                    if (sub.containsKey("signalWait") && !"exclusive".equals(type)) throw invalid("仅支持主线或第一层排他路径中的信号等待");
                    if (sub.containsKey("menuActions") && !sub.containsKey("branch")) throw invalid("menuActions 需要后续分支");
                    if (sub.containsKey("branch")) {
                        if (parallel || sub.containsKey("branchReturn")) throw invalid("并行网关与跨路径退回不支持嵌套");
                        validateInner(sub);
                    }
                    if (parallel && sub.get("commentModels") instanceof JSONArray) {
                        for (Object menu : sub.getJSONArray("commentModels")) {
                            if ("JUMP_TO_USERSTART".equals(object(menu,"commentModels[]").getString("actionType")))
                                throw invalid("并行路径退回起草请用 branchReturn=start，避免遗留其他待办或汇聚令牌");
                        }
                    }
                    if (!sub.containsKey("branchReturn")) continue;
                    if (!parallel || !"start".equals(sub.get("branchReturn")) || sub.containsKey("commentModels")
                            || sub.containsKey("terminateAction") || sub.containsKey("returnAction") || sub.containsKey("parallelReturn"))
                        throw invalid("branchReturn=start 只用于并行分支，不能混用其他菜单");
                    hasReturn=true;
                }
            }
            if (hasReturn) {
                returning=true;
                for (Object item : paths) for (Object child : ((JSONObject)item).getJSONArray("tasks")) {
                    JSONObject sub=(JSONObject)child;
                    JSONObject route=sub.getJSONObject("route");
                    if (route==null || !"fixedUsers".equals(route.getString("type")) || !(route.get("users") instanceof JSONArray)
                            || route.getJSONArray("users").size()!=1 || !single(sub))
                        throw invalid("并行退回快捷方式要求各路径的每个节点固定一名办理人");
                }
            }
        }
        if (returning && (forks!=1 || !single(tasks.getJSONObject(0)) || tasks.getJSONObject(0).getJSONObject("route")==null
                || !"creator".equals(tasks.getJSONObject(0).getJSONObject("route").getString("type"))))
            throw invalid("并行退回快捷方式要求申请人单人起草和一组并行网关");
    }

    /** One conditional gateway inside an exclusive or inclusive path. */
    private static void validateInner(JSONObject owner) {
        JSONObject branch=object(owner.get("branch"),"branch");
        String type=branch.containsKey("type") ? ModelPlanService.text(branch.get("type")).toLowerCase(Locale.ROOT) : "exclusive";
        if (!Arrays.asList("exclusive","inclusive").contains(type) || branch.containsKey("branchReturn"))
            throw invalid("内层仅支持排他或包容网关");
        JSONArray paths=array(branch.get("paths"),"branch.paths");
        ConditionalBranch63.validate(owner,paths);
        for (Object item:paths) {
            JSONObject path=object(item,"paths[]");
            if (path.containsKey("branchReturn")) throw invalid("嵌套网关不支持跨路径退回");
            for (Object value:array(path.get("tasks"),"paths[].tasks")) {
                JSONObject t=object(value,"路径任务");
                if (t.containsKey("branch") || t.containsKey("signalWait") || t.containsKey("menuActions")
                        || t.containsKey("branchReturn") || t.containsKey("parallelReturn"))
                    throw invalid("最多两层条件网关，最内层只支持顺序人工任务");
            }
        }
    }

    private static boolean single(JSONObject t) {
        return Arrays.asList("","-1").contains(ModelPlanService.text(t.get("sign"))) && !t.containsKey("signalWait");
    }
    private static JSONObject object(Object value,String key) {
        if (!(value instanceof JSONObject)) throw invalid(key+" 必须是对象");
        return (JSONObject)value;
    }
    private static JSONArray array(Object value,String key) {
        if (!(value instanceof JSONArray) || ((JSONArray)value).isEmpty()) throw invalid(key+" 必须是非空数组");
        return (JSONArray)value;
    }
    static void bind(List<JSONObject> paths,List<List<String>> chains,String join,List<String> incoming,Map<String,String> targets) {
        for (int i=0;i<paths.size();i++) {
            JSONArray tasks=paths.get(i).getJSONArray("tasks");
            for (int j=0;j<tasks.size();j++) {
                if (!tasks.getJSONObject(j).containsKey("branchReturn")) continue;
                List<String> siblings=new ArrayList<>(), arrivals=new ArrayList<>();
                for (int k=0;k<chains.size();k++) if (k!=i) {
                    siblings.addAll(chains.get(k));
                    if (incoming.get(k).isEmpty()) throw invalid("未找到对应的汇聚入线");
                    arrivals.add("i:"+join+":"+incoming.get(k));
                }
                targets.put(chains.get(i).get(j),String.join(",",siblings)+"|"+String.join(",",arrivals));
            }
        }
    }
    static JSONArray menu(String target) {
        JSONArray menus=MultiApproval63.menu();
        menus.getJSONObject(1).put("targetDefId",target);
        return menus;
    }
    private static McpServiceException invalid(String message) {return new McpServiceException("INVALID_BRANCH",message);}
}
