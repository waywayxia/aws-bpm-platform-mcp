package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** Small, explicit schemas for native 6.3GA AMC workflows. */
final class AppLifecycleToolDefinitions {
    static List<McpConfigSeeder.ToolSeed> seeds() {
        List<McpConfigSeeder.ToolSeed> list=new ArrayList<>();
        add(list,"get","app_get",true,true,"读取用户应用安装状态、版本、构建号和启动时间；需要管理员会话。",new String[][]{},new String[]{});
        add(list,"create","app_create",false,true,"新建6.3GA标准Web应用，默认1.0.1，自动补平台依赖与隐藏移动入口。同ID同名称同版本复用，冲突拒绝。管理员会话。",
            new String[][]{{"name","string","应用名称"},{"version","string","主版本.次版本.构建号，默认1.0.1"},{"description","string","应用简介，默认空"}},new String[]{"name"});
        add(list,"restart","app_restart",false,false,"重启一个已运行用户应用，不重启JVM。拒绝MCP自身及父应用，回读启动时间。超时结果未知时先app_get，不自动重试。管理员会话。",new String[][]{},new String[]{});
        add(list,"distribute","app_distribute",false,false,"调用平台分发生成.app包，返回去掉SID的原生下载路径；下载时使用当前会话。不向其他环境推送或发布到应用商店。管理员会话。",new String[][]{},new String[]{});
        add(list,"package.upload","app_upload_package",false,false,"把可信.app包上传到平台原生待安装/升级区，回读SHA-256。最多700KiB；大包用原生控制台。仅准备安装包，不执行安装。管理员会话。",
            new String[][]{{"contentBase64","string",".app文件原始字节的标准Base64，由本地脚本读取生成"},{"mode","string","INSTALL(默认)或UPGRADE"},{"sha256","string","可选，上传前期待的SHA-256摘要"}},new String[]{"contentBase64"});
        add(list,"install","app_install",false,false,"安装已上传的可信用户应用包。执行前重读摘要，默认完成后启动应用，可设startAfter=false。安装后回读版本、构建号和运行状态。包名固定appId.app。摘要不符或应用已存在则拒绝；超时不盲重试。管理员会话。",
            new String[][]{{"sha256","string","上传工具返回的待安装包SHA-256"},{"startAfter","boolean","安装成功后启动，默认true"}},new String[]{"sha256"});
        add(list,"upgrade","app_upgrade",false,false,"升级已安装用户应用。待升级包摘要必须匹配，且版本或构建号更高；默认完成后启动，可设startAfter=false；回读目标版本与状态。可能执行升级监听器，需明确选择目标。管理员会话。",
            new String[][]{{"sha256","string","上传工具返回的待升级包SHA-256"},{"startAfter","boolean","升级成功后启动，默认true"}},new String[]{"sha256"});
        return list;
    }
    private static void add(List<McpConfigSeeder.ToolSeed> list,String suffix,String name,boolean read,boolean idempotent,String description,String[][] extra,String[] required) {
        JSONObject properties=new JSONObject(true);
        JSONObject appId=field("string","小写com.awspaas.user.apps.*用户应用ID；不接受多个应用或路径");
        properties.put("appId",appId);
        for(String[] item:extra) {
            JSONObject property=field(item[1],item[2]);
            if("mode".equals(item[0]))property.put("enum",Arrays.asList("INSTALL","UPGRADE"));
            if("contentBase64".equals(item[0]))property.put("maxLength",955736);
            if("description".equals(item[0]))property.put("maxLength",2000);
            properties.put(item[0],property);
        }
        JSONObject input=new JSONObject(true);input.put("type","object");input.put("additionalProperties",false);input.put("properties",properties);
        List<String> keys=new ArrayList<>();keys.add("appId");keys.addAll(Arrays.asList(required));input.put("required",keys);
        JSONObject output=new JSONObject(true);output.put("type","object");
        JSONObject resultFields=new JSONObject(true);resultFields.put("appId",field("string","应用ID"));output.put("properties",resultFields);output.put("required",Collections.singletonList("appId"));
        list.add(new McpConfigSeeder.ToolSeed("app."+suffix,name,90+list.size(),read,idempotent,description,input.toJSONString(),output.toJSONString()));
    }
    private static JSONObject field(String type,String description) {
        JSONObject result=new JSONObject(true);result.put("type",type);result.put("description",description);return result;
    }
}
