package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** 最小测试组织；不接收密码、管理员标志或权限组配置。 */
final class OrgToolSeeds {
    static List<McpConfigSeeder.ToolSeed> seeds() {
        return List.of(
            tool("org.department.create", "org_create_department", 81,
                "7平台在已有公司下新建部门；parentDeptId省略为直属。相同归属的同名启用部门复用，注销或多条同名拒绝。需要系统管理员会话。",
                Map.of("companyId", text("已有且启用的公司ID"), "deptName", text("部门名称"),
                    "parentDeptId", text("可选，同公司启用上级部门ID；空或0表示直属")), List.of("companyId", "deptName"),
                Map.of("deptId", "string", "deptName", "string", "companyId", "string", "parentDeptId", "string", "created", "boolean")),
            tool("org.role.create", "org_create_role", 82,
                "7平台新建角色，roleCategory默认未分类。同分类同名复用；权限组需另行配置。需要系统管理员会话。",
                Map.of("roleName", text("角色名称"), "roleCategory", text("可选，默认未分类")), List.of("roleName"),
                Map.of("roleId", "string", "roleName", "string", "roleCategory", "string", "created", "boolean")),
            tool("org.user.create", "org_create_user", 83,
                "7平台在指定部门下新建普通账号并绑定角色，name默认同uid，使用平台初始密码。已有账号仅归属、姓名和状态匹配时复用，不重置密码。需要系统管理员会话。",
                Map.of("uid", text("普通账号登录名"), "deptId", text("已有启用部门ID"),
                    "roleId", text("已有角色ID"), "name", text("可选，新建时默认同uid；复用时省略不核对姓名")), List.of("uid", "deptId", "roleId"),
                Map.of("uid", "string", "name", "string", "deptId", "string", "roleId", "string", "created", "boolean")));
    }

    private static JSONObject text(String description) {
        return new JSONObject(Map.of("type", "string", "description", description));
    }

    private static McpConfigSeeder.ToolSeed tool(String action, String name, int order, String description,
            Map<String, JSONObject> properties, List<String> required, Map<String, String> outputTypes) {
        JSONObject input = new JSONObject(Map.of("type", "object", "properties", properties,
                "required", required, "additionalProperties", false));
        Map<String, Object> outputProperties = new TreeMap<>();
        outputTypes.forEach((key, type) -> outputProperties.put(key, Map.of("type", type)));
        JSONObject output = new JSONObject(Map.of("type", "object", "properties", outputProperties,
                "required", new ArrayList<>(outputProperties.keySet())));
        return new McpConfigSeeder.ToolSeed(action, name, order, false, true, description,
                input.toJSONString(), output.toJSONString());
    }
}
