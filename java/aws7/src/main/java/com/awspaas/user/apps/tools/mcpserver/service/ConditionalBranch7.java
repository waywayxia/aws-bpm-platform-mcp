package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.HashSet;
import java.util.Set;

/** Resolve an audit-menu condition against the actual preceding user task, never another node. */
final class ConditionalBranch7 {
    private ConditionalBranch7() {}

    static JSONArray menu(JSONObject task) {
        if (!(task.get("menuActions") instanceof JSONArray) || task.getJSONArray("menuActions").isEmpty()
                || task.containsKey("commentModels") || task.containsKey("terminateAction") || task.containsKey("returnAction")
                || task.containsKey("parallelReturn") || task.containsKey("branchReturn") || !(task.get("branch") instanceof JSONObject))
            throw invalid("menuActions 用于分流前的人工任务，需非空数组且不能混用其他菜单");
        JSONArray menus=new JSONArray();
        Set<String> seen=new HashSet<>();
        for (Object value : task.getJSONArray("menuActions")) {
            String name=ModelPlanService.text(value);
            if (!(value instanceof String) || !name.matches("[\\p{L}\\p{N} _-]{1,40}") || !seen.add(name))
                throw invalid("menuActions 要求不重复的简短菜单名称");
            JSONObject item=ProcessDefineBuilder.comment(name,"",menus.isEmpty());
            item.put("orderIndex",menus.size()+1);
            menus.add(item);
        }
        return menus;
    }

    static JSONArray menusOf(JSONObject task) {
        for (Object raw:task.getJSONArray("dataAttributes")) {
            JSONObject attr=(JSONObject)raw;
            if ("AWSProperties".equals(attr.getString("name")))
                return JSONObject.parseObject(ProcessDefineBuilder.urlDecode(attr.getString("value"))).getJSONArray("commentModels");
        }
        throw invalid("分流前节点缺少菜单属性");
    }

    static void validateTasks(JSONArray tasks, int depth, boolean parentParallel) {
        if (tasks == null || tasks.isEmpty()) throw invalid("路径至少需要一个任务");
        for (Object raw : tasks) {
            if (!(raw instanceof JSONObject task)) throw invalid("任务须为对象");
            if (depth == 2) {
                for (String key : Set.of("signalWait","branchReturn","returnAction","terminateAction","parallelReturn","sign","firstReceive","collaboration"))
                    if (task.containsKey(key)) throw invalid("内层路径不支持 "+key);
            }
            if (!task.containsKey("branch")) {
                if (task.containsKey("menuActions")) throw invalid("menuActions 须在分流前节点配置");
                continue;
            }
            if (!(task.get("branch") instanceof JSONObject branch) || !(branch.get("paths") instanceof JSONArray paths)
                    || paths.isEmpty()) throw invalid("branch 需要非空 paths");
            String type = branch.getString("type");
            if (type==null) type="exclusive";
            type=type.trim().toLowerCase(java.util.Locale.ROOT);
            if (!Set.of("exclusive","inclusive","parallel").contains(type)) throw invalid("未知网关类型");
            boolean parallel="parallel".equals(type);
            if (depth>=2 || parentParallel || (depth==1 && parallel)) throw invalid("仅支持两层排他或包容条件网关");
            if (depth==1 && (task.containsKey("parallelReturn") || branch.containsKey("branchReturn") || task.containsKey("branchReturn")
                    || task.containsKey("signalWait") || task.containsKey("sign") || task.containsKey("collaboration")))
                throw invalid("内层分流须为普通人工任务，不支持跨层退回");
            if ((parallel || depth==1 || task.containsKey("menuActions")) && paths.size()<2) throw invalid("网关至少两路");
            if (task.containsKey("menuActions") && (task.containsKey("signalWait") || task.containsKey("sign")
                    || task.containsKey("collaboration"))) throw invalid("菜单选路须为普通人工节点");
            validate(task,paths);
            for (Object value:paths) {
                JSONObject path=(JSONObject)value;
                if (parallel && (path.containsKey("condition") || path.getBooleanValue("default")))
                    throw invalid("并行网关不能配置条件或默认线");
                if (depth==1 && path.containsKey("branchReturn")) throw invalid("不支持跨层退回");
                if (!(path.get("tasks") instanceof JSONArray children)) throw invalid("路径需要 tasks 数组");
                validateTasks(children,depth+1,parallel);
            }
        }
    }

