package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;

/** Optional developer-team association for one new app. Never replace a team's permission map. */
final class DeveloperTeam7 {
    private DeveloperTeam7() {}

    static String requested(Map<String,Object> args) {
        if (!args.containsKey("developerTeamId")) return null;
        if (!(args.get("developerTeamId") instanceof String id) || !id.matches("[A-Za-z0-9_.-]{1,64}"))
            throw new McpServiceException("INVALID_ARGUMENT","developerTeamId 只接受单个开发小组 ID");
        return id;
    }

    static Map<String,String> permissions(JSONArray teams,String id) {
        JSONObject selected=null;
        if (teams!=null) for (Object item:teams) {
            if (!(item instanceof JSONObject team) || !id.equals(team.get("id"))) continue;
            if (selected!=null) throw new McpServiceException("TEAM_AMBIGUOUS","开发小组 ID 重复");
            selected=team;
        }
        if (selected==null || !Boolean.TRUE.equals(selected.get("valid")))
            throw new McpServiceException("TEAM_UNAVAILABLE","请指定当前管理员所属的有效开发小组");
        if (!(selected.get("appsPermissions") instanceof Map<?,?> entries))
            throw new McpServiceException("TEAM_READ_FAILED","开发小组应用权限无法核对");
        Map<String,String> out=new HashMap<>();
        for (var e:entries.entrySet()) {
            if (!(e.getKey() instanceof String key) || !(e.getValue() instanceof String value))
                throw new McpServiceException("TEAM_READ_FAILED","开发小组权限格式异常");
            out.put(key,value);
        }
        return out;
    }

    static Map<String,String> read(PlatformCmdClient client,String sid,String team) {
        return permissions(client.call(sid,"CONSOLE_ADMIN_AMC_GET_DEV_TEAM_BY_UID",Map.of()).getJSONArray("teams"),team);
    }

    static boolean othersUnchanged(Map<String,String> before,Map<String,String> after,String app) {
        var a=new HashMap<>(before);var b=new HashMap<>(after);
        a.remove(app);b.remove(app);
        return a.equals(b);
    }

    static Map<String,Object> finish(PlatformCmdClient client,String sid,String team,Map<String,String> before,
                                     Map<String,Object> result) {
        if (team==null) return result;
        String app=(String)result.get("appId");
        return associate(team,before,result,
                () -> read(client,sid,team),
                () -> client.callEnvelope(sid,"CONSOLE_ADMIN_AMC_DEV_TEAM_ADD_APP",Map.of("teamId",team,"newIncrAppList",app)),
                () -> client.callArray(sid,"CONSOLE_M_GET_APPLIST",Map.of()).stream()
                        .anyMatch(x -> x instanceof JSONObject entry && app.equals(entry.get("id"))));
    }

    static Map<String,Object> associate(String team,Map<String,String> before,Map<String,Object> result,
                                        java.util.function.Supplier<Map<String,String>> read,
                                        Runnable append,java.util.function.BooleanSupplier listed) {
        String app=(String)result.get("appId");
        boolean created=Boolean.TRUE.equals(result.get("created"));
        result.put("developerTeamId",team);
        result.put("teamWriteAttempted",false);
        if (!Boolean.TRUE.equals(result.get("verified"))) return result;
        try {
            var current=read.get();
            if (!othersUnchanged(before,current,app)) {
                result.put("otherPermissionsUnchanged",false);
                return partial(result,"TEAM_CHANGED");
            }
            if (!current.containsKey(app) && created && !before.containsKey(app)) {
                result.put("teamWriteAttempted",true);
                try {
                    append.run();
                } catch (McpServiceException e) {
                    // The write may have committed even if the response was lost. Only read back.
                    result.put("teamResponseUnconfirmed",true);
                }
                current=read.get();
            }
            boolean unchanged=othersUnchanged(before,current,app);
            String permission=current.getOrDefault(app,"");
            result.put("otherPermissionsUnchanged",unchanged);
            result.put("developerTeamAssigned",!permission.isBlank());
            result.put("developerTeamPermission",permission);
            if (!unchanged || (before.containsKey(app) && !permission.equals(before.get(app))))
                return partial(result,"TEAM_CHANGED");
            boolean visible=listed.getAsBoolean();
            result.put("modelingVisible",visible);
            if (permission.isBlank()) return partial(result,created?"TEAM_ASSIGNMENT_UNVERIFIED":"EXISTING_APP_NOT_ASSIGNED");
            if (!visible) return partial(result,"MODELING_NOT_VISIBLE");
            return result;
        } catch (RuntimeException e) {
            return partial(result,"TEAM_READ_FAILED");
        }
    }

    private static Map<String,Object> partial(Map<String,Object> result,String code) {
        result.put("status","PARTIAL");result.put("verified",false);result.put("errorCode",code);
        result.put("nextStep","应用已存在。核对开发小组权限和业务建模可见性，不自动重建、授权或删除应用");
        return result;
    }
}
