package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bpmn.constant.UserTaskRuntimeConst;
import com.actionsoft.bpms.bpmn.engine.model.def.UserTaskModel;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.org.model.UserModel;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.handler.McpActionHandler;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import java.io.*;
import java.util.*;
import java.util.concurrent.Semaphore;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;

/** Direct assignee only. Native worklist operations, no client-provided command or comment ID. */
public final class TaskCollaboration63 implements McpActionHandler {
    private static final int NORMAL=UserTaskRuntimeConst.STATE_TYPE_TRANSACT;
    private static final int WAIT=UserTaskRuntimeConst.STATE_TYPE_WAIT;
    private static final int ADHOC=UserTaskRuntimeConst.STATE_TYPE_ADHOC;
    private static final String PREFIX="CLIENT_BPM_TASK_";
    private final PlatformCmdClient api=new PlatformCmdClient();
    @Override public String actionCode() {return "task.collaborate";}

    @Override public Map<String,Object> execute(UserContext user,McpCapabilityDefinition capability,Map<String,Object> input) {
        String id=text(input,"taskInstanceId"), op=text(input,"operation"), target=text(input,"target"), reason=text(input,"comment");
        validate(op,id,target,reason,user.getUID());
        TaskInstance task=mine(user,id);
        String lockKey="collaboration:"+task.getProcessInstId();
        Semaphore lock=ApplyLocks.acquire(lockKey);
        try {
            task=mine(user,id);
            String pid=task.getProcessInstId();
            UserTaskModel model=SDK.getRepositoryAPI().getUserTaskModel(task.getProcessDefId(),task.getActivityDefId());
            if (model==null) throw invalid("人工节点不存在");
            TaskClaim63.requireReceived(task,model);
            List<TaskInstance> before=active(pid,task.getActivityDefId());
            if (!target.isEmpty()) {
                UserModel recipient=SDK.getORGAPI().getUser(target);
                if (recipient==null || recipient.isClosed() || !target.equals(recipient.getUID())) throw invalid("目标账户不可用");
            }
            int state=task.getState();
            boolean sign="addSign".equals(op), done="finishSign".equals(op), transfer="transfer".equals(op);
            boolean add="addParticipant".equals(op), remove="removeParticipant".equals(op);
            if (state!=(done?ADHOC:"takeBackSign".equals(op)?WAIT:NORMAL)) throw invalid("当前任务状态与协办操作不匹配");
            if ((sign || transfer || add) && before.stream().anyMatch(t -> target.equals(t.getTarget()))) throw invalid("目标已是该节点的办理人");
            if (!Collaboration63.standardAddress(model.getAddressConfig())) throw invalid("请使用原生页面核对该节点自定义地址簿范围");
            String sid=user.getSessionId();
            Map<String,String> params=new LinkedHashMap<>();params.put("taskInstId",id);params.put("processInstId",pid);
            String cmd;
            if (add || remove) {
                if (model.getSequential()!=1 || (add?!model.isAddUser():!model.isRemoveUser())) throw invalid("请核对并签和增减人员开关");
                if (before.stream().anyMatch(t -> t.getState()!=NORMAL)) throw invalid("存在沟通或等待任务，请先处理");
                if (remove && (before.size()<2 || before.stream().filter(t -> target.equals(t.getTarget())).count()!=1))
                    throw invalid("只能移除另一条尚未办理的并签任务");
                Map<String,String> ids=Collections.singletonMap("taskInstId",id);
                JSONObject candidates=api.call(sid,"CLIENT_BPM_MAIN_TASKINST_GETTARGET",ids);
                if(remove && (candidates.getJSONArray("targets")==null || candidates.getJSONArray("targets").stream()
                        .noneMatch(o -> target.equals(((JSONObject)o).getString("uid"))))) throw invalid("目标不在平台可移除清单中");
                params.remove("processInstId");params.put("operate",add?"add":"delete");params.put("targets",target);
                params.put("commentMsg",reason);cmd="CLIENT_BPM_MAIN_TASKINST_CHANGETARGET";
            } else if ("takeBackSign".equals(op)) {
                if (before.size()!=2 || before.stream().noneMatch(t -> id.equals(t.getParentTaskInstId()) && t.getState()==ADHOC))
                    throw invalid("仅支持当前办理人发起的一条未完成加签");
                cmd=PREFIX+"ADHOC_TASK_TAKEBACK";
            } else {
                if (transfer && !model.isDelegateTask()) throw invalid("该节点未开启转办");
                if ((sign || done) && !Arrays.asList(String.valueOf(model.getDynamicBehaviorType()).trim().split("\\s+")).contains("2"))
                    throw invalid("该节点未开启加签");
                if (sign && before.size()!=1) throw invalid("仅支持单人任务加签");
                String parentId=task.getParentTaskInstId();
                if (done && (before.size()!=2 || before.stream().noneMatch(t -> t.getId().equals(parentId) && t.getState()==WAIT)))
                    throw invalid("未找到等待中的加签发起任务");
                cmd=PREFIX+(transfer?"DELEGATE_TASK":done?"ADHOC_TASK_OK":"ADHOC_TASK");
                Map<String,String> page=new LinkedHashMap<>(params);page.put("appId",task.getAppId());
                if(sign) page.put("activeType","2");
                Map<String,String> fields=dialog(api.callPage(sid,cmd+"_PAGE",page),id);
                if (transfer) {
                    params.put("participant",target);params.put("opinion",reason);params.put("commentId",fields.get("commentId"));
                } else {
                    JSONObject info=new JSONObject(true);info.put("msg",reason);info.put("commentId",fields.get("commentId"));
                    info.put("isCommentCreate",fields.get("isCreate"));info.put("hasFiles",false);
                    if (sign) {
                        if (!fields.containsKey("sign") || text(fields,"title").isEmpty()) throw invalid("加签页面配置不完整");
                        params.put("participant",target);params.put("title",fields.get("title"));params.put("type","2");
                    } else info.put("commentOption",text(fields,"actionName").isEmpty()?"加签完毕":fields.get("actionName"));
                    params.put("commentInfo",info.toJSONString());
                }
            }
            if (mine(user,id).getState()!=state || !snapshot(before).equals(snapshot(active(pid,task.getActivityDefId()))))
                throw invalid("待办已变化，请重新确认");
            api.callEnvelope(sid,cmd,params);
            List<TaskInstance> after=active(pid,task.getActivityDefId());
            boolean ok;
            if (transfer) ok=after.stream().anyMatch(t -> id.equals(t.getId()) && target.equals(t.getTarget()));
            else if (sign) ok=after.stream().anyMatch(t-> t.getState()==ADHOC && target.equals(t.getTarget()) && id.equals(t.getParentTaskInstId()));
            else if (done || "takeBackSign".equals(op)) {
                String parent=done?task.getParentTaskInstId():id;
                ok=after.size()==1 && after.get(0).getId().equals(parent) && after.get(0).getState()==NORMAL;
            } else ok=after.size()==before.size()+(add?1:-1) && after.stream().anyMatch(t->target.equals(t.getTarget()))==add;
            if(!ok) throw new McpServiceException("COLLABORATION_NOT_VERIFIED","请求已发出，待办变化与预期不符，请先查历史和当前待办，勿盲目重试");
            Map<String,Object> result=new LinkedHashMap<>();result.put("processInstanceId",pid);result.put("taskInstanceId",id);
            result.put("operation",op);result.put("nodeTaskCount",after.size());result.put("verified",true);return result;
        } finally { ApplyLocks.release(lockKey,lock); }
    }
    private static Map<String,String> snapshot(List<TaskInstance> rows) {
        Map<String,String> result=new HashMap<>();
        for(TaskInstance t:rows) result.put(t.getId(),t.getTarget()+":"+t.getState());
        return result;
    }
    private static TaskInstance mine(UserContext user,String id) {
        List<TaskInstance> rows=SDK.getTaskQueryAPI().target(user.getUID()).ids(Collections.singletonList(id))
                .userTaskOfWorking().activeTask().filterTrash(true).listPage(0,2);
        if (rows==null || rows.size()!=1 || !id.equals(rows.get(0).getId()) || !user.getUID().equals(rows.get(0).getTarget()))
            throw new McpServiceException("TASK_NOT_MINE","只允许操作本人当前直接待办");
        return rows.get(0);
    }
    private static List<TaskInstance> active(String instance,String node) {
        List<TaskInstance> result=SDK.getTaskQueryAPI().processInstId(instance).activityDefId(node).activeTask().filterTrash(true).listPage(0,101);
        if(result==null || result.size()>100) throw invalid("无法完整核对当前节点待办");
        return result;
    }
    static void validate(String op,String id,String target,String reason,String uid) {
        if (id.isEmpty() || !Arrays.asList("transfer","addSign","finishSign","takeBackSign","addParticipant","removeParticipant").contains(op))
            throw invalid("缺少任务 ID 或协办动作无效");
        boolean needsTarget=!"finishSign".equals(op) && !"takeBackSign".equals(op);
        if (needsTarget==target.isEmpty() || (!target.isEmpty() && (!target.matches("[\\p{L}\\p{N}_.@-]+") || target.equalsIgnoreCase(uid))))
            throw invalid("请按动作要求提供一个不同于本人的目标账号");
        if (reason.isEmpty() || reason.length()>200 || reason.matches("(?s).*[<>\\p{Cntrl}].*")) throw invalid("请提供不超过200字的单行纯文本说明");
    }
    static Map<String,String> dialog(String html,String taskId) {
        Map<String,String> fields=new HashMap<>();
        try {
            new ParserDelegator().parse(new StringReader(html),new HTMLEditorKit.ParserCallback(){
                @Override public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attrs,int pos) {
                    if(tag!=HTML.Tag.INPUT) return;
                    String key=(String)attrs.getAttribute(HTML.Attribute.NAME),value=(String)attrs.getAttribute(HTML.Attribute.VALUE);
                    if (key==null || value==null) return;
                    if ("activeType".equals(key) && "2".equals(value)) fields.put("sign","2");
                    if (Arrays.asList("taskInstId","commentId","isCreate","title","actionName").contains(key)) fields.put(key,value);
                }
            },true);
        } catch (IOException ex) { throw invalid("无法读取平台协办页面"); }
        if (!taskId.equals(fields.get("taskInstId")) || text(fields,"commentId").isEmpty()) throw invalid("原生协办页面缺少任务或意见标识");
        return fields;
    }
    private static String text(Map<String,?> input,String key) {return ModelPlanService.text(input.get(key));}
    private static McpServiceException invalid(String message) {return new McpServiceException("INVALID_COLLABORATION",message);}
}
