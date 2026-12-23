package com.awspaas.user.apps.tools.mcpserver.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 模型差异中的一条变更。
 *
 * <p>{@code path} 是相对模型根节点的 JSON 路径式定位，例如
 * {@code items[3].length} 或 {@code formItems[1].config}。数组以
 * {@code 字段名[序号]} 表示。
 */
public record ModelChange(
        String path,
        String operation,
        Object from,
        Object to,
        String reason) {

    public static final String OP_ADD = "add";
    public static final String OP_REMOVE = "remove";
    public static final String OP_REPLACE = "replace";

    public Map<String, Object> toWireValue() {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("path", path);
        result.put("operation", operation);
        if (from != null) {
            result.put("from", from);
        }
        if (to != null) {
            result.put("to", to);
        }
        if (reason != null && !reason.isEmpty()) {
            result.put("reason", reason);
        }
        return result;
    }
}
