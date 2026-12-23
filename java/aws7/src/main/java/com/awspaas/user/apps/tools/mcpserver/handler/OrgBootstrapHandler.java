package com.awspaas.user.apps.tools.mcpserver.handler;

import com.actionsoft.bpms.org.model.UserModel;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.awspaas.user.apps.tools.mcpserver.model.McpCapabilityDefinition;
import com.awspaas.user.apps.tools.mcpserver.service.McpServiceException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 【探针】组织架构自举：建公司 → 建部门 → 建角色 → 建用户。
 *
 * <p>这是给 Agent 跑流程测试用的——没有组织数据时，{@code deptLeader}
 * 这类参与者路由永远解析为空，相关用例根本没法测。
 *
 * <p>全部走 {@code SDK.getORGAPI()}，不用 cmd——SDK 有类型、有报错，
 * 比拼 cmd 参数可靠。
 */
public final class OrgBootstrapHandler implements McpActionHandler {

    public static final String ACTION_CODE = "org.bootstrap";

    @Override
    public String actionCode() {
        return ACTION_CODE;
    }

    @Override
    public Map<String, Object> execute(
            UserContext user,
            McpCapabilityDefinition capability,
            Map<String, Object> payload) {

        String companyName = textOr(payload.get("companyName"), "测试公司");
        String deptName = textOr(payload.get("deptName"), "财务部");
        String roleName = textOr(payload.get("roleName"), "普通员工");
        String roleCategory = textOr(payload.get("roleCategory"), "未分类");

        Map<String, Object> out = new LinkedHashMap<>();
        if(!SDK.getPermAPI().isSystemAdministrator(user.getUID()))throw new com.awspaas.user.apps.tools.mcpserver.service.McpServiceException("FORBIDDEN","测试组织自举需要管理员会话");
        List<String> steps = new ArrayList<>();

        // ① 公司
        String companyId = null;
        for (Object c : SDK.getORGAPI().getCompanys()) {
            if (c instanceof com.actionsoft.bpms.org.model.CompanyModel cm) {
                if (companyName.equals(cm.getName())) {
                    companyId = cm.getId();
                    break;
                }
            }
        }
        if (companyId == null) {
            companyId = SDK.getORGAPI().createCompany(companyName, "");
            steps.add("createCompany → " + companyId);
        } else {
            steps.add("公司已存在 → " + companyId);
        }
        out.put("companyId", companyId);

        // ② 部门
        String deptId = null;
        for (com.actionsoft.bpms.org.model.DepartmentModel d
                : SDK.getORGAPI().getDepartmentListByCompanyId(companyId)) {
            if (deptName.equals(d.getName())) {
                deptId = d.getId();
                break;
            }
        }
        if (deptId == null) {
            deptId = SDK.getORGAPI().createDepartment(
                    companyId, deptName, "", "", "", "", "");
            steps.add("createDepartment → " + deptId);
        } else {
            steps.add("部门已存在 → " + deptId);
        }

        // 🔴 必须激活部门。
        // 新建的部门默认是**注销态**（isClosed=true / isValid=false），
        // 注销态下该部门及其所有用户会从 cmd 查询、组织树、人员选择器里消失，
        // 表现为「建成功但查不到」——极难判断是创建失败还是状态问题。
        //
        // 实测：createDepartment 后 isClosed=true，执行本步后才是可用的部门。
        com.actionsoft.bpms.org.model.DepartmentModel dmCheck =
                SDK.getORGAPI().getDepartmentById(deptId);
        if (dmCheck != null && dmCheck.isClosed()) {
            try {
                SDK.getORGAPI().activeDepartment(deptId);
            } catch (Exception ex) {
                steps.add("activeDepartment 异常: " + ex.getMessage());
            }
            // 全量刷新：只刷本部门不够，父公司/缓存链也要刷
            SDK.getORGAPI().reloadDepartment();
            SDK.getORGAPI().reloadCompany();
            SDK.getORGAPI().reloadUser();
            com.actionsoft.bpms.org.model.DepartmentModel after =
                    SDK.getORGAPI().getDepartmentById(deptId);
            steps.add("activeDepartment → closed="
                    + (after == null ? "null" : after.isClosed()));
        }
        out.put("deptId", deptId);

        // ③ 角色——createUser 的 roleId 必须指向真实角色，否则报「角色[]不存在」。
        // 必须先查后建：重复创建会抛 AWSDataAccessException
        // 「[未分类/普通员工]不能与现有记录重复」。
        // 🔴 优先用平台**内置**的「普通员工」角色，不要自建。
        //
        // 原因：流程启动权限是**按权限组**授予的，而权限组里挂的是角色。
        // 平台内置的「用户/普通员工」角色（getId≈a2466571…）通常已经在
        // 「普通用户」权限组里；自建角色不在任何组，用它建的用户
        // 会因为「不在任何被授权的权限组」而报「没有启动权限」。
        //
        // 实测：createRole 返回 7b5ee3ee…，而组里实际生效的是 a2466571…，
        // 两者不同，用自建角色建的用户启动流程失败。
        String roleId = null;
        SDK.getORGAPI().reloadRole();
        java.util.List<com.actionsoft.bpms.org.model.RoleModel> allRoles =
                SDK.getORGAPI().getRoles();
        // 先按名称精确匹配
        for (com.actionsoft.bpms.org.model.RoleModel r : allRoles) {
            if (roleName.equals(r.getName()) || roleName.equals(r.getNameI18N())) {
                roleId = r.getId();
                break;
            }
        }
        // 再按「包含」兜底：「用户/普通员工」这种带分类前缀的也能命中
        if (roleId == null) {
            for (com.actionsoft.bpms.org.model.RoleModel r : allRoles) {
                String n = (r.getName() == null ? "" : r.getName())
                        + "/" + (r.getNameI18N() == null ? "" : r.getNameI18N());
                if (n.contains(roleName)) {
                    roleId = r.getId();
                    break;
                }
            }
        }
        if (roleId == null) {
            roleId = SDK.getORGAPI().createRole(roleName, roleCategory);
            steps.add("createRole → " + roleId + "（自建角色，注意可能不在任何权限组）");
        } else {
            steps.add("复用角色 → " + roleId);
        }
        out.put("roleId", roleId);

        // ④ 用户
        List<Map<String, Object>> users = new ArrayList<>();
        Object rawUsers = payload.get("users");
        if (rawUsers instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> m)) {
                    continue;
                }
                String uid = textOr(m.get("uid"), "");
                String uname = textOr(m.get("name"), uid);
                if (uid.isEmpty()) {
                    continue;
                }
                // 同样先查后建，避免重复创建报错
                SDK.getORGAPI().reloadUser();
                UserModel existing = SDK.getORGAPI().getUser(uid);
                int rc;
                if (existing == null) {
                    // 🔴 参数顺序由 32 参版本 createUser 的 setter 调用序列反推：
                    //   1 setUniqueId  2 setDepartmentId  3 setUID  4 setUserName
                    //   5 setUserNo    6 setRoleId        7 setEmail
                    // 写成 (uid, name, deptId, ...) 会把姓名当部门 ID，
                    // 报「部门[张三]不存在」——极难从字面看出是参数错位。
                    rc = SDK.getORGAPI().createUser(
                            uid,        // 1 uniqueId
                            deptId,     // 2 departmentId
                            uid,        // 3 uid
                            uname,      // 4 userName
                            roleId,     // 5 roleId  ← 实测确认
                            uid,        // 6 userNo
                            false);     // 7
                    steps.add("createUser(" + uid + ") rc=" + rc);
                } else {
                    rc = 0;
                    // 已存在的用户如果角色不对（比如之前用了自建角色），
                    // 需要纠正——否则他不在任何被授权的权限组里，
                    // 会报「流程定义没有启动权限」。
                    String curRole = existing.getRoleId();
                    if (roleId != null && !roleId.equals(curRole)) {
                        try {
                            SDK.getORGAPI().updateUserRole(uid, roleId);
                            SDK.getORGAPI().reloadUser();
                            steps.add("纠正角色(" + uid + ") "
                                    + curRole + " → " + roleId);
                        } catch (Exception ex) {
                            steps.add("纠正角色失败(" + uid + "): " + ex.getMessage());
                        }
                    } else {
                        steps.add("用户已存在(" + uid + ")");
                    }
                }
                Map<String, Object> u = new LinkedHashMap<>();
                u.put("uid", uid);
                u.put("name", uname);
                u.put("returnCode", rc);
                UserModel check = SDK.getORGAPI().getUser(uid);
                u.put("exists", check != null);
                if (check != null) {
                    u.put("deptId", check.getDepartmentId());
                    u.put("roleId", check.getRoleId());
                }
                // 部门主管：deptLeader 路由靠这个解析出人。
                // 不设主管时 deptLeader 返回空 → 流程卡在节点上。
                if (m.get("manager") instanceof Boolean b && b) {
                    try {
                        // 两个都要调：
                        //  - updateUserIsManager 置用户级 isManager 标志
                        //  - assertDepartmentManager 写部门-主管关系
                        // 只调后者时，deptLeader 路由解析不出该主管
                        // （实测待办落到了发起人自己而不是主管）。
                        SDK.getORGAPI().updateUserIsManager(uid);
                        SDK.getORGAPI().assertDepartmentManager(deptId, uid);
                        SDK.getORGAPI().reloadUser();
                        SDK.getORGAPI().reloadDepartment();
                        steps.add("设为主管(" + uid + ")");
                    } catch (Exception ex) {
                        steps.add("设主管失败(" + uid + "): " + ex.getMessage());
                    }
                }
                users.add(u);
            }
        }
        out.put("users", users);
        out.put("managers",
                SDK.getORGAPI().getManagersByDepartment(deptId).stream()
                        .map(com.actionsoft.bpms.org.model.UserModel::getUID)
                        .toList());

        // 诊断：部门/用户是否为注销态。注销态会从 cmd 查询和数据列表里消失，
        // 表现为「建成功了但查不到」——极易误判为创建失败。
        Map<String, Object> diag = new LinkedHashMap<>();
        if (dmCheck != null) {
            diag.put("deptName", dmCheck.getName());
            diag.put("deptClosed", dmCheck.isClosed());
            diag.put("deptValid", dmCheck.isValid());
        }
        List<String> userDiag = new ArrayList<>();
        for (Map<String, Object> u : users) {
            String uid = String.valueOf(u.get("uid"));
            UserModel m2 = SDK.getORGAPI().getUser(uid);
            if (m2 == null) {
                userDiag.add(uid + ":null");
                continue;
            }
            userDiag.add(uid + " closed=" + m2.isClosed()
                    + " isManager=" + m2.isManager()
                    + " roleId=" + m2.getRoleId());
        }
        diag.put("users", userDiag);
        out.put("diagnostics", diag);
        out.put("steps", steps);
        return out;
    }

    private static String textOr(Object v, String dft) {
        String s = v == null ? "" : String.valueOf(v).trim();
        return s.isEmpty() ? dft : s;
    }
}
