package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.def.ext.CommentModel;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class RecallHandlerTest {
    @Test void terminateNeedsReasonAndExactName() {
        CommentModel end=new CommentModel();end.setActionType("TERMINATE_EVENT");end.setActionName("终止申请");
        List<CommentModel> menus=Collections.singletonList(end);
        assertEquals("终止申请",CompleteTaskHandler.choose(menus,"终止申请",null,"结束申请"));
        assertThrows(McpServiceException.class,()->CompleteTaskHandler.choose(menus,"终止申请",null,"  "));
        assertThrows(McpServiceException.class,()->CompleteTaskHandler.choose(menus,"","终止申请","原因"));
        assertThrows(McpServiceException.class,()->CompleteTaskHandler.choose(menus,"终止",null,"原因"));
    }
    @Test void invalidInputDoesNotCallPlatform() {
        for (String action:Arrays.asList("task.undo","process.revoke")) {
            RecallHandler handler=new RecallHandler(action);
            assertEquals(action,handler.actionCode());
            for (String reason:Arrays.asList(" ","a\nb","<text>"))
                assertThrows(McpServiceException.class,()->handler.execute(null,null,Collections.singletonMap("reason",reason)));
        }
        assertThrows(IllegalArgumentException.class,()->new RecallHandler("task.cancel"));
    }
}
