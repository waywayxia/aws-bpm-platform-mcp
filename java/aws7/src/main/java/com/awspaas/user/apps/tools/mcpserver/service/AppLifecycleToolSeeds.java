package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** Explicit small schemas; no unsupported pattern keyword or raw cmd/URL input. */
final class AppLifecycleToolSeeds {
    static List<McpConfigSeeder.ToolSeed> seeds() {
        List<McpConfigSeeder.ToolSeed> tools=new ArrayList<>();
        add(tools,"app.get","app_get",true,true,"读取7平台用户应用安装状态、版本、构建号与启动时间。需要管理员会话。",new String[][]{},new String[]{});
        add(tools,"app.create","app_create",false,true,"新建标准Web用户应用。最少appId/name，版本默认1.0.1；同ID同名称同版本复用。可选 developerTeamId 仅为新应用追加当前管理员所在开发小组，已存在应用只核对。",
                new String[][]{{"name","string","应用名称"},{"version","string","主版本.次版本.构建号，默认1.0.1"},{"description","string","可选简介，默认空"},{"developerTeamId","string","可选，单个有效开发小组 ID，省略不分配"}},new String[]{"name"});
        add(tools,"app.restart","app_restart",false,false,"只重启一个已运行用户应用，回读启动时间；不重启JVM，拒绝MCP自身和父应用。结果未知先查询状态，不自动重试。管理员会话。",new String[][]{},new String[]{});
        add(tools,"app.distribute","app_distribute",false,false,"7原生后台打包并有限查询进度，下载校验清单/摘要后才确认。分发增加构建号；默认不含应用数据/AC数据/增量模型。不推送其他环境。管理员会话。",new String[][]{},new String[]{});
        add(tools,"app.package.upload","app_upload_package",false,false,"上传可信.app到7平台原生待处理区并核对摘要，不执行安装。mode默认INSTALL，可选UPGRADE；直接上传最多700KiB，较大包用控制台。管理员会话。",
                new String[][]{{"contentBase64","string","原始.app字节的标准Base64，用本地文件脚本准备"},{"mode","string","INSTALL或UPGRADE，默认INSTALL"},{"sha256","string","可选：期待的包SHA-256"}},new String[]{"contentBase64"});
        add(tools,"app.install","app_install",false,false,"安装同节点已上传的可信用户应用包，执行前核对SHA-256，完成后核对清单版本/构建号。默认startAfter=true，结果未知不自动重试。管理员会话。",
                new String[][]{{"sha256","string","上传返回的待处理包SHA-256"},{"startAfter","boolean","默认true；false表示不自动启动，不保证停止已有运行状态"}},new String[]{"sha256"});
        add(tools,"app.upgrade","app_upgrade",false,false,"升级已安装用户应用；包摘要匹配且版本/构建号必须更高。默认完成后启动，回读实际版本和状态，可能执行升级监听器。管理员会话。",
                new String[][]{{"sha256","string","上传返回的待处理包SHA-256"},{"startAfter","boolean","默认true，false表示不自动启动"}},new String[]{"sha256"});
        add(tools,"app.plugin_listener.get","app_plugin_listener_get",true,true,"只读当前用户应用manifest的pluginListener值，不返回其他配置或会话信息。需要系统管理员会话。",new String[][]{},new String[]{});
        add(tools,"app.plugin_listener.set","app_plugin_listener_set",false,false,"管理员核对旧值后保存白名单应用的 appId.Plugins 或清空。不会自动重启。",new String[][]{{"pluginListener","string","仅允许 appId.Plugins；空字符串清除"},{"expectedPluginListener","string","当前读取到的旧值，用于并发变更保护；空值表示当前未配置"},{"confirm","string","必须为UPDATE_APP_PLUGIN_LISTENER"}},new String[]{"pluginListener","expectedPluginListener","confirm"});
        return tools;
    }
    private static void add(List<McpConfigSeeder.ToolSeed> tools,String action,String tool,boolean read,boolean idempotent,String desc,String[][] extra,String[] required) {
        JSONObject input=new JSONObject(true);input.put("type","object");input.put("additionalProperties",false);
        JSONObject properties=new JSONObject(true);properties.put("appId",field("string","小写com.awspaas.user.apps.*用户应用ID，不接受路径或多个ID"));
        for(String[] item:extra){JSONObject property=field(item[1],item[2]);
            switch(item[0]){case "developerTeamId"->{property.put("minLength",1);property.put("maxLength",64);}case "mode"->property.put("enum",List.of("INSTALL","UPGRADE"));case "contentBase64"->property.put("maxLength",955736);case "pluginListener","expectedPluginListener"->property.put("maxLength",255);case "confirm"->property.put("enum",List.of("UPDATE_APP_PLUGIN_LISTENER"));case "sha256"->{property.put("minLength",64);property.put("maxLength",64);}case "description"->property.put("maxLength",2000);case "name"->{property.put("minLength",1);property.put("maxLength",100);}default->{}}
            properties.put(item[0],property);
        }
        List<String> keys=new ArrayList<>();keys.add("appId");keys.addAll(Arrays.asList(required));input.put("properties",properties);input.put("required",keys);
        JSONObject output=new JSONObject(true);output.put("type","object");output.put("properties",Map.of("appId",field("string","应用ID")));output.put("required",List.of("appId"));
        if (action.startsWith("app.plugin_listener.")) {
            JSONObject out=new JSONObject(true);for(String key:List.of("appId","pluginListener","contextPluginListener","previousPluginListener","status"))out.put(key,Map.of("type","string"));
            for(String key:List.of("active","changed","verified","restartRequired","preservedConfig"))out.put(key,Map.of("type","boolean"));output.put("properties",out);
        }
        if ("app.create".equals(action)) {
            JSONObject out=new JSONObject(true);
            for(String key:List.of("appId","status","errorCode","developerTeamId","developerTeamPermission"))out.put(key,Map.of("type","string"));
            for(String key:List.of("created","verified","teamWriteAttempted","developerTeamAssigned","otherPermissionsUnchanged","teamResponseUnconfirmed"))out.put(key,Map.of("type","boolean"));
            out.put("modelingVisible",field("boolean","当前管理员在建模应用列表中可见。空应用尚无模型时，左侧模型树可能不显示"));
            output.put("properties",out);
        }
        tools.add(new McpConfigSeeder.ToolSeed(action,tool,90+tools.size(),read,idempotent,desc,input.toJSONString(),output.toJSONString()));
    }
    private static JSONObject field(String type,String desc){JSONObject value=new JSONObject(true);value.put("type",type);value.put("description",desc);return value;}
}
