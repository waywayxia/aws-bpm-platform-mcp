package com.awspaas.user.apps.tools.mcpserver.handler;

import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class TaskCollaborate7Test {
    @Test void preventsCompletingEitherSideOfPendingSign() {
        assertDoesNotThrow(() -> TaskCollaborateHandler.guardComplete(1));
        for (int state : new int[]{4, 11})
            assertEquals("TASK_COLLABORATION_PENDING", assertThrows(McpServiceException.class,
                    () -> TaskCollaborateHandler.guardComplete(state)).errorCode());
    }

    @Test void acceptsOnlyNarrowOperationsAndValidTargets() {
        for (String operation : new String[]{"transfer", "addSign"})
            assertDoesNotThrow(() -> TaskCollaborateHandler.validate(operation, "task-1", "agent_b", "reason", "owner_a"));
        for (String operation : new String[]{"finishSign", "takeBackSign"})
            assertDoesNotThrow(() -> TaskCollaborateHandler.validate(operation, "task-1", "", "reason", "owner_a"));
        assertThrows(McpServiceException.class, () -> TaskCollaborateHandler.validate("unknown", "task-1", "agent_b", "reason", "owner_a"));
    }

    @Test void rejectsMalformedTargetsReasonsAndShape() {
        for (String target : new String[]{"", "owner_a", "a b", "a,b", "x".repeat(65)})
            assertThrows(McpServiceException.class, () -> TaskCollaborateHandler.validate("transfer", "task-1", target, "reason", "owner_a"));
        for (String operation : new String[]{"addParticipant", "removeParticipant"})
            assertDoesNotThrow(() -> TaskCollaborateHandler.validate(operation, "task-1", "agent_b", "reason", "owner_a"));
        for (String reason : new String[]{"", "x".repeat(201), "line\nbreak", "<tag>"})
            assertThrows(McpServiceException.class, () -> TaskCollaborateHandler.validate("transfer", "task-1", "agent_b", reason, "owner_a"));
        assertThrows(McpServiceException.class, () -> TaskCollaborateHandler.validate("transfer", "", "agent_b", "reason", "owner_a"));
        assertThrows(McpServiceException.class, () -> TaskCollaborateHandler.validate("finishSign", "task-1", "agent_b", "reason", "owner_a"));
    }

    @Test void parsesNativeCollaborationDialogOnlyWhenTaskAndCommentMatch() {
        String page = "<form><input name='taskInstId' value='t1'><input name='commentId' value='c1'>"
                + "<input name='isCreate' value='1'><input name='title' value='加签'><input name='activeType' value='2' checked></form>";
        var parsed = TaskCollaborateHandler.dialog(page, "t1", true);
        assertThrows(McpServiceException.class, () -> TaskCollaborateHandler.dialog(page.replace(" checked", ""), "t1", true));
        assertEquals("c1", parsed.get("commentId"));
        assertEquals("2", parsed.get("sign"));
        assertThrows(McpServiceException.class, () -> TaskCollaborateHandler.dialog(page, "other", true));
        assertThrows(McpServiceException.class, () -> TaskCollaborateHandler.dialog("<form></form>", "t1", false));
        assertThrows(McpServiceException.class,
                () -> TaskCollaborateHandler.dialog("<input name='taskInstId' value='t1'><input name='commentId' value='c1'>", "t1", true));
    }
}
