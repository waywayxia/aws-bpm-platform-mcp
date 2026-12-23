package com.awspaas.user.apps.tools.mcpserver.handler;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.*;
import java.util.*;
public final class DiagnosticHandler implements McpActionHandler {
    private final String action;
    public DiagnosticHandler(String action){this.action=action;}
    @Override public String actionCode(){return action;}
    @Override public Map<String,Object> execute(UserContext user,McpCapabilityDefinition definition,Map<String,Object> args){
        if(!SDK.getPermAPI().isSystemAdministrator(user.getUID()))throw new McpServiceException("FORBIDDEN","诊断工具需要系统管理员会话");
        return switch(action){
            case "diagnostic.txguard.rules" -> new PlatformCmdClient().call(user.getSessionId(),"com.awspaas.user.apps.txguard7_preview",Map.of());
            case "diagnostic.txguard.errors" -> {
                var filters = new LinkedHashMap<String,String>();
                for(String key:List.of("APP_CODE","FLOW_CODE","INSTANCE_CODE","ERROR_TYPE","OUTCOME","from","to","limit"))
                    if(args.containsKey(key))filters.put(key,String.valueOf(args.get(key)));
                yield new PlatformCmdClient().call(user.getSessionId(),"com.awspaas.user.apps.txguard7_records",filters);
            }
            case "diagnostic.process.snapshot" -> new ProcessDiagnostic7().snapshot(args);
            case "diagnostic.log.files" -> new DiagnosticLogService().files(user);
            case "diagnostic.log.tail" -> new DiagnosticLogService().tail(user,args);
            case "diagnostic.transaction.snapshot" -> new DiagnosticTransactionService().snapshot(args);
            case "diagnostic.thread.snapshot" -> new DiagnosticThreadService().snapshot(user,args);
            default -> throw new McpServiceException("INVALID_ARGUMENT","不支持的诊断动作");
        };
    }
}
