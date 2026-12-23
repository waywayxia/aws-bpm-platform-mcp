package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.awspaas.user.apps.tools.mcpserver.handler.McpHandlerRegistry;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilitySnapshot;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** 发布动作和运行时共用的防御性校验。 */
public final class McpReleaseValidator {

    private static final Pattern TOOL_NAME = Pattern.compile("^[A-Za-z0-9_-]{1,128}$");
    private static final Set<String> RESERVED_NAMES = Compat.setOf("aws_gateway_status");

    private final McpHandlerRegistry handlers;

    public McpReleaseValidator(McpHandlerRegistry handlers) {
        this.handlers = handlers;
    }

    public void validate(McpCapabilitySnapshot snapshot) {
        Set<String> actionCodes = new HashSet<>();
        Set<String> toolNames = new HashSet<>();
        for (McpCapabilityDefinition item : snapshot.capabilities()) {
            if (!actionCodes.add(item.actionCode())) {
                invalid("同一 BINDID 下 ACTION_CODE 重复: " + item.actionCode());
            }
            if (!toolNames.add(item.toolName())) {
                invalid("同一 BINDID 下 TOOL_NAME 重复: " + item.toolName());
            }
            if (!TOOL_NAME.matcher(item.toolName()).matches()) {
                invalid("TOOL_NAME 格式不合法: " + item.toolName());
            }
            if (RESERVED_NAMES.contains(item.toolName())) {
                invalid("TOOL_NAME 是 MCP Server 保留名称: " + item.toolName());
            }
            if (!handlers.contains(item.actionCode())) {
                invalid("ACTION_CODE 没有对应 Java Handler: " + item.actionCode());
            }
            if (item.readOnly() && item.destructive()) {
                invalid("只读工具不能同时标记为 destructive: " + item.toolName());
            }
        }
    }

    private static void invalid(String message) {
        throw new McpServiceException("INVALID_CONFIGURATION", message);
    }
}
