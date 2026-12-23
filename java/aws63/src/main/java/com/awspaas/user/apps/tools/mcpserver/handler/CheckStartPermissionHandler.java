package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.bpms.bpmn.engine.model.def.ProcessDefinition;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 诊断用：查询当前用户对某流程是否具备启动权限。
 *
 * <p>存在的意义：{@code createProcessInstance} 在无权限时只回一句
 * 「流程定义[xxx]没有启动权限」，不说是哪个环节判的。本 Handler 把
 * 判定拆开返回，便于定位是「权限没配」还是「会话上下文不完整」。
 */
public final class CheckStartPermissionHandler implements McpActionHandler {

    public static final String ACTION_CODE = "process.start.check";

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {
        String processDefId = text(payload.get("processDefId"));
        if (processDefId.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "缺少 processDefId");
        }
        ProcessDefinition target = SDK.getRepositoryAPI().getProcessDefinition(processDefId);
        if (target == null || !processDefId.equals(target.getId())) {
            throw new McpServiceException("MODEL_NOT_FOUND", "未找到目标流程定义");
        }
        String lineage = text(target.getVersionId());
        if (lineage.isEmpty()) throw new McpServiceException("PROCESS_VERSION_REQUIRED", "缺少流程谱系标识");
        boolean allowed;
        boolean direct;
        try {
            // The 6.3 worklist checks platform.processStart against the lineage, even when opening V2+.
            allowed = SDK.getPermAPI().havingStartProcessPermission(user.getUID(), lineage);
            direct = lineage.equals(processDefId) ? allowed
                    : SDK.getPermAPI().havingStartProcessPermission(user.getUID(), processDefId);
        } catch (Exception e) {
            throw new McpServiceException("PERM_CHECK_FAILED", "权限查询失败: " + e.getMessage());
        }
        String running = "";
        for (ProcessDefinition version : SDK.getRepositoryAPI().getActiveDefsOfVersion(
                target.getAppId(), lineage)) {
            if (version == null || !lineage.equals(version.getVersionId()) || version.getVersionStatus() != 1) continue;
            if (!target.getAppId().equals(version.getAppId()) || !target.getProcessGroupId().equals(version.getProcessGroupId()))
                throw new McpServiceException("PROCESS_VERSION_CONFLICT", "运行版本与目标流程组不一致");
            if (!running.isEmpty() && !running.equals(version.getId()))
                throw new McpServiceException("PROCESS_VERSION_CONFLICT", "同一谱系有多个运行版，请核对版本管理");
            running = version.getId();
        }
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("processDefId", processDefId);
        result.put("uid", user.getUID());
        result.put("versionId", lineage);
        result.put("versionNo", target.getVersionNo());
        result.put("versionStatus", target.getVersionStatus());
        result.put("runningProcessDefId", running);
        result.put("definitionPermission", direct);
        result.put("canStart", allowed);
        return result;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
