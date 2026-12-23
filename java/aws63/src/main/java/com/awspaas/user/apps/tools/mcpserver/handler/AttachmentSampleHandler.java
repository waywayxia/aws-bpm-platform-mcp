package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.def.UserTaskModel;
import com.actionsoft.bpms.bpmn.engine.model.def.ext.ListenerModel;
import com.actionsoft.bpms.bpmn.engine.model.run.delegate.TaskInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.exception.AWSException;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.event.FileSampleBeforeComplete;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.AttachmentSample63;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import com.awspaas.user.apps.tools.mcpserver.service.ApplyLocks;
import java.util.Map;
import java.util.concurrent.Semaphore;

/** Local, administrator-owned sample task only. No arbitrary uploads or downloads. */
public final class AttachmentSampleHandler implements McpActionHandler {
    @Override public String actionCode() { return "form.attachment.sample"; }
    @Override public Map<String,Object> execute(UserContext user, McpCapabilityDefinition capability, Map<String,Object> args) {
        if (!SDK.getPermAPI().isSystemAdministrator(user.getUID())) throw denied();
        String taskId=(String)args.get("taskInstanceId");
        String key="attachment-sample:"+taskId;
        Semaphore lock=ApplyLocks.acquire(key);
        try { return executeOwned(user, taskId, Boolean.TRUE.equals(args.get("uploadSample"))); }
        finally { ApplyLocks.release(key, lock); }
    }

    private Map<String,Object> executeOwned(UserContext user, String taskId, boolean upload) {
        TaskInstance task=SDK.getTaskQueryAPI().detailById(taskId);
        if (task==null || task.isHistoryTask() || task.getEndTime()!=null || !user.getUID().equals(task.getTarget())
                || !"userTask".equals(task.getActivityType())) throw denied();
        boolean mine=SDK.getTaskQueryAPI().target(user.getUID()).userTaskOfWorking().activeTask().filterTrash(true)
                .processInstId(task.getProcessInstId()).list().stream().anyMatch(t->taskId.equals(t.getId()));
        if (!mine) throw denied();
        UserTaskModel model=SDK.getRepositoryAPI().getUserTaskModel(task.getProcessDefId(),task.getActivityDefId());
        ListenerModel guard=model==null?null:model.getExecutionListener("TASK_BEFORE_COMPLETE");
        if (guard==null || !FileSampleBeforeComplete.class.getName().equals(guard.getClazz())) throw denied();
        if (upload && !"附件填报".equals(model.getName())) throw denied();
        try {
            return AttachmentSample63.inspect(SDK.getProcessQueryAPI().detailById(task.getProcessInstId()),task,upload?user:null,false);
        } catch (AWSException e) {
            String msg=e.getMessage();throw new McpServiceException("ATTACHMENT_CHECK_FAILED",msg!=null && msg.startsWith("附件核验未通过")?msg:"附件样例核验失败",e);
        }
    }
    private static McpServiceException denied(){return new McpServiceException("FORBIDDEN","仅限当前管理员本人的附件样例待办，只有填报节点可以生成样例");}
}
