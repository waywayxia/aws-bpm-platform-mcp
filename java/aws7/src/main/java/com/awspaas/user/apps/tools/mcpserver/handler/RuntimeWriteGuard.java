package com.awspaas.user.apps.tools.mcpserver.handler;

import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Serializes this application's MCP mutations of the same instance, not native UI or other nodes. */
final class RuntimeWriteGuard implements AutoCloseable {
    private static final Set<String> ACTIVE = ConcurrentHashMap.newKeySet();
    private final String processId;
    private RuntimeWriteGuard(String processId) { this.processId = processId; }
    static RuntimeWriteGuard enter(String processId) {
        if (!ACTIVE.add(processId)) throw new McpServiceException("PROCESS_BUSY", "该实例已有 MCP 办理操作，请先回读");
        return new RuntimeWriteGuard(processId);
    }
    @Override public void close() { ACTIVE.remove(processId); }
}
