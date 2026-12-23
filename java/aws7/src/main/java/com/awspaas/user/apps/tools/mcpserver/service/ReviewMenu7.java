package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** Sequential reviews and one isolated split returning to its creator. Keep full native menus independent. */
final class ReviewMenu7 {
    private ReviewMenu7() {}
    private static boolean special(JSONObject t) {
        return t.containsKey("returnAction") || t.containsKey("terminateAction");
    }
    static void validate(JSONObject process) {
        if(process.containsKey("allowProcessRevocation") && !(process.get("allowProcessRevocation") instanceof Boolean))
            throw invalid("allowProcessRevocation 必须为布尔值");
        if (process.containsKey("allowTaskUndo") && !(process.get("allowTaskUndo") instanceof Boolean))
            throw invalid("allowTaskUndo 必须为布尔值");
        JSONArray tasks=process.getJSONArray("tasks");
        if (process.containsKey("branchReturn")) throw invalid("branchReturn 只允许放在路径内的人工节点");
        boolean simple=true, hasShortcut=false;
        for(int i=0;i<tasks.size();i++) {
            JSONObject t=tasks.getJSONObject(i);
            if(t.containsKey("branchReturn")) throw invalid("branchReturn 只允许放在路径内的人工节点");
            if(t.containsKey("branch") || t.containsKey("signalWait") || t.containsKey("sign")) simple=false;
            if(t.get("branch") instanceof JSONObject branch && branch.get("paths") instanceof JSONArray paths)
                validatePaths(tasks, i, branch, paths);
            if(!special(t)) continue;
            hasShortcut=true;
            if(i==0) throw invalid("首节点不能使用复核菜单快捷配置");
            name(t);
            JSONObject back=t.getJSONObject("returnAction");
            if (back!=null && back.containsKey("target")) targetIndex(tasks,i,back);
        }
        if(!simple && hasShortcut) throw invalid("退回和终止快捷配置仅用于顺序人工任务");
    }
    private static void validatePaths(JSONArray tasks, int index, JSONObject branch, JSONArray paths) {
        if (branch.containsKey("branchReturn")) throw invalid("branchReturn 应配置在具体人工节点");
        boolean used=false;
        List<JSONObject> children=new ArrayList<>();
        for (Object raw:paths) {
            if (!(raw instanceof JSONObject path) || path.containsKey("branchReturn")
                    || !(path.get("tasks") instanceof JSONArray nested)) throw invalid("分支路径需要 tasks 数组");
            for (Object item:nested) {
                if (!(item instanceof JSONObject child) || special(child)) throw invalid("路径内不支持顺序退回或终止快捷配置");
                children.add(child);
                if (child.containsKey("branchReturn")) {
                    if (!"start".equals(child.get("branchReturn"))) throw invalid("branchReturn 仅支持 start");
                    used=true;
                }
            }
        }
        if (!used) return;
        if (index!=0 || paths.size()<2 || !("parallel".equals(branch.getString("type")) || "inclusive".equals(branch.getString("type")))
                || !(tasks.getJSONObject(0).get("route") instanceof JSONObject start) || !"creator".equals(start.get("type")))
            throw invalid("分支退回仅支持申请人起草后的一组并行或包容路径");
        for (int i=0;i<tasks.size();i++) {
            JSONObject t=tasks.getJSONObject(i);
            if (i>0 && t.containsKey("branch")) throw invalid("分支退回仅支持一组网关");
            children.add(t);
        }
        for (JSONObject child:children) {
            if (child!=tasks.getJSONObject(0) && child.containsKey("branch")) throw invalid("分支退回不支持嵌套网关");
            for (String key:List.of("sign","firstReceive","parallelReturn","signalWait","collaboration","commentModels","menuActions"))
                if (child.containsKey(key)) throw invalid("分支退回不能混用 "+key);
            JSONObject route=child.getJSONObject("route");
            if (route==null || !("creator".equals(route.getString("type")) || ("fixedUsers".equals(route.getString("type"))
                    && route.get("users") instanceof JSONArray users && users.size()==1 && users.get(0) instanceof String uid
                    && uid.matches("[\\p{L}\\p{N}_.@-]{1,64}")))) throw invalid("分支退回仅支持申请人或固定单人");
        }
    }

