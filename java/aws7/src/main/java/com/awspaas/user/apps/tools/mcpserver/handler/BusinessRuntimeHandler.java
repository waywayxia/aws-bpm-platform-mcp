package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.BusinessRuntime7;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import java.util.Map;

/** Bind the call to the current actor's live task before accessing native form commands. */
public record BusinessRuntimeHandler(String actionCode) implements McpActionHandler {
    public Map<String,Object> execute(UserContext user, McpCapabilityDefinition tool, Map<String,Object> args) {
        var runtime = new BusinessRuntime7(user.getSessionId());
        if (actionCode.equals("dw.query")) return runtime.query(args);
        String tid = (String) args.get("taskInstanceId");
        var task = SDK.getTaskQueryAPI().detailById(tid);
        if (task == null || task.getProcessInstId() == null) throw denied();
        String iid = task.getProcessInstId();
        try (RuntimeWriteGuard ignored = RuntimeWriteGuard.enter(iid)) {
            boolean own = SDK.getTaskQueryAPI().processInstId(iid).target(user.getUID()).activeTask()
                    .filterTrash(true).list().stream().anyMatch(t -> tid.equals(t.getId())
                            && user.getUID().equals(t.getTarget()) && "userTask".equals(t.getActivityType())
                            && !t.isHistoryTask() && t.getEndTime() == null);
            if (!own) throw denied();
            return runtime.form(actionCode, iid, tid, args);
        }
    }
    private static McpServiceException denied() {
        return new McpServiceException("FORBIDDEN", "仅支持本人当前可办理的人工任务");
    }
}
