package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.org.model.CompanyModel;
import com.actionsoft.bpms.org.model.DepartmentModel;
import com.actionsoft.bpms.org.model.RoleModel;
import com.actionsoft.bpms.org.model.UserModel;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.actionsoft.sdk.local.api.ORGAPI;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/** 通过平台组织 SDK 在指定归属下新建部门、角色或普通账号。 */
public final class OrgCreateHandler implements McpActionHandler {
    public static final String CREATE_DEPARTMENT = "org.department.create";
    public static final String CREATE_ROLE = "org.role.create";
    public static final String CREATE_USER = "org.user.create";

    private static final Object CREATE_LOCK = new Object();
    private final String actionCode;

    public OrgCreateHandler(String actionCode) {
        this.actionCode = actionCode;
    }

    @Override
    public String actionCode() {
        return actionCode;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user, McpCapabilityDefinition capability, Map<String, Object> payload) {
        requireAdministrator(user);
        ORGAPI org = SDK.getORGAPI();
        synchronized (CREATE_LOCK) {
            return switch (actionCode) {
                case CREATE_DEPARTMENT -> createDepartment(org, payload);
                case CREATE_ROLE -> createRole(org, payload);
                case CREATE_USER -> createUser(org, payload,
                        uid -> SDK.getPermAPI().isSystemAdministrator(uid));
                default -> throw new IllegalStateException("未知组织操作 " + actionCode);
            };
        }
    }

    static void requireAdministrator(UserContext user) {
        if (!SDK.getPermAPI().isSystemAdministrator(user.getUID())) {
            throw new McpServiceException("FORBIDDEN", "组织创建需要系统管理员会话");
        }
    }

    static Map<String, Object> createDepartment(ORGAPI org, Map<String, Object> payload) {
        String companyId = required(payload, "companyId");
        String name = required(payload, "deptName");
        String parentId = rootAsEmpty(text(payload, "parentDeptId"));
        CompanyModel company = org.getCompanyById(companyId);
        if (company == null) {
            throw new McpServiceException("NOT_FOUND", "公司不存在 " + companyId);
        }
        if (company.isClosed() || !company.isValid()) {
            throw new McpServiceException("CONFLICT", "公司未启用或无效 " + companyId);
        }
        if (!parentId.isEmpty()) {
            DepartmentModel parent = activeDepartment(org, parentId);
            if (!companyId.equals(parent.getCompanyId())) {
                throw new McpServiceException("INVALID_ARGUMENT", "上级部门不属于指定公司");
            }
        }
        DepartmentModel department = findDepartment(org, companyId, parentId, name);
        boolean created = department == null;
        if (created) {
            String id = org.createDepartment(companyId, name, "", "", parentId, "", "");
            org.reloadDepartment(id);
            department = org.getDepartmentById(id);
            if (department != null && department.isClosed()) {
                org.activeDepartment(id);
                org.reloadDepartment(id);
                department = org.getDepartmentById(id);
            }
            if (department == null || !companyId.equals(department.getCompanyId())
                    || !name.equals(department.getName())
                    || !parentId.equals(rootAsEmpty(department.getParentDepartmentId()))) {
                throw new McpServiceException("CREATE_FAILED", "新建部门的回读结果与请求不符");
            }
        }
        ensureActiveDepartment(department);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("deptId", department.getId());
        result.put("deptName", department.getName());
        result.put("companyId", department.getCompanyId());
        result.put("parentDeptId", parentId);
        result.put("created", created);
        return result;
    }