    private static void validate(JSONObject task, JSONArray paths) {
        JSONArray menus=task.containsKey("menuActions") ? menu(task) : task.getJSONArray("commentModels");
        int defaults=0;
        Set<String> selected = new HashSet<>();
        for (Object value : paths) {
            if (!(value instanceof JSONObject)) throw invalid("paths[] 必须为对象");
            JSONObject path=(JSONObject)value;
            if (path.containsKey("default") && !(path.get("default") instanceof Boolean)) throw invalid("default 需要布尔值");
            if (path.getBooleanValue("default") && ++defaults>1) throw invalid("每个分流网关只能指定一条默认路径");
            if (!path.containsKey("condition")) continue;
            if (!(path.get("condition") instanceof JSONObject)) throw invalid("condition 应为单个条件对象");
            JSONObject condition=path.getJSONObject("condition");
            if (ModelPlanService.text(condition.get("field")).isEmpty()) throw invalid("条件缺少 field");
            String scope=condition.getString("scope");
            if ((scope==null || scope.trim().isEmpty() || "BO_DATA".equals(scope)) && ModelPlanService.text(condition.get("boName")).isEmpty())
                throw invalid("BO_DATA 条件应提供 BO 实体名 boName");
            if ("USER_COMMENT".equals(scope)) {
                if (!selected.add(condition.getString("field")) && !"inclusive".equalsIgnoreCase(task.getJSONObject("branch").getString("type")))
                    throw invalid("同一排他网关不能重复匹配一个菜单");
                if (condition.containsKey("op") && !"select".equals(condition.get("op"))) throw invalid("审核菜单比较方式只能为 select");
                if (menus==null || menus.isEmpty()) {
                    if (!"提交".equals(condition.getString("field")) || task.containsKey("commentModels")) throw invalid("请在分流前的人工节点声明 menuActions 或 commentModels");
                } else resolve(condition,menus);
            }
        }
        if (task.containsKey("menuActions")) {
            if (selected.isEmpty()) throw invalid("menuActions 需配合同节点 USER_COMMENT 选路");
            if (defaults==0) for (Object raw:menus)
                if (!selected.contains(((JSONObject)raw).getString("actionName")))
                    throw invalid("存在无对应路径的菜单，请补条件或默认线");
        }
    }

    static JSONObject resolve(JSONObject condition,JSONArray menus) {
        String field=ModelPlanService.text(condition.get("field"));
        JSONObject match=null;
        if (menus!=null) for (Object value : menus) {
            if (!(value instanceof JSONObject)) throw invalid("菜单格式无效");
            JSONObject menu=(JSONObject)value;
            if (!field.equals(menu.getString("actionName")) && !field.equals(menu.getString("id"))) continue;
            if (match!=null) throw invalid("审核菜单名称或 ID 不唯一");
            match=menu;
        }
        if (match==null || ModelPlanService.text(match.get("id")).isEmpty() || ModelPlanService.text(match.get("actionName")).isEmpty())
            throw invalid("USER_COMMENT 未匹配到分流前节点的具名菜单及 ID");
        if (!ModelPlanService.text(match.get("actionType")).isEmpty()) throw invalid("选路菜单须为向前动作");
        String name=match.getString("actionName");
        String selected=ModelPlanService.text(condition.get("value"));
        if (!selected.isEmpty() && !name.equals(selected)) throw invalid("菜单条件 value 与实际菜单名不一致");
        JSONObject bound=new JSONObject(true);
        bound.put("scope","USER_COMMENT");bound.put("field",match.getString("id"));
        bound.put("fieldTitle","false");bound.put("value",name);
        return bound;
    }
    private static McpServiceException invalid(String message) {return new McpServiceException("INVALID_BRANCH",message);}
}
