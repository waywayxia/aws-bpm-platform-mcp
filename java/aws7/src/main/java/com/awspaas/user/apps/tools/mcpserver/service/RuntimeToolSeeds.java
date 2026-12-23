package com.awspaas.user.apps.tools.mcpserver.service;

import java.util.List;

/** 7 platform runtime tool contracts, synchronized from the validated baseline. */
final class RuntimeToolSeeds {
    static List<McpConfigSeeder.ToolSeed> assignmentSeeds(List<McpConfigSeeder.ToolSeed> tools) {
        return tools.stream().filter(seed -> List.of("task.claim","task.collaborate","task.list.mine","model.plan").contains(seed.actionCode())).toList();
    }

    static List<McpConfigSeeder.ToolSeed> seeds() {
        return List.of(
            new McpConfigSeeder.ToolSeed("task.list.mine",
                    "list_my_tasks",
                    61,
                    true,
                    true,
                    "查询本人直接待办，支持按实例过滤；includeClaimable=true时追加本人角色共享待办。",
                    "{\"additionalProperties\":false,\"type\":\"object\",\"properties\":{\"pageSize\":{\"default\":20,\"maximum\":100,\"type\":\"integer\",\"minimum\":1},\"page\":{\"default\":1,\"type\":\"integer\",\"minimum\":1},\"processInstanceId\":{\"type\":\"string\",\"description\":\"可选：仅查询这个实例中当前账号的活动任务。\"},\"includeClaimable\":{\"type\":\"boolean\",\"default\":false,\"description\":\"追加当前账号所属角色的共享待办，仅显示未认领候选。\"}}}",
                    "{\"type\":\"object\",\"properties\":{\"total\":{\"type\":\"integer\"},\"pageSize\":{\"type\":\"integer\"},\"page\":{\"type\":\"integer\"},\"items\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"processInstanceId\":{\"type\":\"string\"},\"processDefinitionId\":{\"type\":[\"string\",\"null\"]},\"formSummary\":{\"type\":[\"string\",\"null\"]},\"read\":{\"type\":\"boolean\"},\"taskInstanceId\":{\"type\":\"string\"},\"state\":{\"type\":\"integer\"},\"parentTaskInstanceId\":{\"type\":[\"string\",\"null\"]},\"beginTime\":{\"type\":[\"string\",\"null\"]},\"activityDefinitionId\":{\"type\":[\"string\",\"null\"]},\"title\":{\"type\":[\"string\",\"null\"]},\"priority\":{\"type\":\"integer\"},\"dueTime\":{\"type\":[\"string\",\"null\"]}},\"required\":[\"taskInstanceId\",\"processInstanceId\",\"priority\",\"read\"]}}},\"required\":[\"total\",\"page\",\"pageSize\",\"items\"]}"),

            new McpConfigSeeder.ToolSeed("task.claim","claim_task",64,false,false,
                    "角色共享任务认领或交回、个人并签抢先接收。",
                    "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"taskInstanceId\",\"operation\"],\"properties\":{\"taskInstanceId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":64},\"operation\":{\"type\":\"string\",\"enum\":[\"claim\",\"unclaim\",\"receive\"]}}}",
                    "{\"type\":\"object\",\"required\":[\"verified\",\"operation\",\"taskInstanceId\",\"processInstanceId\",\"nodeTaskCount\"],\"properties\":{\"verified\":{\"type\":\"boolean\"},\"operation\":{\"type\":\"string\"},\"taskInstanceId\":{\"type\":\"string\"},\"processInstanceId\":{\"type\":\"string\"},\"nodeTaskCount\":{\"type\":\"integer\"}}}"),
            new McpConfigSeeder.ToolSeed("task.collaborate","collaborate_task",65,false,false,
                    "对本人直接人工待办执行转办、动态加签、完成加签、收回未完成加签及全员并签动态增减未办结办理人。",
                    "{\"type\":\"object\",\"additionalProperties\":false,\"required\":[\"taskInstanceId\",\"operation\",\"comment\"],\"properties\":{\"taskInstanceId\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":64},\"operation\":{\"type\":\"string\",\"enum\":[\"transfer\",\"addSign\",\"finishSign\",\"takeBackSign\",\"addParticipant\",\"removeParticipant\"]},\"target\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":64,\"description\":\"transfer/addSign/addParticipant/removeParticipant必填一个目标UID；finishSign/takeBackSign不接受。\"},\"comment\":{\"type\":\"string\",\"minLength\":1,\"maxLength\":200,\"description\":\"单行纯文本。收回加签及移除人员仅记录平台动作，不保证保存传入原因。\"}}}",
                    "{\"type\":\"object\",\"required\":[\"verified\",\"operation\",\"processInstanceId\",\"taskInstanceId\",\"nodeTaskCount\",\"tasks\"],\"properties\":{\"verified\":{\"type\":\"boolean\"},\"operation\":{\"type\":\"string\"},\"processInstanceId\":{\"type\":\"string\"},\"taskInstanceId\":{\"type\":\"string\"},\"nodeTaskCount\":{\"type\":\"integer\"},\"tasks\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"taskInstanceId\":{\"type\":\"string\"},\"state\":{\"type\":\"integer\"},\"target\":{\"type\":\"string\"},\"parentTaskInstanceId\":{\"type\":[\"string\",\"null\"]}}}}}}"),
            new McpConfigSeeder.ToolSeed("process.status.get",
                    "get_process_status",
                    62,
                    true,
                    true,
                    "查询当前账号有权访问实例的状态、当前任务和跟踪类型；可显式读取正式审批记录。",
                    "{\"additionalProperties\":false,\"type\":\"object\",\"properties\":{\"processInstanceId\":{\"minLength\":1,\"type\":\"string\",\"maxLength\":64},\"includeComments\":{\"type\":\"boolean\",\"description\":\"默认false；true时读取正式审批记录，最多返回100条，并返回总数和截断标记。\"},\"variableNames\":{\"type\":\"array\",\"maxItems\":20,\"items\":{\"type\":\"string\"},\"description\":\"可选：只回读明确列出的实例变量，不自动返回所有上下文。\"},\"includeMyTaskHistory\":{\"type\":\"boolean\",\"description\":\"默认 false；回读当前账号本人最多 50 条人工已办。\"}},\"required\":[\"processInstanceId\"]}",
                    "{\"type\":\"object\",\"properties\":{\"exception\":{\"type\":\"boolean\"},\"processInstanceId\":{\"type\":\"string\"},\"processDefinitionId\":{\"type\":[\"string\",\"null\"]},\"processDefinitionVersionId\":{\"type\":[\"string\",\"null\"]},\"started\":{\"type\":\"boolean\"},\"title\":{\"type\":[\"string\",\"null\"]},\"controlState\":{\"type\":[\"string\",\"null\"]},\"activeTaskCount\":{\"type\":\"integer\"},\"createTime\":{\"type\":[\"string\",\"null\"]},\"businessKey\":{\"type\":[\"string\",\"null\"]},\"ended\":{\"type\":\"boolean\"},\"overtime\":{\"type\":\"boolean\"},\"startTime\":{\"type\":[\"string\",\"null\"]},\"endTime\":{\"type\":[\"string\",\"null\"]},\"tasks\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"trackDiagramType\":{\"type\":[\"string\",\"null\"]},\"commentCount\":{\"type\":\"integer\"},\"comments\":{\"type\":\"array\",\"items\":{\"type\":\"object\"}},\"commentsTruncated\":{\"type\":\"boolean\"},\"myTaskHistory\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"taskInstanceId\":{\"type\":\"string\"},\"activityDefinitionId\":{\"type\":[\"string\",\"null\"]},\"controlState\":{\"type\":[\"string\",\"null\"]},\"endTime\":{\"type\":[\"string\",\"null\"]},\"undoFlag\":{\"type\":\"boolean\"}}}},\"myTaskHistoryTruncated\":{\"type\":\"boolean\"}},\"required\":[\"processInstanceId\",\"started\",\"ended\",\"exception\",\"overtime\",\"activeTaskCount\"]}"),
            new McpConfigSeeder.ToolSeed("task.complete",
                    "complete_task",
                    63,
                    false,
                    false,
                    "办理本人活动任务并回读。默认向前；按模型退回、补正直送或终止须明确菜单名和非空意见。不支持任意跳转。",
                    "{\"additionalProperties\":false,\"type\":\"object\",\"properties\":{\"comment\":{\"type\":\"string\",\"maxLength\":10000,\"description\":\"纯文本审核意见；省略时保留既有暂存意见。\"},\"taskInstanceId\":{\"description\":\"task.list.mine 或 instance.start 返回的任务 ID。\",\"type\":\"string\"},\"outcome\":{\"type\":\"string\",\"description\":\"省略时使用已暂存动作或模型默认向前动作；兼容旧入参同意。退回、补正直送或终止仅限模型已配置的唯一菜单，须显式传菜单名和非空comment。\"}},\"required\":[\"taskInstanceId\"]}",
                    "{\"type\":\"object\",\"properties\":{\"processInstanceId\":{\"type\":\"string\"},\"taskInstanceId\":{\"type\":\"string\"},\"state\":{\"type\":\"string\"},\"outcome\":{\"type\":\"string\"},\"tasks\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"taskInstanceId\":{\"type\":\"string\"},\"state\":{\"type\":\"integer\"},\"beginTime\":{\"type\":\"string\"},\"activityDefinitionId\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"target\":{\"type\":\"string\"}}}}},\"required\":[\"taskInstanceId\"]}"),

