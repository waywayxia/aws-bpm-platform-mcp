package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.serializer.SerializerFeature;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 发布版内容校验和。
 *
 * <p>规范化规则：工具按 {@code sortNo}、{@code actionCode} 排序后，连同版本号序列化为
 * 稳定 JSON（键名全排序），再取 SHA-256。发布时写入 {@code CHECKSUM}，运行时读取后
 * 重算比对，用来发现「发布后被手工改过定义」的情况。</p>
 */
public final class McpChecksumService {

    private static final String PAYLOAD_VERSION = "1";

    private McpChecksumService() {
    }

    public static String compute(String releaseVersion, List<McpCapabilityDefinition> capabilities) {
        List<McpCapabilityDefinition> sorted = new ArrayList<>(capabilities);
        sorted.sort(Comparator
                .comparingInt(McpCapabilityDefinition::sortNo)
                .thenComparing(McpCapabilityDefinition::actionCode));

        List<Object> tools = new ArrayList<>(sorted.size());
        for (McpCapabilityDefinition item : sorted) {
            Map<String, Object> tool = new LinkedHashMap<>();
            tool.put("actionCode", item.actionCode());
            tool.put("toolName", item.toolName());
            tool.put("description", item.description());
            tool.put("toolVersion", item.version());
            tool.put("enabled", item.enabled());
            tool.put("readOnly", item.readOnly());
            tool.put("destructive", item.destructive());
            tool.put("idempotent", item.idempotent());
            tool.put("openWorld", item.openWorld());
            tool.put("permissionCode", item.permissionCode());
            tool.put("maxPageSize", item.maxPageSize());
            tool.put("timeoutSeconds", item.timeoutSeconds());
            tool.put("sortNo", item.sortNo());
            tool.put("inputSchema", item.inputSchema());
            tool.put("outputSchema", item.outputSchema());
            tools.add(tool);
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("payloadVersion", PAYLOAD_VERSION);
        root.put("releaseVersion", releaseVersion);
        root.put("tools", tools);

        return sha256(JSON.toJSONString(root, SerializerFeature.MapSortField));
    }

    private static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(bytes.length * 2);
            for (byte value : bytes) {
                hex.append(Character.forDigit((value >> 4) & 0xF, 16));
                hex.append(Character.forDigit(value & 0xF, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException exception) {
            throw new McpServiceException(
                    "INTERNAL_ERROR", "当前运行环境不支持 SHA-256", exception);
        }
    }
}
