package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bpmn.engine.model.run.TaskCommentTempModel;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.api.TaskAPI;
import java.util.List;
import java.util.Map;

/** Forward task completion stages an actual audit comment before completing the task. */
public final class TaskCommentSupport {
    private TaskCommentSupport() {}
    public record Action(String name,String type,boolean defaultAction,String target) {
        public Action(String name,String type,boolean defaultAction) {this(name,type,defaultAction,"");}
        boolean boundReturn() {
            if (defaultAction || target==null) return false;
            String id="obj_[a-zA-Z0-9_-]{1,64}";
            if ("JUMP_TO_USERTASK".equals(type)) return target.matches(id);
            if ("JUMP_TO_SPECIFY_USERTASK".equals(type)) return target.matches("%"+id);
            if (!"JUMP_TO_USERSTART".equals(type) || !"退回申请".equals(name)) return false;
            String[] parts=target.split("\\|",-1);
            if (parts.length!=2 || !parts[1].contains(",")) return false;
            for (String node:parts[0].split(",",-1)) if (!node.matches(id)) return false;
            boolean incoming=false;
            for (String line:parts[1].split(",",-1)) {
                if (!line.matches("[io]:"+id+":"+id)) return false;
                incoming |= line.startsWith("i:");
            }
            return incoming;
        }
    }
    record Draft(String actionName,String message) {}
    interface Operations {
        Draft draft() throws Exception;
        void stage(String outcome,String comment) throws Exception;
        void complete() throws Exception;
    }
    public static String complete(TaskAPI api,TaskInstance task,UserContext user,List<Action> actions,Map<String,Object> payload) {
        return complete(new Operations() {
            public Draft draft() {
                TaskCommentTempModel draft=api.getCommentOfTemp(task.getId());
                return draft==null?null:new Draft(draft.getActionName(),draft.getMsg());
            }
            public void stage(String outcome,String comment) { api.setComment(task,outcome,comment); }
            public void complete() throws Exception { api.completeTask(task,user); }
        },"userTask".equals(task.getActivityType()),actions,payload);
    }
    static String complete(Operations api,boolean humanTask,List<Action> actions,Map<String,Object> payload) {
        String requested=text(payload.get("outcome"));
        String outcome=requested;
        if(humanTask) {
            try {
                Draft draft=api.draft();
                String selection=requested.isEmpty() && draft!=null?text(draft.actionName()):requested;
                outcome=select(actions,selection,requested,payload.get("comment"));
                if(draft==null || !requested.isEmpty() || payload.containsKey("comment")) {
                    String comment=payload.containsKey("comment")?escape(text(payload.get("comment"))):draft==null?"":text(draft.message());
                    api.stage(outcome,comment);
                }
            } catch(McpServiceException e){throw e;}
            catch(Exception e){throw new McpServiceException("TASK_COMMENT_FAILED","暂存审批意见失败",e);}
        }
        try { api.complete(); }
        catch(Exception e){throw new McpServiceException("TASK_COMPLETE_FAILED","办理任务失败；先回读任务与暂存意见再重试",e);}
        return outcome;
    }
    // A cached draft or an implicit default must never select a destructive operation.
    static String select(List<Action> actions,String selection,String explicit,Object comment) {
        List<Action> matches=actions.stream().filter(a->!selection.isEmpty() && selection.equals(text(a.name()))).toList();
        if(matches.size()>1) throw new McpServiceException("AMBIGUOUS_TASK_ACTION","同名审核菜单无法唯一定位");
        if(matches.size()==1 && ("BACK_TO_PRE_USERTASK".equals(matches.get(0).type())
                || "TERMINATE_EVENT".equals(matches.get(0).type()) || matches.get(0).boundReturn())) {
            if(!selection.equals(explicit) || !(comment instanceof String) || text(comment).isBlank())
                throw new McpServiceException("ACTION_COMMENT_REQUIRED","退回或终止必须显式传菜单名和非空意见");
            return selection;
        }
        return resolveAction(actions,selection);
    }
    static String resolveAction(List<Action> actions,String requested) {
        if(actions==null || actions.isEmpty())throw new McpServiceException("COMMENT_MODEL_MISSING","人工任务没有可用审核菜单，不能伪造审批记录");
        Action fallback=null;
        for(Action action:actions) {
            if(action==null)continue;
            if(requested.equals(text(action.name())) && !requested.isEmpty())return forward(action);
            if(action.defaultAction())fallback=action;
        }
        // Legacy schemas used 同意 as an implicit default. Use model default if no such menu exists.
        if(requested.isEmpty() || "同意".equals(requested)) {
            if(fallback==null)throw new McpServiceException("OUTCOME_REQUIRED","模型没有默认审核动作，请明确指定向前提交动作");
            return forward(fallback);
        }
        throw new McpServiceException("INVALID_OUTCOME","审核菜单不存在；请核对当前节点的菜单名");
    }
    private static String forward(Action action) {
        if(!text(action.type()).isEmpty())throw new McpServiceException("UNSUPPORTED_TASK_ACTION","不支持该菜单类型或隐式退回/终止");
        return text(action.name());
    }
    private static String escape(String text) {
        return text.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;").replace("\"","&quot;").replace("'","&#39;");
    }
    private static String text(Object value){return value==null?"":String.valueOf(value).trim();}
}
