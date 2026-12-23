package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;

import java.util.Map;

public interface McpActionHandler {

    String actionCode();

    Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload);
}
