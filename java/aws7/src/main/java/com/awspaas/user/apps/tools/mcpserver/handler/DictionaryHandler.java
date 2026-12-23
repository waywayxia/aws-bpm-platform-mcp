package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.*;
import java.util.Map;

public final class DictionaryHandler implements McpActionHandler {
    private static final KeyDictionaryService KEYS=new KeyDictionaryService();
    private static final FormDictionaryService FORMS=new FormDictionaryService();
    private final String action;
    public DictionaryHandler(String action){this.action=action;}
    @Override public String actionCode(){return action;}
    @Override public Map<String,Object> execute(UserContext user,McpCapabilityDefinition capability,Map<String,Object> payload){return action.startsWith("dictionary.")?KEYS.execute(user,action,payload):FORMS.execute(user,action,payload);}
}
