package com.awspaas.user.apps.tools.mcpserver.handler;

import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class StartVersion7Test {
    @Test void explicitVersionIsAccepted() {
        assertDoesNotThrow(()->StartProcessHandler.requireExact("draft","draft"));
    }
    @Test void rejectDifferentOrMissingDefinitionBeforeCreate() {
        for (String selected:new String[]{"newer",null,""})
            assertEquals("START_VERSION_MISMATCH",assertThrows(McpServiceException.class,
                    ()->StartProcessHandler.requireExact("first",selected)).errorCode());
    }
}
