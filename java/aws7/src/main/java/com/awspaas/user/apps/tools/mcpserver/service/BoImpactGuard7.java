package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.server.UserContext;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.model.ModelSnapshot;
import java.util.*;

/** Same-application design evidence only. Never persist designer bodies or runtime counts. */
final class BoImpactGuard7 {
    private BoImpactGuard7() {}

    static boolean applies(String type, String operation, Object request, ModelSnapshot base) {
        return "BO".equalsIgnoreCase(type) && "UPDATE".equals(operation) && base != null
                && request instanceof Map<?,?> fields && !fields.containsKey("indexes")
                && !BoViewService.isView(request,base);
    }

    static JSONObject capture(UserContext user, ModelSnapshot base) {
        JSONObject scan = ModelImpact7.guardScan(user,base);
        JSONObject coverage = scan.getJSONObject("coverage");
        if (!Boolean.TRUE.equals(coverage.get("scanFinished")))
            throw new McpServiceException("BO_IMPACT_INCOMPLETE","关联模型未完整读取，请先用 model.impact 检查 coverage.gaps");
        JSONObject result = new JSONObject(true);
        for (String group : List.of("forms","processes","windows")) {
            String id = switch(group) {case "forms" -> "formDefId"; case "processes" -> "processDefId"; default -> "dwViewId";};
            JSONObject hashes = new JSONObject(true);
            for (Object raw : scan.getJSONArray(group)) {
                JSONObject entry = (JSONObject) raw;
                String key=entry.getString(id), hash=entry.getString("designHash");
                if (key==null || key.isBlank() || hash==null || hashes.put(key,hash)!=null)
                    throw new McpServiceException("BO_IMPACT_INCOMPLETE","关联模型标识或摘要不可用");
            }
            result.put(group,hashes);
        }
        return result;
    }

    static Map<String,Object> summary(JSONObject state) {
        Map<String,Object> counts = new LinkedHashMap<>();
        for (String key : state.keySet()) counts.put(key,state.getJSONObject(key).size());
        return counts;
    }

    static void requireSame(JSONObject previous, JSONObject current) {
        if (previous==null || !previous.equals(current))
            throw new McpServiceException("STALE_BASELINE","关联模型变化或旧计划缺少影响基线，请复查后重新规划");
    }

    static void compare(JSONObject previous, JSONObject current, List<String> errors) {
        for(String group:List.of("forms","processes","windows")) {
            JSONObject a=previous.getJSONObject(group), b=current.getJSONObject(group);
            Set<String> keys=new TreeSet<>(a.keySet());keys.addAll(b.keySet());
            for (String key:keys) if(!Objects.equals(a.get(key),b.get(key))) {
                if(errors.size()>=16) {errors.add("BO_RELATED_DRIFT_TRUNCATED");return;}
                errors.add("BO_RELATED_DRIFT: "+group+"/"+key+" "+(!a.containsKey(key)?"ADDED":!b.containsKey(key)?"REMOVED":"CHANGED"));
            }
        }
    }
}
