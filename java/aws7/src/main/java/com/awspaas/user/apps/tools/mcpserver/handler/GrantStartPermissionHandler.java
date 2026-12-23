package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import com.awspaas.user.apps.tools.mcpserver.service.PlatformCmdClient;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 授予流程的**启动权限**。
 *
 * <p>这是建模之后、跑实例之前的必需一步，很容易漏：流程发布成功
 * （{@code versionStatus=1}）只代表模型可用，**不代表有人能启动它**。
 * 没授权时 {@code createProcessInstance} 报
 * 「流程定义[xxx]没有启动权限」，而 {@code PermAPI.havingStartProcessPermission}
 * 单独查却可能返回 true，极易误判。
 *
 * <p>平台记法：把流程作为一条 AC 资源（{@code resourceType=platform.processStart}）
 * 授予某个**权限组**（平台内叫「安全组」）。权限组清单要两级查：
 * 先取分类树，再按分类取组。
 */
public final class GrantStartPermissionHandler implements McpActionHandler {

    public static final String ACTION_CODE = "process.start.grant";

    private static final String CMD_GROUP_SAVE = "CLIENT_M_COMMON_SECURITYGROUP_SAVE";
    private static final String CMD_GROUP_TREE = "CONSOLE_N_SEC_GROUP_JSON_DATA_TREE";
    private static final String CMD_GROUP_LIST = "CONSOLE_N_SEC_GROUP_JSON_DATA";
    private static final String RESOURCE_TYPE = "platform.processStart";
    /** 权限组默认落在「系统」分类——管理员组在这里。 */
    private static final String DEFAULT_CATEGORY = "系统";

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {
        String appId = text(payload.get("appId"));
        String processDefId = text(payload.get("processDefId"));
        if (appId.isEmpty() || processDefId.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "缺少 appId 或 processDefId");
        }

        // 未指定权限组时，解析出平台里现有的组，而不是硬编码某个 GUID。
        // 换环境后 GUID 会变，硬编码必然失效。
        List<String> groupIds = toStringList(payload.get("securityGroupIds"));
        List<Map<String, Object>> resolvedGroups = new ArrayList<>();
        if (groupIds.isEmpty()) {
            String category = textOr(payload.get("categoryName"), DEFAULT_CATEGORY);
            List<Map<String, Object>> groups = listGroups(user, category);
            for (Map<String, Object> group : groups) {
                String name = text(group.get("groupName"));
                // 默认授予管理员组：它有全量权限，最符合「让流程能跑起来」的意图
                if (name.contains("管理员")) {
                    groupIds.add(text(group.get("id")));
                    resolvedGroups.add(group);
                    break;
                }
            }
            if (groupIds.isEmpty() && !groups.isEmpty()) {
                Map<String, Object> first = groups.get(0);
                groupIds.add(text(first.get("id")));
                resolvedGroups.add(first);
            }
        }
        if (groupIds.isEmpty()) {
            throw new McpServiceException(
                    "NO_SECURITY_GROUP",
                    "找不到可用的权限组，请显式传 securityGroupIds");
        }

        String params = "{\"resourceId\":\"" + processDefId
                + "\",\"resourceType\":\"" + RESOURCE_TYPE + "\"}";
        Map<String, String> save = new LinkedHashMap<>();
        save.put("msaSvcId", "base-service");
        save.put("appId", appId);
        save.put("id", processDefId);
        save.put("pid", "{}");
        save.put("securityList", String.join(",", groupIds));
        save.put("permissionType", "process");
        save.put("params", params);
        try {
            // 该 cmd 若出错会返回非 JSON（HTML 错误页），PlatformCmdClient 会抛异常
            platform.call(user.getSessionId(), CMD_GROUP_SAVE, save);
        } catch (Exception e) {
            throw new McpServiceException(
                    "GRANT_FAILED", "授予启动权限失败: " + e.getMessage());
        }

        // 回读授权结果，确认「流程可启动」条目里确实有成员
        boolean verified = false;
        List<Map<String, Object>> acList = new ArrayList<>();
        try {
            Map<String, String> read = new LinkedHashMap<>(save);
            read.remove("securityList");
            com.alibaba.fastjson.JSONObject body = platform.callEnvelope(
                    user.getSessionId(), CMD_GROUP_SAVE, read);
            com.alibaba.fastjson.JSONObject data = body == null
                    ? null : body.getJSONObject("data");
            if (data != null) {
                com.alibaba.fastjson.JSONArray items = data.getJSONArray("acList");
                for (int i = 0; items != null && i < items.size(); i++) {
                    com.alibaba.fastjson.JSONObject entry = items.getJSONObject(i);
                    Map<String, Object> plain = new LinkedHashMap<>();
                    plain.put("acTypeName", entry.getString("acTypeName"));
                    plain.put("memberCount", entry.getJSONArray("acList") == null
                            ? 0 : entry.getJSONArray("acList").size());
                    acList.add(plain);
                    com.alibaba.fastjson.JSONArray members = entry.getJSONArray("acList");
                    if ("流程可启动".equals(entry.getString("acTypeName"))
                            && members != null && !members.isEmpty()) {
                        verified = true;
                    }
                }
            }
        } catch (RuntimeException e) {
            // 回读失败不影响主流程，只是无法确认
            verified = false;
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("processDefId", processDefId);
        result.put("resourceType", RESOURCE_TYPE);
        result.put("securityGroupIds", groupIds);
        result.put("securityGroups", resolvedGroups);
        result.put("granted", true);
        result.put("verified", verified);
        result.put("acList", acList);
        return result;
    }

    /** 取某分类下的权限组清单。 */
    private static List<Map<String, Object>> listGroups(UserContext user, String category) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("categoryName", category);
        params.put("start", "1");
        params.put("limit", "100");
        List<Map<String, Object>> groups = new ArrayList<>();
        try {
            com.alibaba.fastjson.JSONObject body = platform.callEnvelope(
                    user.getSessionId(), CMD_GROUP_LIST, params);
            com.alibaba.fastjson.JSONArray items = body == null
                    ? null : body.getJSONArray("data");
            for (int i = 0; items != null && i < items.size(); i++) {
                com.alibaba.fastjson.JSONObject item = items.getJSONObject(i);
                Map<String, Object> group = new LinkedHashMap<>();
                group.put("id", item.getString("id"));
                group.put("groupName", item.getString("groupName"));
                group.put("desc", item.getString("desc"));
                groups.add(group);
            }
        } catch (RuntimeException e) {
            return groups;
        }
        return groups;
    }

    /** 平台 cmd 客户端（无状态，可复用实例）。 */
    private static final PlatformCmdClient platform = new PlatformCmdClient();

    private static List<?> array(Object value) {
        return value instanceof List<?> list ? list : List.of();
    }

    private static List<String> toStringList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?> list) {
            for (Object item : list) {
                String text = text(item);
                if (!text.isEmpty()) {
                    result.add(text);
                }
            }
        } else if (value != null) {
            String text = text(value);
            if (!text.isEmpty()) {
                result.add(text);
            }
        }
        return result;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }

    private static String textOr(Object value, String fallback) {
        String text = text(value);
        return text.isEmpty() ? fallback : text;
    }
}
