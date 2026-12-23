package com.awspaas.user.apps.tools.mcpserver.model;

import com.alibaba.fastjson.JSONObject;

import java.util.LinkedHashMap;
import java.util.Map;

public record McpCapabilityDefinition(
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

    public Map<String, Object> toWireValue() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("actionCode", actionCode);
        result.put("toolName", toolName);
        result.put("description", description);
        result.put("version", version);
        result.put("enabled", enabled);
        result.put("inputSchema", inputSchema);
        if (outputSchema != null) {
            result.put("outputSchema", outputSchema);
        }

        Map<String, Object> annotations = new LinkedHashMap<>();
        annotations.put("readOnlyHint", readOnly);
        annotations.put("destructiveHint", destructive);
        annotations.put("idempotentHint", idempotent);
        annotations.put("openWorldHint", openWorld);
        result.put("annotations", annotations);
        return result;
    }
}
