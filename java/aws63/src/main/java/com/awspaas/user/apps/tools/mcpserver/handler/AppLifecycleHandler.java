package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.AppLifecycleService;
import java.util.Map;

public final class AppLifecycleHandler implements McpActionHandler {
    private final String action;
    private static final AppLifecycleService SERVICE = new AppLifecycleService();
    public AppLifecycleHandler(String action) { this.action=action; }
    @Override public String actionCode() { return action; }
    @Override public Map<String,Object> execute(UserContext user,McpCapabilityDefinition capability,Map<String,Object> payload) {
        return SERVICE.execute(user,action,payload);
    }
}
