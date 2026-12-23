package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.util.*;

/** Small configuration workflows; raw SQL/cmd/URL inputs are intentionally absent. */
final class DictionaryToolSeeds {
    static List<McpConfigSeeder.ToolSeed> seeds() {
        List<McpConfigSeeder.ToolSeed> tools=new ArrayList<>();
        JSONObject key=object(Map.of("appId",field("string","所属测试应用"),"dictKey",field("string","全平台唯一字典标识，字母数字点横线下划线")),List.of("appId","dictKey"));
        add(tools,"dictionary.get","dictionary_get",true,"读取7平台指定应用的基础字典及全部/启用选项，需要管理员会话。返回稳定编码、名称、排序和状态。",key);
        JSONObject create=JSON.parseObject(key.toJSONString());JSONObject props=create.getJSONObject("properties");props.put("name",field("string","字典名称，最多100字符"));
        JSONObject item=object(Map.of("parentCode",field("string","两级字典的上级编码，使用时每项均须提供，写入 EXTTEXT1"),"code",field("string","稳定编码，最多64字符"),"name",field("string","中文名称"),"order",field("integer","默认按输入顺序10递增"),"active",field("boolean","默认true")),List.of("code","name"));
        props.put("items",new JSONObject(Map.of("type","array","minItems",1,"maxItems",100,"items",item)));create.put("required",List.of("appId","dictKey","name","items"));
        add(tools,"dictionary.create","dictionary_create",false,"新建7平台平面基础字典，最少appId/dictKey/name/items(code,name)。默认启用、按10递增排序并补齐原生扩展空值；同标识同配置复用，冲突拒绝，不覆盖已有维护数据。管理员会话。",create);
        JSONObject form=object(Map.of("parentField",field("string","可选，同表上级单选基础字典字段名，按 EXTTEXT1 级联"),"formDefId",field("string","已有表单ID"),"fieldName",field("string","已有主表文本字段名"),"dictKey",field("string","同应用平面基础字典标识")),List.of("formDefId","fieldName","dictKey"));
        add(tools,"form.configure.key_dictionary","form_configure_key_dictionary",false,"为7表单主表字段绑定同应用基础字典，须先在业务应用声明com.actionsoft.apps.dict关联依赖；单选保存稳定编码。普通文本可转列表，默认保留其他字段/子表/脚本/规则；不同已有数据源拒绝覆盖。管理员会话。",form);
        JSONObject columns=object(Map.of("source",field("string","源BO字段名"),"target",field("string","可选回填目标字段名"),"title",field("string","默认源字段标题"),"hidden",field("boolean","默认false"),"searchable",field("boolean","默认可见列true、隐藏列false")),List.of("source"));
        JSONObject grid=object(Map.of("formDefId",field("string","已有表单ID"),"fieldName",field("string","主表文本触发字段"),"sourceBo",field("string","同应用本地BO_EU_实体表"),"columns",new JSONObject(Map.of("type","array","minItems",1,"maxItems",30,"items",columns)),"title",field("string","默认触发字段标题"),"pageSize",new JSONObject(Map.of("type","integer","minimum",1,"maximum",50,"description","默认10行"))),List.of("formDefId","sourceBo","columns"));
        grid.getJSONObject("properties").putAll(Map.of("targetGrid",field("string","同表单唯一 Ajax 子表 BO 名，与 fieldName 二选一。用原生工具条多选录入，每列须指定 target"),
                "ownerField",field("string","子表录入可选，源表当前账号列 TEXT"),"departmentField",field("string","子表录入可选，源表当前部门 ID 列 TEXT"),
                "enabledField",field("string","子表录入可选，源表启用列 TEXT，固定匹配 Y"),"positiveField",field("string","子表录入可选，源表正余额列 NUMBER")));
        add(tools,"form.configure.grid_dictionary","form_configure_grid_dictionary",false,"管理员绑定同应用本地 BO。fieldName 回填主表单行，targetGrid 创建子表多选关联录入按钮。默认每页10条，按需过滤，业务权限、重复与额度须由服务端另验。",grid);
        return tools;
    }
    private static JSONObject field(String type,String desc){return new JSONObject(Map.of("type",type,"description",desc));}
    private static JSONObject object(Map<String,?> props,List<String> required){JSONObject o=new JSONObject(true);o.put("type","object");o.put("properties",new JSONObject(new java.util.LinkedHashMap<>(props)));o.put("required",required);o.put("additionalProperties",false);return o;}
    private static void add(List<McpConfigSeeder.ToolSeed> tools,String action,String name,boolean read,String desc,JSONObject schema){tools.add(new McpConfigSeeder.ToolSeed(action,name,110+tools.size(),read,true,desc,schema.toJSONString(),"{\"type\":\"object\",\"properties\":{\"verified\":{\"type\":\"boolean\"}},\"required\":[\"verified\"]}"));}
}
