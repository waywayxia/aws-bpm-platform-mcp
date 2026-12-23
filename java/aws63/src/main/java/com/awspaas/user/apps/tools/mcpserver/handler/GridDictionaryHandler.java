package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.GridDictionaryService;
import com.awspaas.user.apps.tools.mcpserver.service.PlatformCmdClient;

import java.util.Map;

public final class GridDictionaryHandler implements McpActionHandler {
    public static final String ACTION_CODE = "form.grid_dictionary.configure";

    private final GridDictionaryService service = new GridDictionaryService(new PlatformCmdClient());

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user, McpCapabilityDefinition capability, Map<String, Object> payload) {
        return service.configure(user, payload);
    }
}
