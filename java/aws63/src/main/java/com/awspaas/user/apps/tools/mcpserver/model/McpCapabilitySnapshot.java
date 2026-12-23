package com.awspaas.user.apps.tools.mcpserver.model;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次发布的工具能力快照。
 *
 * <p>6.3GA 适配：JDK 8 不支持 {@code record}，改为不可变普通类。
 * 原 {@code Collectors.toUnmodifiableMap} 属 JDK 10+，改用 {@link LinkedHashMap}。</p>
 */
public final class McpCapabilitySnapshot {

    private final String releaseBoId;
    private final String bindId;
    private final String version;
    private final String checksum;
    private final List<McpCapabilityDefinition> capabilities;

    public McpCapabilitySnapshot(
            String releaseBoId,
            String bindId,
            String version,
            String checksum,
            List<McpCapabilityDefinition> capabilities) {
        this.releaseBoId = releaseBoId;
        this.bindId = bindId;
        this.version = version;
        this.checksum = checksum;
        this.capabilities = Compat.copyOfList(capabilities);
    }

    public String releaseBoId() {
        return releaseBoId;
    }

    public String bindId() {
        return bindId;
    }

    public String version() {
        return version;
    }

    public String checksum() {
        return checksum;
    }

    public List<McpCapabilityDefinition> capabilities() {
        return capabilities;
    }

    public McpCapabilityDefinition findByActionCode(String actionCode) {
        for (McpCapabilityDefinition item : capabilities) {
            if (item.actionCode().equals(actionCode)) {
                return item;
            }
        }
        return null;
    }

    public Map<String, McpCapabilityDefinition> byActionCode() {
        Map<String, McpCapabilityDefinition> result =
                new LinkedHashMap<String, McpCapabilityDefinition>();
        for (McpCapabilityDefinition item : capabilities) {
            result.put(item.actionCode(), item);
        }
        return Collections.unmodifiableMap(result);
    }
}
