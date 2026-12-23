package com.awspaas.user.apps.tools.mcpserver.service;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
final class DiagnosticToolSeeds {
    static List<McpConfigSeeder.ToolSeed> seeds(){
        return List.of(
            tool("diagnostic.log.files","diagnostic_log_files",130,"7管理员只读列举当前服务原生日志文件，返回文件名/大小/更新时间，最多200项。日志名按实际配置发现，不写死aws.log，不读取任意路径。",Map.of()),
            tool("diagnostic.log.tail","diagnostic_log_tail",131,"7管理员只读查询日志尾部，默认当前实例日志/50行/asc，最多200行与4万字符。先枚举校验文件；支持尾部窗口内关键词及上下文，常见凭据脱敏。",Map.of(
                "file",field("string","可选，原生列表中的文件名；默认aws.inst对应日志，否则需唯一当前候选；不接受路径"),
                "lines",integer(1,200,"默认50，尾部行数而非分页"),"order",new JSONObject(Map.of("type","string","enum",List.of("asc","desc"),"description","默认asc，最近N行按原文件顺序")),
                "keyword",new JSONObject(Map.of("type","string","maxLength",80,"description","可选，大小写敏感的字面关键词，仅检索所取尾部窗口")),"context",integer(0,3,"关键词前后行数，默认1"))),
            process(),
            new McpConfigSeeder.ToolSeed("diagnostic.txguard.rules","diagnostic_txguard_rules",135,true,false,
                "管理员只读查看事务增强应用的草稿、当前生效规则和运行版本，不刷新配置。",
                "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}",
                """
                {"type":"object","required":["revision","active","drafts","valid","ready"],"properties":{"revision":{"type":"string"},"drafts":{"type":"array","items":{"type":"object"}},"active":{"type":"array","items":{"type":"object"}},"ready":{"type":"boolean"},"valid":{"type":"boolean"}}}
                """),
            new McpConfigSeeder.ToolSeed("diagnostic.txguard.errors","diagnostic_txguard_errors",136,true,false,
                "管理员只读查看事务增强异常。按应用、流程、实例、类型、结果与平台时间筛选，默认最近30条，最多100条。",
                new JSONObject(Map.of("type","object","additionalProperties",false,"properties",Map.of(
                    "APP_CODE",field("string","目标应用 ID"),"FLOW_CODE",field("string","流程定义 ID"),
                    "INSTANCE_CODE",field("string","流程实例 ID"),"ERROR_TYPE",field("string","异常类型全名"),
                    "OUTCOME",field("string","处理结果"),"from",field("string","起始 yyyy-MM-dd HH:mm:ss"),
                    "to",field("string","截止 yyyy-MM-dd HH:mm:ss"),"limit",integer(1,100,"默认30")))).toJSONString(),
                """
                {"type":"object","required":["records","truncated"],"properties":{"records":{"type":"array","items":{"type":"object"}},"truncated":{"type":"boolean"}}}
                """),
            tool("diagnostic.transaction.snapshot","diagnostic_transaction_snapshot",134,
                "7 管理员只读查询当前 JVM 的活动本地事务，按持续时间降序。依赖事务观测 Agent，关注 skippedUpdates 和 truncated。",Map.of(
                "minAgeMs",integer(0,Integer.MAX_VALUE,"最短观测时长，默认0毫秒"),
                "limit",integer(1,50,"默认20条"),
                "threadId",new JSONObject(Map.of("type","integer","minimum",1,"description","可选，同一 JVM 的线程 ID")))),
            tool("diagnostic.thread.snapshot","diagnostic_thread_snapshot",132,"7管理员只读线程诊断：默认slow为平台登记慢任务，top为完成历史Top5，all为有限JMX快照含等待锁/持有者及死锁检测。不强停线程，不开启CPU或竞争监控。",Map.of(
                "view",new JSONObject(Map.of("type","string","enum",List.of("slow","top","all"),"description","默认slow；slow/top经原生SLA，all读取本JVM MXBean")),
                "limit",integer(1,50,"默认20；仅限制返回行，不扩大原生候选范围"),"stackDepth",integer(0,32,"默认16帧，top无历史堆栈"),
                "nameContains",new JSONObject(Map.of("type","string","maxLength",80,"description","字面筛选线程名/原生任务标题")),"threadId",new JSONObject(Map.of("type","integer","minimum",1,"description","可选，仅all定位一个线程；须结合instanceName/pid/jvmStartTime判断身份")))));
    }
    private static McpConfigSeeder.ToolSeed process(){
        return new McpConfigSeeder.ToolSeed("diagnostic.process.snapshot","diagnostic_process_snapshot",133,true,false,
                "7 管理员只读诊断单个实例，返回原定义状态、活动任务、信号等待、父任务、转移、并行汇聚和子实例线索。先检查 gaps 和 truncated，不执行修复。",
                """
                {"type":"object","additionalProperties":false,"required":["processInstanceId"],"properties":{"processInstanceId":{"type":"string","minLength":1,"maxLength":64}}}
                """,
                """
                {"type":"object","required":["processInstanceId","definitionStatus","diagnosis","activeTasks","history","transitions","gaps","truncated"],"properties":{"processInstanceId":{"type":"string"},"diagnosis":{"type":"string"},"definitionStatus":{"type":"string"},"activeTasks":{"type":"array","items":{"type":"object"}},"history":{"type":"array","items":{"type":"object"}},"transitions":{"type":"array","items":{"type":"object"}},"gaps":{"type":"array","items":{"type":"string"}},"truncated":{"type":"boolean"}}}
                """);
    }
    private static JSONObject field(String type,String description){return new JSONObject(Map.of("type",type,"description",description));}
    private static JSONObject integer(int min,int max,String description){return new JSONObject(Map.of("type","integer","minimum",min,"maximum",max,"description",description));}
    private static McpConfigSeeder.ToolSeed tool(String action,String name,int order,String description,Map<String,?> properties){JSONObject schema=new JSONObject(Map.of("type","object","properties",properties,"additionalProperties",false));String array=action.endsWith(".files")?"files":action.endsWith(".tail")?"lines":action.equals("diagnostic.transaction.snapshot")?"transactions":"threads";
        JSONObject output=new JSONObject(Map.of("type","object","properties",Map.of(array,Map.of("type","array","items",Map.of("type","object")),"truncated",Map.of("type","boolean"),"source",Map.of("type","string")),"required",List.of(array,"truncated","source")));
        if (array.equals("transactions")) {
            JSONObject props=new JSONObject(new LinkedHashMap<>(output.getJSONObject("properties")));
            for(String field:List.of("capacity","tracked","matched","skippedUpdates"))props.put(field,Map.of("type","integer"));
            props.put("jvmId",Map.of("type","string"));
            JSONObject mutable=new JSONObject();
            mutable.put("type","object");
            mutable.put("properties",props);
            mutable.put("required",List.of("transactions","source","truncated","jvmId","capacity","tracked","matched","skippedUpdates"));
            output=mutable;
        }
        return new McpConfigSeeder.ToolSeed(action,name,order,true,false,description,schema.toJSONString(),output.toJSONString());}
}
