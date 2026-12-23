package com.awspaas.user.apps.tools.mcpserver.handler;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 固定 Java Handler 白名单。BO 配置只能启用这里已注册的 actionCode。 */
public final class McpHandlerRegistry {

    private final Map<String, McpActionHandler> handlers;

    public McpHandlerRegistry(List<McpActionHandler> items) {
        Map<String, McpActionHandler> registered = new LinkedHashMap<>();
        for (McpActionHandler item : items) {
            McpActionHandler previous = registered.putIfAbsent(item.actionCode(), item);
            if (previous != null) {
                throw new IllegalStateException("重复的 MCP Handler: " + item.actionCode());
            }
        }
        handlers = Compat.copyOfMap(registered);
    }

    public McpActionHandler require(String actionCode) {
        McpActionHandler handler = handlers.get(actionCode);
        if (handler == null) {
            throw new McpServiceException(
                    "ACTION_NOT_IMPLEMENTED", "该 actionCode 未在 Java 白名单中实现");
        }
        return handler;
    }

    public boolean contains(String actionCode) {
        return handlers.containsKey(actionCode);
    }

    public Set<String> actionCodes() {
        return handlers.keySet();
    }
}
