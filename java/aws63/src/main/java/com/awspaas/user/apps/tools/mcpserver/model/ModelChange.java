package com.awspaas.user.apps.tools.mcpserver.model;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 模型差异中的一条变更。
 *
 * <p>{@code path} 是相对模型根节点的 JSON 路径式定位，例如
 * {@code items[3].length} 或 {@code formItems[1].config}。数组以
 * {@code 字段名[序号]} 表示。</p>
 *
 * <p>6.3GA 适配：JDK 8 不支持 {@code record}，改为不可变普通类，
 * 访问器保持原 {@code record} 的方法名与签名。</p>
 */
public final class ModelChange {

    public static final String OP_ADD = "add";
    public static final String OP_REMOVE = "remove";
    public static final String OP_REPLACE = "replace";

    private final String path;
    private final String operation;
    private final Object from;
    private final Object to;
    private final String reason;

    public ModelChange(String path, String operation, Object from, Object to, String reason) {
        this.path = path;
        this.operation = operation;
        this.from = from;
        this.to = to;
        this.reason = reason;
    }

    public String path() {
        return path;
    }

    public String operation() {
        return operation;
    }

    public Object from() {
        return from;
    }

    public Object to() {
        return to;
    }

    public String reason() {
        return reason;
    }

    public Map<String, Object> toWireValue() {
        Map<String, Object> result = new LinkedHashMap<String, Object>();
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
