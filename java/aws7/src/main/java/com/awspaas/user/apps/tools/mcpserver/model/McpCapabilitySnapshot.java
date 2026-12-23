package com.awspaas.user.apps.tools.mcpserver.model;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

public record McpCapabilitySnapshot(
        String releaseBoId,
        String bindId,
        String version,
        String checksum,
        List<McpCapabilityDefinition> capabilities) {

    public McpCapabilitySnapshot {
        capabilities = List.copyOf(capabilities);
    }

    public McpCapabilityDefinition findByActionCode(String actionCode) {
        return capabilities.stream()
                .filter(item -> item.actionCode().equals(actionCode))
                .findFirst()
                .orElse(null);
    }

    public Map<String, McpCapabilityDefinition> byActionCode() {
        return capabilities.stream().collect(Collectors.toUnmodifiableMap(
                McpCapabilityDefinition::actionCode,
                Function.identity()));
    }
}
