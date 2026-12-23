package com.awspaas.user.apps.tools.mcpserver.service;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TaskCollaboration63Test {
    @Test void dialogFields() {
        String page="<form><input name='taskInstId' value='abc'><input type=hidden value='xyz' name=commentId><input name='activeType' value='2'></form>";
        assertEquals("2",TaskCollaboration63.dialog(page,"abc").get("sign"));
        assertThrows(McpServiceException.class,()->TaskCollaboration63.dialog(page,"other"));
        assertThrows(McpServiceException.class,()->TaskCollaboration63.dialog("<body>invalid</body>","abc"));
    }
    @Test void actionInputs() {
        for (String op:new String[]{"transfer","addSign","addParticipant","removeParticipant"}) {
            TaskCollaboration63.validate(op,"task","b","test","a");
            for (String target:new String[]{"a","A","","a b","b,c"})
                assertThrows(McpServiceException.class,()->TaskCollaboration63.validate(op,"task",target,"test","a"));
        }
        for (String op:new String[]{"finishSign","takeBackSign"}) {
            TaskCollaboration63.validate(op,"task","","test","a");
            assertThrows(McpServiceException.class,()->TaskCollaboration63.validate(op,"task","b","test","a"));
        }
        assertThrows(McpServiceException.class,()->TaskCollaboration63.validate("other","task","b","test","a"));
        assertThrows(McpServiceException.class,()->TaskCollaboration63.validate("transfer","task","b","","a"));
    }
}
