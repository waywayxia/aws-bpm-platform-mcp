package com.awspaas.user.apps.tools.mcpserver.service;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * 计划级应用锁：同一 planId 同时只允许一个 apply。
 *
 * <p>单节点内有效；多节点部署时应改为数据库行锁或分布式锁。
 */
public final class ApplyLocks {

    private static final ConcurrentHashMap<String, Semaphore> LOCKS = new ConcurrentHashMap<>();

    private ApplyLocks() {
    }

    public static Semaphore acquire(String planId) {
        Semaphore lock = new Semaphore(0);
        if (LOCKS.putIfAbsent(planId, lock) != null) {
            throw new McpServiceException("PLAN_BUSY", "同一计划或模型正在应用");
        }
        return lock;
    }

    public static void release(String planId, Semaphore lock) {
        // Remove only this owner. Never re-open a permit before removing its key.
        LOCKS.remove(planId, lock);
    }
}
