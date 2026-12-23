package com.awspaas.user.apps.tools.mcpserver.event;

import com.actionsoft.bpms.bpmn.engine.core.delegate.ProcessExecutionContext;
import com.actionsoft.bpms.bpmn.engine.listener.InterruptListener;
import com.awspaas.user.apps.tools.mcpserver.service.AttachmentSample63;

/** Only for the MCP attachment sample's two user tasks. */
public final class FileSampleBeforeComplete extends InterruptListener {
    @Override public boolean execute(ProcessExecutionContext context) {
        AttachmentSample63.inspect(context.getProcessInstance(),context.getTaskInstance(),null,true);
        return true;
    }
}
