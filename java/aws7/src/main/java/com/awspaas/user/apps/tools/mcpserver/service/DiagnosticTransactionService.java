package com.awspaas.user.apps.tools.mcpserver.service;

import java.util.Map;
import java.util.Set;

/** Only the fixed startup agent bridge is queried. No dependency on its classes in the app. */
public final class DiagnosticTransactionService {
    private static final String BRIDGE = "com.awspaas.observe.agent.ActiveTransactions";
    private static long number(Map<String,Object> args, String name, long fallback, long min, long max) {
        if (!args.containsKey(name)) return fallback;
        Object value = args.get(name);
        if (value instanceof Number n) {
            try {
                long v = new java.math.BigDecimal(n.toString()).longValueExact();
                if (v >= min && v <= max) return v;
            } catch (ArithmeticException | NumberFormatException ignored) { }
        }
        throw new McpServiceException("INVALID_ARGUMENT",name+" 超出整数范围");
    }
    @SuppressWarnings("unchecked")
    public Map<String,Object> snapshot(Map<String,Object> args) {
        if (!Set.of("minAgeMs", "limit", "threadId").containsAll(args.keySet()))
            throw new McpServiceException("INVALID_ARGUMENT", "不支持的事务查询参数");
        long age = number(args,"minAgeMs",0,0,Integer.MAX_VALUE);
        int limit = (int)number(args,"limit",20,1,50);
        long thread = number(args,"threadId",0,1,Long.MAX_VALUE);
        try {
            Class<?> bridge = Class.forName(BRIDGE, false, ClassLoader.getSystemClassLoader());
            return (Map<String,Object>)bridge.getMethod("snapshot",long.class,int.class,long.class)
                    .invoke(null,age,limit,thread);
        } catch (ReflectiveOperationException | LinkageError | SecurityException ex) {
            throw new McpServiceException("TX_OBSERVATION_UNAVAILABLE",
                    "未确认本 JVM 的事务观测已生效，请核对 Agent 版本、tx 模式及首次事务采集");
        }
    }
}