    static Map<String, Object> createRole(ORGAPI org, Map<String, Object> payload) {
        String name = required(payload, "roleName");
        String category = text(payload, "roleCategory");
        if (category.isEmpty()) {
            category = "未分类";
        }
        RoleModel role = org.getRoleByName(name, category);
        boolean created = role == null;
        if (created) {
            String id = org.createRole(name, category);
            org.reloadRole(id);
            role = org.getRoleById(id);
            if (role == null || !name.equals(role.getName()) || !category.equals(role.getCategoryName())) {
                throw new McpServiceException("CREATE_FAILED", "新建角色的回读结果与请求不符");
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("roleId", role.getId());
        result.put("roleName", role.getName());
        result.put("roleCategory", role.getCategoryName());
        result.put("created", created);
        return result;
    }

    static Map<String, Object> createUser(ORGAPI org, Map<String, Object> payload, Predicate<String> systemAdmin) {
        String uid = required(payload, "uid");
        String name = text(payload, "name");
        String departmentId = required(payload, "deptId");
        String roleId = required(payload, "roleId");
        if ("admin".equalsIgnoreCase(uid) || systemAdmin.test(uid)) {
            throw new McpServiceException("INVALID_ARGUMENT", "uid 必须是普通账号");
        }
        activeDepartment(org, departmentId);
        if (org.getRoleById(roleId) == null) {
            throw new McpServiceException("NOT_FOUND", "角色不存在 " + roleId);
        }
        UserModel account = org.getUser(uid);
        boolean created = account == null;
        if (created) {
            String displayName = name.isEmpty() ? uid : name;
            int result = createLocalUser(org, departmentId, uid, displayName, roleId);
            if (result != 1) throw new McpServiceException("CREATE_FAILED", "平台未确认新建账号成功");
            account = org.getUser(uid);
        }
        if (account == null || !departmentId.equals(account.getDepartmentId())
                || !roleId.equals(account.getRoleId()) || account.isClosed() || account.isManager()
                || (!name.isEmpty() && !name.equals(account.getUserName()))) {
            throw new McpServiceException(created ? "CREATE_FAILED" : "CONFLICT",
                    created ? "新建账号的回读结果与请求不符" : "已有账号的归属、姓名或状态与请求不符 " + uid);
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("uid", account.getUID());
        result.put("name", account.getUserName());
        result.put("deptId", account.getDepartmentId());
        result.put("roleId", account.getRoleId());
        result.put("created", created);
        return result;
    }

    static int createLocalUser(ORGAPI org, String deptId, String uid, String name, String roleId) {
        // 7.1 SDK 六参数重载：部门、账号、姓名、角色、密码、是否主管。
        // 空密码表示平台配置的初始密码；不经 MCP 参数/返回值传输密码。
        int result = org.createUser(deptId, uid, name, roleId, "", false);
        org.reloadUser(uid);
        return result;
    }

    static DepartmentModel findDepartment(ORGAPI org, String companyId, String parentId, String name) {
        // 包含未启用记录，防止把已注销的同名部门误判为不存在。
        List<DepartmentModel> siblings = org.getDepartmentListByCompanyId(companyId);
        DepartmentModel department = null;
        for (DepartmentModel sibling : siblings) {
            if (name.equals(sibling.getName()) && companyId.equals(sibling.getCompanyId())
                    && parentId.equals(rootAsEmpty(sibling.getParentDepartmentId()))) {
                if (department != null) {
                    throw new McpServiceException("CONFLICT", "同级存在多个同名部门 " + name);
                }
                department = sibling;
            }
        }
        return department;
    }

    private static DepartmentModel activeDepartment(ORGAPI org, String id) {
        DepartmentModel department = org.getDepartmentById(id);
        if (department == null) {
            throw new McpServiceException("NOT_FOUND", "部门不存在 " + id);
        }
        ensureActiveDepartment(department);
        return department;
    }

    private static void ensureActiveDepartment(DepartmentModel department) {
        if (department.isClosed() || !department.isValid()) {
            throw new McpServiceException("CONFLICT", "部门未启用或无效 " + department.getId());
        }
    }

    private static String rootAsEmpty(String id) {
        return id == null || "0".equals(id) ? "" : id;
    }

    private static String required(Map<String, Object> payload, String key) {
        String value = text(payload, key);
        if (value.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "必须填入 " + key);
        }
        return value;
    }

    private static String text(Map<String, Object> payload, String key) {
        Object value = payload.get(key);
        return value == null ? "" : value.toString().trim();
    }
}