            new McpConfigSeeder.ToolSeed("instance.start",
                    "start_process_instance",
                    60,
                    false,
                    false,
                    "按具体定义启动，保留 businessKey 和变量。SDK 选版不符时拒绝建单。返回 processDefId 是实际版本，versionMatched 为 false 时核对原实例，勿重试。指定其他发起人需管理员。",
                    "{\"additionalProperties\":false,\"type\":\"object\",\"properties\":{\"variables\":{\"description\":\"流程变量，写入实例上下文。\",\"type\":\"object\"},\"businessKey\":{\"description\":\"业务主键，便于外部系统反查。\",\"type\":\"string\"},\"processDefId\":{\"description\":\"流程定义ID；测试可使用设计态，无需发布运行版。\",\"type\":\"string\"},\"title\":{\"description\":\"实例标题，默认取流程名。\",\"type\":\"string\"},\"asUser\":{\"description\":\"可选发起账号；非当前用户时必须为管理员调用。\",\"type\":\"string\"}},\"required\":[\"processDefId\"]}",
                    "{\"type\":\"object\",\"properties\":{\"requestedProcessDefId\":{\"type\":\"string\"},\"versionMatched\":{\"type\":\"boolean\"},\"processInstanceId\":{\"type\":\"string\"},\"starter\":{\"type\":\"string\"},\"businessKey\":{\"type\":[\"string\",\"null\"]},\"state\":{\"type\":\"string\"},\"processDefId\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"tasks\":{\"type\":\"array\",\"items\":{\"type\":\"object\",\"properties\":{\"taskInstanceId\":{\"type\":\"string\"},\"state\":{\"type\":\"integer\"},\"beginTime\":{\"type\":\"string\"},\"activityDefinitionId\":{\"type\":\"string\"},\"title\":{\"type\":\"string\"},\"target\":{\"type\":\"string\"}}}}},\"required\":[\"processInstanceId\",\"tasks\"]}")
        );
    }
}
