package com.awspaas.user.apps.tools.mcpserver.handler;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.actionsoft.bpms.server.UserContext;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;
import com.awspaas.user.apps.tools.mcpserver.service.PlatformCmdClient;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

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
    private static final String CMD_GROUP_LIST = "CONSOLE_M_SEC_GROUP_JSON_DATA";
    private static final String CMD_GRANTED_GROUPS = "CLIENT_M_COMMON_SECURITYGROUP_JSON_DATA";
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

        // 6.3 adds missing memberships. Sending existing ones again can fail with a duplicate key.
        List<String> missing=new ArrayList<>(groupIds);
        Set<String> before=assigned(user,processDefId);
        missing.removeAll(before);
        JSONObject resource = new JSONObject();
        resource.put("resourceId", processDefId);
        resource.put("resourceType", RESOURCE_TYPE);
        Map<String, String> save = new LinkedHashMap<>();
        save.put("msaSvcId", "base-service");
        save.put("appId", appId);
        save.put("id", processDefId);
        save.put("pid", "{}");
        save.put("securityList", securityList(missing));
        save.put("permissionType", "process");
        save.put("params", resource.toJSONString());
        try {
            // 该 cmd 若出错会返回非 JSON（HTML 错误页），PlatformCmdClient 会抛异常
            if (!missing.isEmpty()) platform.call(user.getSessionId(), CMD_GROUP_SAVE, save);
        } catch (Exception e) {
            throw new McpServiceException(
                    "GRANT_FAILED", "授予启动权限失败: " + e.getMessage());
        }

        // 6.3 的权限页通过独立查询返回 data.data，按组 ID 核对本次请求。
        boolean verified = false;
        List<Map<String, Object>> acList = new ArrayList<>();
        try {
            Set<String> assigned=missing.isEmpty() ? before : assigned(user,processDefId);
            Map<String,Object> entry=new LinkedHashMap<>();
            entry.put("acTypeName","流程可启动");
            entry.put("memberCount",assigned.size());
            acList.add(entry);
            verified=assigned.containsAll(groupIds) && assigned.containsAll(before);
        } catch (RuntimeException e) {
            // 授权已提交，回读不可用时保留未验证状态。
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

    private static Set<String> assigned(UserContext user,String id) {
        Map<String,String> params=new LinkedHashMap<>();
        params.put("id",id);params.put("permissionType","process");params.put("type","");
        JSONObject data=platform.call(user.getSessionId(),CMD_GRANTED_GROUPS,params);
        JSONArray rows=data.getJSONArray("data");
        if(rows==null) throw new McpServiceException("GRANT_READ_FAILED","无法核对已授权的权限组");
        Set<String> ids=new HashSet<>();
        for (int i=0;i<rows.size();i++) {
            String value=text(rows.getJSONObject(i).get("id"));
            if(!value.isEmpty()) ids.add(value);
        }
        return ids;
    }

    private static List<Map<String, Object>> listGroups(UserContext user, String category) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("categoryName", category);
        params.put("start", "1");
        params.put("limit", "100");
        List<Map<String, Object>> groups = new ArrayList<>();
        try {
            JSONArray items = platform.callArray(user.getSessionId(), CMD_GROUP_LIST, params);
            for (int i = 0; items != null && i < items.size(); i++) {
                JSONObject item = items.getJSONObject(i);
                String id = text(item.get("id"));
                if (id.isEmpty()) {
                    continue;
                }
                Map<String, Object> group = new LinkedHashMap<>();
                group.put("id", id);
                group.put("groupName", text(item.get("group")).replaceAll("<[^>]*>", "").trim());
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

    // 6.3 console.m.common.group.usersecurity.add.js submits a space-separated list.
    static String securityList(List<String> ids) {
        Set<String> unique=new java.util.LinkedHashSet<>();
        for (String id:ids) {
            if (!id.matches("[a-zA-Z0-9_-]{1,64}")) throw new McpServiceException("INVALID_ARGUMENT","请逐项传入权限组 ID");
            unique.add(id);
        }
        return String.join(" ",unique);
    }

    private static List<String> toStringList(Object value) {
        List<String> result = new ArrayList<>();
        if (value instanceof List<?>) {
            List<?> list = (List<?>) value;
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
