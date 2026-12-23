package com.awspaas.user.apps.tools.mcpserver.service;

import java.util.List;

final class RecallToolSeeds {
    private static final String OUTPUT = """
            {"type":"object","properties":{"verified":{"type":"boolean"},"processInstanceId":{"type":"string"},"previousActiveTaskId":{"type":"string"},"taskInstanceId":{"type":"string"},"activityDefinitionId":{"type":"string"}},"required":["verified","processInstanceId","previousActiveTaskId","taskInstanceId","activityDefinitionId"]}
            """;
    static List<McpConfigSeeder.ToolSeed> seeds() {
        return List.of(
            new McpConfigSeeder.ToolSeed("task.undo","undo_task",64,false,false,
                "原办理人收回本人已办任务。要求唯一当前人工待办和原生资格检查，返回原节点的新待办；不回滚表单。",
                """
                {"type":"object","additionalProperties":false,"properties":{"taskInstanceId":{"type":"string","minLength":1,"maxLength":64,"description":"本人原已办任务 ID，不是下游待办。"},"expectedActiveTaskId":{"type":"string","minLength":1,"maxLength":64,"description":"本实例当前唯一普通人工待办 ID。"},"reason":{"type":"string","minLength":1,"maxLength":200}},"required":["taskInstanceId","expectedActiveTaskId","reason"]}
                """,OUTPUT),
            new McpConfigSeeder.ToolSeed("process.revoke","revoke_process",65,false,false,
                "由原发起人在原实例撤销重办，保留单据但变量可能清除。支持唯一普通人工待办或唯一按本实例关联的信号等待，不等同于终止或取消。",
                """
                {"type":"object","additionalProperties":false,"properties":{"processInstanceId":{"type":"string","minLength":1,"maxLength":64},"expectedActiveTaskId":{"type":"string","minLength":1,"maxLength":64,"description":"本实例当前唯一普通人工待办或本实例信号订阅的任务 ID。"},"reason":{"type":"string","minLength":1,"maxLength":200}},"required":["processInstanceId","expectedActiveTaskId","reason"]}
                """,OUTPUT));
    }
}
