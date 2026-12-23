package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.bpms.util.DBSql;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.*;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import java.sql.*;
import java.util.*;

/** AWS7 实体 BO 增量索引。数据库只做重复检查，写入只走设计器。 */
final class BoIndexes7 {
    private static final Set<String> SYSTEM = Set.of("ID","BINDID","CREATEDATE","CREATEUSER","UPDATEDATE","UPDATEUSER","ORGNO","ORDERINDEX","ISEND","PROCESSDEFID");
    private static McpServiceException invalid(String reason) {
        return new McpServiceException("INVALID_ARGUMENT", "BO 索引：" + reason);
    }
    static void authorize(UserContext user, JSONObject target) {
        if (!SDK.getPermAPI().isSystemAdministrator(user.getUID()) || !ApplyPolicy.isAppAllowed(target.getString("appId")))
            throw new McpServiceException("FORBIDDEN", "BO 索引限管理员及允许建模的应用");
    }
    static JSONObject target(JSONObject spec, JSONObject base) {
        if (base != null && (!spec.keySet().equals(Set.of("indexes")) || !"TABLE".equals(base.getString("entityType"))))
            throw invalid("UPDATE 仅支持实体表且只传 indexes，字段变更请分步");
        if (base == null && (!(spec.get("fields") instanceof List<?> f) || f.isEmpty() || spec.containsKey("items")
                || !"TABLE".equals(spec.getOrDefault("entityType","TABLE")) || BoViewService.isView(spec,null)))
            throw invalid("CREATE 需传实体表 fields");
        if (base==null) {
            Set<String> names=new HashSet<>();
            for (Object entry : spec.getJSONArray("fields")) {
                if (!(entry instanceof JSONObject field) || !(field.get("name") instanceof String name)
                        || !name.matches("[A-Za-z][A-Za-z0-9_]*") || !names.add(name.toUpperCase(Locale.ROOT))
                        || SYSTEM.contains(name.toUpperCase(Locale.ROOT))) throw invalid("建表字段不合法或重复");
            }
        }
        JSONObject out = base == null ? ModelInputExpander.expandBo(spec,null).model() : JSON.parseObject(base.toJSONString());
        if (base==null) for (Object item : out.getJSONArray("items")) ((JSONObject)item).put("persistenceType","ENTITY");
        JSONArray indexes = out.getJSONArray("indexes");
        if (indexes == null) { indexes = new JSONArray(); out.put("indexes",indexes); }
        indexes.addAll(missing(spec,out));
        return out;
    }
    static List<JSONObject> missing(JSONObject spec, JSONObject current) {
        if (!(spec.get("indexes") instanceof List<?> list) || list.isEmpty() || list.size()>8) throw invalid("每次 1~8 条");
        Map<String,JSONObject> fields = new HashMap<>();
        for (JSONObject f : current.getJSONArray("items").toJavaList(JSONObject.class)) fields.put(f.getString("name"),f);
        List<JSONObject> known = current.getJSONArray("indexes").toJavaList(JSONObject.class);
        List<JSONObject> pending = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (Object value : list) {
            if (!(value instanceof JSONObject index) || !Set.of("fields","unique","comment").containsAll(index.keySet())
                    || !(index.get("fields") instanceof List<?> names) || names.isEmpty() || names.size()>8
                    || !(index.getOrDefault("unique",false) instanceof Boolean unique)
                    || !(index.getOrDefault("comment","") instanceof String comment) || comment.length()>100
                    || !comment.equals(comment.strip()) || comment.matches("(?s).*[\\p{Cntrl}<>].*")) throw invalid("参数、字段数或备注不合法");
            Set<String> cols = new LinkedHashSet<>();
            for (Object raw : names) {
                if (!(raw instanceof String s) || !s.matches("[A-Za-z][A-Za-z0-9_]*")) throw invalid("列名不合法");
                String name = s.toUpperCase(Locale.ROOT);
                JSONObject field = fields.get(name);
                if (field==null || SYSTEM.contains(name) || !cols.add(name) || field.getBooleanValue("encrypt") || field.getBooleanValue("fileStorage")
                        || !"ENTITY".equals(field.getOrDefault("persistenceType","ENTITY"))
                        || !Set.of("TEXT","NUMBER","DATE","MONEY").contains(field.getString("columnType"))) throw invalid("未知、重复或不支持的列："+name);
            }
            String items = String.join(",",cols), type = unique ? "UNIQUE" : "INDEX";
            if (!seen.add(items)) throw invalid("请求内重复："+items);
            boolean exists = false;
            for (JSONObject old : known) {
                String prior = old.getString("items");
                if (items.equals(prior)) {
                    if (!type.equals(old.getString("type")) || !comment.equals(Objects.toString(old.get("comment"),""))) throw invalid("同列索引类型或备注冲突："+items);
                    exists=true;
                } else if ((unique || "UNIQUE".equals(old.getString("type"))) && prior!=null && !Collections.disjoint(cols,Arrays.asList(prior.split(","))))
                    throw invalid("与唯一索引交叉："+items);
            }
            if (!exists) {
                JSONObject add = new JSONObject(true);
                add.put("items",items); add.put("type",type); add.put("comment",comment);
                pending.add(add); known.add(add);
            }
        }
        return pending;
    }
    static void preflight(JSONObject spec, JSONObject current) {
        String table=current.getString("name");
        if (table==null || !table.matches("BO_[A-Za-z0-9_]+") || !"TABLE".equals(current.getString("entityType"))) throw invalid("仅支持本地实体表");
        for (JSONObject add : missing(spec,current)) {
            if (!"UNIQUE".equals(add.getString("type"))) continue;
            String cols=add.getString("items");
            String where=String.join(" IS NOT NULL AND ",cols.split(","))+" IS NOT NULL";
            String sql="SELECT 1 FROM "+table+" WHERE "+where+" GROUP BY "+cols+" HAVING COUNT(*)>1";
            try (Connection db=DBSql.open(); PreparedStatement ps=db.prepareStatement(sql)) {
                ps.setQueryTimeout(5); ps.setMaxRows(1);
                try (ResultSet rs=ps.executeQuery()) {
                    if (rs.next()) throw new McpServiceException("BO_INDEX_DUPLICATE_DATA","存在重复数据："+cols);
                }
            } catch (SQLException e) { throw new McpServiceException("BO_INDEX_CHECK_FAILED","重复检查失败，未提交索引"); }
        }
    }
    static int save(PlatformCmdClient platform,String sid,String id,JSONObject spec,JSONObject current) {
        preflight(spec,current);
        List<JSONObject> pending=missing(spec,current);
        for (JSONObject add : pending) {
            platform.call(sid,"CONSOLE_M_BO_DESIGN_INDEX_SAVE",Map.of("boDefId",id,"fieldName",add.getString("items"),
                    "indexType",add.getString("type"),"indexComment",add.getString("comment")));
        }
        return pending.size();
    }
    static void verify(JSONObject before,JSONObject after,JSONObject spec) {
        if (after.getJSONArray("indexes").size()!=before.getJSONArray("indexes").size()+missing(spec,before).size()
                || !after.getJSONArray("indexes").containsAll(before.getJSONArray("indexes")) || !missing(spec,after).isEmpty())
            throw new McpServiceException("BO_INDEX_NOT_VERIFIED","新旧索引回读不一致");
    }
}
