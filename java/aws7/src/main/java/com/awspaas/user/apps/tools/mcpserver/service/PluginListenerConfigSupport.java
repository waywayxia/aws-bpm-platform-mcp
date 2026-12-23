package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.*;
import java.util.function.*;

/** Closed, compare-and-set support for the one manifest callback this MCP surface manages. */
final class PluginListenerConfigSupport {
    private PluginListenerConfigSupport() {}

    static void allow(String id,String allowed) {
        if (allowed==null || Arrays.stream(allowed.split(",")).map(String::trim).noneMatch(id::equals))
            throw new McpServiceException("APP_NOT_ALLOWED","监听配置写入要求 mcp.app.allowedIds 明确包含目标应用");
    }

    static String current(String id,JSONObject page) {
        if (!id.equals(page.get("appId")) || !(page.get("pluginListener") instanceof String value))
            throw new McpServiceException("APP_CONFIG_BAD_RESPONSE","应用或监听器字段不匹配");
        return value;
    }

    static Map<String,Object> update(String id,Map<String,Object> args,boolean active,Supplier<JSONObject> read,
                                     Consumer<String> check,Function<JSONObject,JSONObject> save) {
        if (!"UPDATE_APP_PLUGIN_LISTENER".equals(args.get("confirm")))
            throw new McpServiceException("CONFIRMATION_REQUIRED","请确认单应用监听配置变更");
        if (!(args.get("pluginListener") instanceof String desired) || !(args.get("expectedPluginListener") instanceof String expected))
            throw new McpServiceException("INVALID_ARGUMENT","新旧值必须显式提供，空字符串表示未配置");
        validate(id,desired);
        JSONObject before=read.get();
        String old=current(id,before);
        if (!matchesExpected(old,expected)) throw new McpServiceException("CONFIG_CHANGED","监听器已变化，请重新读取");
        validate(id,old);
        if (old.equals(desired)) return Map.of("appId",id,"pluginListener",old,"active",active,
            "verified",true,"changed",false,"status","UNCHANGED");
        if (!desired.isEmpty()) {
            if (!active) throw new McpServiceException("APP_NOT_ACTIVE","应用未启动，无法检查注册类");
            check.accept(desired);
        }
        for (String field:List.of("appName","versionNo","buildNo","tablePrefix","parentAppId","require","categoryVisible","isIconFont","overview","details"))
            if (!before.containsKey(field)) throw new McpServiceException("APP_CONFIG_BAD_RESPONSE","应用配置不完整");
        JSONObject body=writeback(before,desired);
        var snapshot=managedSnapshot(before);
        if (!snapshot.equals(managedSnapshot(read.get()))) throw new McpServiceException("CONFIG_CHANGED","保存前配置发生变化");
        try {
            boolean accepted=AppLifecycleService.acceptedOperation(save.apply(body));
            JSONObject after=read.get();
            String actual=current(id,after);
            snapshot.put("pluginListener",actual);
            boolean preserved=snapshot.equals(managedSnapshot(after));
            boolean verified=accepted && desired.equals(actual) && preserved;
            return Map.of("appId",id,"pluginListener",actual,"previousPluginListener",old,"changed",!old.equals(actual),
                    "active",active,"preservedConfig",preserved,"verified",verified,"restartRequired",active && !old.equals(actual),
                    "status",verified?"CONFIG_SAVED":"OUTCOME_UNKNOWN");
        } catch (RuntimeException failure) {
            throw new McpServiceException("APP_CONFIG_OUTCOME_UNKNOWN","保存结果未知，先回读配置，不自动重试");
        }
    }

    static String validate(String appId,String value) {
        if(value==null || value.length()>255)throw new McpServiceException("INVALID_ARGUMENT","pluginListener最多255字符，可传空字符串清除");
        if(value.isEmpty())return value;
        if(!value.equals(appId+".Plugins"))
            throw new McpServiceException("PLUGIN_CLASS_SCOPE","pluginListener类必须是目标应用根包下的 Plugins");
        return value;
    }

    static boolean matchesExpected(String actual,String expected) {
        return actual!=null && expected!=null && actual.equals(expected);
    }

    /** Retain native configuration fields, remove transient/session fields, and change only pluginListener. */
    static JSONObject writeback(JSONObject source,String pluginListener) {
        JSONObject out=new JSONObject(new LinkedHashMap<>(source));
        for(String key:new String[]{"sid","mobileSid","appList","requireAppSource","icon16url","icon64url","iconurl"})out.remove(key);
        out.put("isByodEdit",false);
        Object parent=out.get("parentAppId");if(parent!=null)out.put("parent_app",String.valueOf(parent));
        for(String key:new String[]{"overview","details"}) {
            Object text=out.get(key);
            out.put(key+"1",Base64.getEncoder().encodeToString(Objects.toString(text,"").getBytes(StandardCharsets.UTF_8)));
        }
        if(Boolean.TRUE.equals(out.getBoolean("isIconFont")))
            out.put("webicon_16",String.valueOf(out.getOrDefault("iconFont",""))+"|"+String.valueOf(out.getOrDefault("iconFontColor","")));
        out.put("pluginListener",pluginListener);
        return out;
    }

    static Map<String,Object> managedSnapshot(JSONObject data) {
        Map<String,Object> result=new LinkedHashMap<>();
        for(String key:new String[]{"appId","appName","versionNo","buildNo","tablePrefix","parentAppId","categoryVisible","require","pluginListener","isIconFont","iconFont","iconFontColor","overview","details","startListener","stopListener","installListener","upgradeListener","uninstallListener","mobileVisible","reloadable"})
            if(data.containsKey(key))result.put(key,data.get(key));
        return result;
    }
}
