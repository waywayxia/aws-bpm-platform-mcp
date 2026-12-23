package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import java.util.*;

/** 7.1GA business tools. Task and view bindings are looked up by the server. */
final class BusinessToolSeeds {
    private static final Map<String,Object> ID = Map.of("type","string","minLength",1,"maxLength",128);
    private static final Map<String,Object> PAGE = Map.of("type","integer","minimum",1,"maximum",10000);
    private static final Map<String,Object> SIZE = Map.of("type","integer","minimum",1,"maximum",100);

    static List<McpConfigSeeder.ToolSeed> seeds() {
        return List.of(
            tool(201,"form.runtime.get",true,"查看本人活动任务主表可见字段、只读权限、子表和 revision。", "taskInstanceId"),
            tool(202,"form.runtime.save",false,"用上次读取的 revision 局部保存本人活动任务主表。values 为可编辑业务字段，不提交任务。", "taskInstanceId","revision","values"),
            tool(203,"form.grid.list",true,"按子表 BO 名分页读取本人任务的 AjaxTable，返回行权限与 revision。", "taskInstanceId","boName"),
            tool(204,"form.grid.save",false,"保存一行明细。省略 rowId 新增，修改需携带 rowId 和该行 revision。先保存主表。", "taskInstanceId","boName","values"),
            tool(205,"form.grid.remove",false,"移除本人活动任务允许移除的一行，须提供行 revision 与 confirm=REMOVE_ROW。", "taskInstanceId","boName","rowId","revision","confirm"),
            tool(206,"dw.query",true,"以调用人权限读取数据视图可见列、分页和合计。传子视图 ID，不传 SQL。", "dwViewId"));
    }

    private static McpConfigSeeder.ToolSeed tool(int order,String code,boolean read,String title,String... required) {
        Map<String,Object> props = new LinkedHashMap<>();
        for (String name : required) props.put(name,switch (name) {
            case "values" -> Map.of("type","object");
            case "confirm" -> Map.of("type","string","enum",List.of("REMOVE_ROW"));
            default -> ID;
        });
        if (code.equals("form.grid.save")) { props.put("rowId",ID); props.put("revision",ID); }
        if (code.equals("form.grid.list") || code.equals("dw.query")) {
            props.put("page", PAGE); props.put("pageSize", SIZE);
        }
        if (code.equals("form.grid.save") || code.equals("form.grid.remove")) { props.put("page",PAGE); props.put("pageSize",SIZE); }
        Map<String,Object> schema = new TreeMap<>();
        schema.put("type","object"); schema.put("properties",props);
        schema.put("required",List.of(required)); schema.put("additionalProperties",false);
        return new McpConfigSeeder.ToolSeed(code,code.replace('.','_'),order,read,read,title,
                JSON.toJSONString(schema),"{\"type\":\"object\"}");
    }
}
