package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.bpmn.engine.model.run.delegate.ProcessInstance;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 启动流程实例（运行态第一步）。
 *
 * <p>建模只保证「画得出来」，本 Handler 负责「跑得起来」：使用目标定义（可为设计态）
 * {@code processDefId} 创建实例并驱动到第一个任务，返回实例 ID 和当前待办。
 *
 * <p>创建与启动是两步：
 * <ul>
 *   <li>{@code createProcessInstance} 只建实例，此时还没有任务；</li>
 *   <li>{@code start} 才真正把实例推进到首个用户任务。</li>
 * </ul>
 * 只 create 不 start 会得到一个永远停在开始事件的实例。
 */
public final class StartProcessHandler implements McpActionHandler {

    public static final String ACTION_CODE = "instance.start";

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
        String title = text(payload.get("title"));
        String businessKey = text(payload.get("businessKey"));

        // asUser：以指定用户身份发起。
        // 默认用当前 SID 的身份（通常是 admin）。测试 deptLeader 这类
        // 「按发起人部门解析」的路由时，必须换成一个真实挂在部门下的用户，
        // 否则 admin 没有部门，解析结果没有意义。
        String asUser = text(payload.get("asUser"));
        String starter = asUser.isEmpty() ? user.getUID() : asUser;
        if(!starter.equals(user.getUID()) && !SDK.getPermAPI().isSystemAdministrator(user.getUID()))throw new McpServiceException("FORBIDDEN","只有管理员可以指定其他发起人");

        // In 7.1 DEV, the first definition ID may resolve to a newer design version.
        String selected=resolve(processDefId);
        requireExact(processDefId,selected);
        ProcessInstance instance;
        try {
            // 🔴 必须先预热流程定义缓存，否则 start 会失败。
            //
            // 症状：create 成功，start 报「参数[NoneStartEvent事件定义]是必须的」。
            // 原因：ProcessDefCache.getModel(processDefId) 返回的定义对象里
            // getNoneStartEvents() 为空——缓存条目存在但内容不完整。
            // 实测：先用 RepositoryAPI 读一次定义再启动，**100% 成功**；
            // 不读则 100% 失败。平台上手工发起正常，是因为打开设计器时
            // 缓存已被完整填充。
            //
            // 这里显式读一次，代价很小（命中缓存时是内存操作）。
            SDK.getRepositoryAPI().getProcessDefinition(processDefId);

            @SuppressWarnings("unchecked")
            Map<String,Object> variables=payload.get("variables") instanceof Map<?,?> supplied
                    ?new LinkedHashMap<>((Map<String,Object>)supplied):new LinkedHashMap<>();
            // Confirmed 7 SDK order: definition, businessKey, uid, deptId, roleId, title, variables.
            instance = SDK.getProcessAPI().createProcessInstance(
                    processDefId, businessKey.isEmpty()?null:businessKey, starter, null, null, title, variables);
        } catch (Exception e) {
            throw new McpServiceException(
                    "INSTANCE_CREATE_FAILED", "创建流程实例失败: " + e.getMessage());
        }
        if (instance == null) {
            throw new McpServiceException("INSTANCE_CREATE_FAILED", "创建流程实例返回空");
        }

        try {
            // 🔴 必须用**单参数** start(instance)。
            //
            // 两参数版 start(instance, startEventId) 的第 2 个参数是
            // **开始事件 ID**，不是 businessKey。传了 businessKey 后引擎会走
            // ProcessDefinition.getStartEvent(businessKey) 分支去找同名开始事件，
            // 找不到就抛「参数[NoneStartEvent事件定义]是必须的」——
            // 这句话与 businessKey 毫无字面关联，极难定位。
            //
            // 字节码依据：ProcessBehavior.startProcessInst 第 44-48 行判断
            // UtilString.isEmpty(startEventId)，非空则查 getStartEvent(该值)，
            // 为空才回退到 getNoneStartEvents()。
            SDK.getProcessAPI().start(instance);
        } catch (Exception e) {
            throw new McpServiceException(
                    "INSTANCE_START_FAILED",
                    "实例已创建(" + instance.getId() + ")但启动失败: " + e.getMessage());
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("processInstanceId", instance.getId());
        result.put("requestedProcessDefId",processDefId);
        result.put("processDefId",instance.getProcessDefId());
        result.put("versionMatched",processDefId.equals(instance.getProcessDefId()));
        result.put("businessKey", instance.getProcessBusinessKey());
        result.put("starter", starter);
        result.put("title", instance.getTitle());
        result.put("state", instance.getControlState());
        // 启动后立即回读当前任务，便于调用方直接接着办理
        result.put("tasks", InstanceRuntimeSupport.currentTasks(instance.getId()));
        return result;
    }

    static String resolve(String id) {
        try {return SDK.getRepositoryAPI().getProcessDefIdOfWork(id);}
        catch (RuntimeException e) {
            throw new McpServiceException("START_VERSION_UNAVAILABLE","无法解析可启动版本，请核对流程版本清单",e);
        }
    }

    static void requireExact(String requested,String selected) {
        if (!requested.equals(selected)) throw new McpServiceException("START_VERSION_MISMATCH",
                "SDK 选择的定义与请求不同，尚未建单。请核对 process.start.check 和版本清单，不要自动改用草稿");
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