    private static int targetIndex(JSONArray tasks,int index,JSONObject spec) {
        if (!(spec.get("target") instanceof String name) || name.isBlank()) throw invalid("target 需要节点名称");
        int found=-1;
        for (int i=0;i<tasks.size();i++) if (name.equals(tasks.getJSONObject(i).getString("title"))) {
            if (found>=0) throw invalid("退回目标名称重复");
            found=i;
        }
        if (found<0 || found>=index) throw invalid("退回目标须为前序唯一人工节点");
        return found;
    }

    static JSONObject bind(JSONObject task, JSONArray tasks, int index, List<String> previous) {
        JSONObject spec=task.getJSONObject("returnAction");
        if (spec==null || !spec.containsKey("target")) return task;
        String id=previous.get(targetIndex(tasks,index,spec));
        boolean resume=spec.getBooleanValue("resume");
        JSONObject bound=new JSONObject(true);
        bound.putAll(task);
        bound.remove("returnAction");
        bound.put("commentModels", pair(name(task),resume?"JUMP_TO_USERTASK":"JUMP_TO_SPECIFY_USERTASK",resume?id:"%"+id));
        return bound;
    }

    static JSONArray pair(String name,String type,String target) {
        JSONObject menu=ProcessDefineBuilder.comment(name,type,false);
        menu.put("targetDefId",target);
        menu.put("validateForm",false);menu.put("isValidateForm",false);
        JSONArray menus=new JSONArray();menus.add(ProcessDefineBuilder.comment("提交","",true));menus.add(menu);
        return menus;
    }

    // Bind only after the actual split and join link IDs exist. Never accept a raw cleanup string.
    static Map<String,String> cleanup(List<JSONObject> paths,List<List<String>> chains,String split,String join,
                                      List<String> outputs,List<String> inputs,boolean inclusive) {
        Map<String,String> targets=new HashMap<>();
        for (int i=0;i<paths.size();i++) {
            JSONArray tasks=paths.get(i).getJSONArray("tasks");
            for (int k=0;k<tasks.size();k++) if (tasks.getJSONObject(k).containsKey("branchReturn")) {
                List<String> siblings=new ArrayList<>(), lines=new ArrayList<>();
                for (int j=0;j<chains.size();j++) {
                    if (i!=j) siblings.addAll(chains.get(j));
                    // 7 skips cleanup for a single line without a comma. Reset all inbound
                    // edges of this join, including the returning path (not yet arrived).
                    if (i!=j || !inclusive) lines.add("i:"+join+":"+inputs.get(j));
                    if (inclusive) lines.add("o:"+split+":"+outputs.get(j));
                }
                targets.put(chains.get(i).get(k),String.join(",",siblings)+"|"+String.join(",",lines));
            }
        }
        return targets;
    }
    private static String name(JSONObject t) {
        boolean back=t.containsKey("returnAction");
        if(t.containsKey("commentModels") || (back && t.containsKey("terminateAction")))
            throw invalid("仅能选择一种菜单配置");
        if(!(t.get(back?"returnAction":"terminateAction") instanceof JSONObject spec)
                || !(back?Set.of("name","target","resume"):Set.of("name")).containsAll(spec.keySet())) throw invalid("快捷菜单参数错误");
        if (spec.containsKey("resume") && (!(spec.get("resume") instanceof Boolean) || !spec.containsKey("target")))
            throw invalid("resume 须为布尔值并指定 target");
        if(!spec.containsKey("name")) return back?"退回修改":"终止";
        if(!(spec.get("name") instanceof String n) || !n.matches("[\\p{L}\\p{N}_-]{1,40}") || Set.of("提交","同意").contains(n))
            throw invalid("菜单名称无效或与向前动作冲突");
        return n;
    }
    static JSONArray menus(JSONObject t) {
        boolean back=t.containsKey("returnAction");
        JSONObject menu=ProcessDefineBuilder.comment(name(t),back?"BACK_TO_PRE_USERTASK":"TERMINATE_EVENT",false);
        if(back) {menu.put("validateForm",false);menu.put("isValidateForm",false);}
        JSONArray result=new JSONArray();
        result.add(ProcessDefineBuilder.comment("提交","",true));result.add(menu);
        return result;
    }
    private static McpServiceException invalid(String message) {return new McpServiceException("INVALID_REVIEW_MENU",message);}
}
