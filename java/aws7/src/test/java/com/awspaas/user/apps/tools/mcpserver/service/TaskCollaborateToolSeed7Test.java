package com.awspaas.user.apps.tools.mcpserver.service;

import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

final class TaskCollaborateToolSeed7Test {
    @Test void publishesOnlyVerifiedCollaborationActionsAsDestructive() {
        var all = RuntimeToolSeeds.seeds();
        var action = all.stream().filter(x -> "task.collaborate".equals(x.actionCode())).findFirst().orElseThrow();
        assertFalse(action.readOnly());
        assertFalse(action.idempotent());
        assertTrue(action.destructive());
        var schema = com.alibaba.fastjson.JSON.parseObject(action.inputSchema());
        assertEquals(Set.of("transfer", "addSign", "finishSign", "takeBackSign", "addParticipant", "removeParticipant"),
                Set.copyOf(schema.getJSONObject("properties").getJSONObject("operation").getJSONArray("enum").toJavaList(String.class)));
        var maintenanceInput = new java.util.ArrayList<>(all);
        maintenanceInput.add(new McpConfigSeeder.ToolSeed("model.plan","model_plan",30,false,false,"plan","{\"type\":\"object\"}","{\"type\":\"object\"}"));
        var maintained = RuntimeToolSeeds.assignmentSeeds(maintenanceInput).stream().map(McpConfigSeeder.ToolSeed::actionCode).collect(java.util.stream.Collectors.toSet());
        assertTrue(maintained.containsAll(Set.of("task.claim", "task.collaborate", "task.list.mine", "model.plan")));
        assertEquals(4, maintained.size());
    }
}
