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
        Semaphore lock = LOCKS.computeIfAbsent(planId, key -> new Semaphore(1));
        if (!lock.tryAcquire()) {
            throw new McpServiceException("PLAN_BUSY", "同一计划正在应用: " + planId);
        }
        return lock;
    }

    public static void release(String planId, Semaphore lock) {
        try {
            lock.release();
        } finally {
            if (lock.availablePermits() == 1) {
                LOCKS.remove(planId, lock);
            }
        }
    }
}
