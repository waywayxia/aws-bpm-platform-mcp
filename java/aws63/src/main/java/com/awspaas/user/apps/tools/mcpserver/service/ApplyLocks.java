package com.awspaas.user.apps.tools.mcpserver.service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * 同一应用计划或目标模型在单节点内只能有一个写入操作。
 *
 * <p>单节点内有效；多节点部署时应改为数据库行锁或分布式锁。
 */
public final class ApplyLocks {

    private static final ConcurrentHashMap<String, Semaphore> LOCKS = new ConcurrentHashMap<>();

    private ApplyLocks() {
    }

    public static Semaphore acquire(String planId) {
        return LOCKS.compute(planId, (key, current) -> {
            Semaphore lock = current == null ? new Semaphore(1) : current;
            if (!lock.tryAcquire()) {
                throw new McpServiceException("PLAN_BUSY", "同一计划或模型正在应用: " + planId);
            }
            return lock;
        });
    }

    public static void release(String planId, Semaphore lock) {
        LOCKS.computeIfPresent(planId, (key, current) -> {
            if (current == lock) {
                lock.release();
                return null;
            }
            return current;
        });
    }
}
