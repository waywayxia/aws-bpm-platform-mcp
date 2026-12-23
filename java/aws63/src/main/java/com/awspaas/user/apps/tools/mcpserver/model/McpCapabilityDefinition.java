package com.awspaas.user.apps.tools.mcpserver.model;

import com.alibaba.fastjson.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 一条已发布的 MCP 工具定义。
 *
 * <p>6.3GA 适配：JDK 8 不支持 {@code record}，改为不可变普通类，
 * 构造参数顺序与访问器名称均保持与原 {@code record} 一致。</p>
 */
public final class McpCapabilityDefinition {

    private final String boId;
    private final String bindId;
    private final String actionCode;
    private final String toolName;
    private final String description;
    private final String version;
    private final boolean enabled;
    private final JSONObject inputSchema;
    private final JSONObject outputSchema;
    private final boolean readOnly;
    private final boolean destructive;
    private final boolean idempotent;
    private final boolean openWorld;
    private final String permissionCode;
    private final int maxPageSize;
    private final int timeoutSeconds;
    private final int sortNo;

    public McpCapabilityDefinition(
            String boId,
            String bindId,
            String actionCode,
            String toolName,
            String description,
            String version,
            boolean enabled,
            JSONObject inputSchema,
            JSONObject outputSchema,
            boolean readOnly,
            boolean destructive,
            boolean idempotent,
            boolean openWorld,
            String permissionCode,
            int maxPageSize,
            int timeoutSeconds,
            int sortNo) {
        this.boId = boId;
        this.bindId = bindId;
        this.actionCode = actionCode;
        this.toolName = toolName;
        this.description = description;
        this.version = version;
        this.enabled = enabled;
        this.inputSchema = inputSchema;
        this.outputSchema = outputSchema;
        this.readOnly = readOnly;
        this.destructive = destructive;
        this.idempotent = idempotent;
        this.openWorld = openWorld;
        this.permissionCode = permissionCode;
        this.maxPageSize = maxPageSize;
        this.timeoutSeconds = timeoutSeconds;
        this.sortNo = sortNo;
    }

    public String boId() {
        return boId;
    }

    public String bindId() {
        return bindId;
    }

    public String actionCode() {
        return actionCode;
    }

    public String toolName() {
        return toolName;
    }

    public String description() {
        return description;
    }

    public String version() {
        return version;
    }

    public boolean enabled() {
        return enabled;
    }

    public JSONObject inputSchema() {
        return inputSchema;
    }

    public JSONObject outputSchema() {
        return outputSchema;
    }

    public boolean readOnly() {
        return readOnly;
    }

    public boolean destructive() {
        return destructive;
    }

    public boolean idempotent() {
        return idempotent;
    }

    public boolean openWorld() {
        return openWorld;
    }

    public String permissionCode() {
        return permissionCode;
    }

    public int maxPageSize() {
        return maxPageSize;
    }

    public int timeoutSeconds() {
        return timeoutSeconds;
    }

    public int sortNo() {
        return sortNo;
    }

    public Map<String, Object> toWireValue() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
        result.put("actionCode", actionCode);
        result.put("toolName", toolName);
        result.put("description", description);
        result.put("version", version);
        result.put("enabled", enabled);
        result.put("inputSchema", inputSchema);
        if (outputSchema != null) {
            result.put("outputSchema", outputSchema);
        }

        Map<String, Object> annotations = new LinkedHashMap<String, Object>();
        annotations.put("readOnlyHint", readOnly);
        annotations.put("destructiveHint", destructive);
        annotations.put("idempotentHint", idempotent);
        annotations.put("openWorldHint", openWorld);
        result.put("annotations", annotations);
        return result;
    }
}
