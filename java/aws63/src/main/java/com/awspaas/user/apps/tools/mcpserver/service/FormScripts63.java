package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.mozilla.javascript.Parser;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** PC 6.3 only. Edit just the owned block, never parse/rewrite unrelated JavaScript. */
final class FormScripts63 {
    static final String START = "<!-- MCP63:events:v1 ";
    static final String END = "<!-- /MCP63:events -->";
    private static final Pattern BODY = Pattern.compile("(?i)</body\\s*>");
    private static final List<String> FORM = Arrays.asList("formOnload", "formSave", "auditMenuChange");
    private static final List<String> FIELD = Arrays.asList("change", "input", "focus", "blur", "keydown", "click");
    private static final List<String> COLUMN = Arrays.asList("beforeedit", "afteredit", "cellclick", "celleditkeydown");
    private static final List<String> GRID = Arrays.asList("GridReadyEvent", "load", "refresh", "beforeedit", "afteredit",
            "cellclick", "celleditkeydown", "rowselect", "rowsinserted", "rowremoved", "saveafter");
    private FormScripts63() {}
    static void requireDesigner(com.actionsoft.bpms.server.UserContext user) {
        if (!com.actionsoft.sdk.local.SDK.getPermAPI().isSystemAdministrator(user.getUID()))
            throw error("FORBIDDEN", "PC模板脚本变更需要系统管理员会话");
    }

    static final class Targets {
        final Set<String> fields = new LinkedHashSet<>();
        final Map<String,Set<String>> grids = new LinkedHashMap<>();
        static Targets from(JSONObject content) {
            Targets targets = new Targets();
            for (Object item : content.getJSONArray("items")) {
                JSONObject binding = (JSONObject)item;
                BOModel bo = BOCache.getInstance().getModel(binding.getString("boModelId"));
                if (bo == null || bo.isDeleted()) continue;
                Set<String> names = targets.fields;
                if (binding.getBooleanValue("grid")) {
                    String raw = binding.getString("gridSetting");
                    if (raw==null || !raw.trim().startsWith("{")) continue;
                    if (!"grid".equals(JSON.parseObject(raw).getString("renderType"))) continue;
                    String name = bo.getName().toUpperCase(Locale.ROOT);
                    names = new LinkedHashSet<>();
                    if (targets.grids.put(name,names) != null) throw error("AMBIGUOUS_SCRIPT_TARGET", "多个Ajax子表绑定同一BO：" + name);
                }
                for (BOItemModel field : bo.getBoItems()) if (field != null && !field.isDeleted()) names.add(field.getName().toUpperCase(Locale.ROOT));
            }
            return targets;
        }
    }

    static LinkedHashMap<String,JSONObject> readBlock(String html) {
        int start = html.indexOf(START), end = html.indexOf(END);
        if ((start < 0) != (end < 0) || start != html.lastIndexOf(START) || end != html.lastIndexOf(END) || end < start)
            throw conflict();
        LinkedHashMap<String,JSONObject> entries = new LinkedHashMap<>();
        if (start >= 0) {
            int split = html.indexOf(" -->", start);
            if (split < start || split >= end) throw conflict();
            try {
                String metadata = new String(Base64.getDecoder().decode(html.substring(start + START.length(),split)),StandardCharsets.UTF_8);
                JSONArray old = JSON.parseArray(metadata);
                for (Object v : old) {
                    JSONObject entry = (JSONObject)v;
                    if (entries.put(entry.getString("id"), entry) != null) throw conflict();
                }
                if (!block(entries).equals(html.substring(start,end+END.length()))) throw conflict();
            } catch (RuntimeException ex) { throw conflict(); }
        }
        return entries;
    }

    private static JSONArray summary(Map<String,JSONObject> entries) {
        JSONArray result=new JSONArray();
        for (JSONObject entry : entries.values()) {
            JSONObject item=new JSONObject(true);item.putAll(entry);item.remove("code");
            item.put("codeSha256",ModelSnapshotService.checksum(entry.getString("code")));result.add(item);
        }
        return result;
    }

    static JSONArray inspect(String html) { return summary(readBlock(html)); }

    static String patch(String html, JSONObject request, Targets targets, JSONObject spec) {
        if (request.containsKey("scripts") && request.containsKey("scriptPatch")) throw invalid("scripts和scriptPatch互斥");
        LinkedHashMap<String,JSONObject> entries=readBlock(html);
        int start = html.indexOf(START), end = html.indexOf(END);
        if (start < 0) {
            Matcher body = BODY.matcher(html);
            if (!body.find()) throw invalid("PC模板缺少body结束标签");
            start = body.start();
            if (body.find()) throw conflict();
        }
        int stop = end < 0 ? start : end + END.length();
        JSONObject patch;
        if (request.containsKey("scripts")) {
            entries.clear(); patch = new JSONObject();patch.put("upsert",request.get("scripts"));
        } else {
            if (!(request.get("scriptPatch") instanceof JSONObject)) throw invalid("scriptPatch必须为对象");
            patch = request.getJSONObject("scriptPatch");
        }
        checkKeys(patch,"upsert","removeIds");
        Set<String> changed = new LinkedHashSet<>();
        for (Object value : array(patch,"removeIds")) {
            String id = id(value);if (!changed.add(id)) throw invalid("脚本ID重复："+id);
            entries.remove(id);
        }
        for (Object value : array(patch,"upsert")) {
            if (!(value instanceof JSONObject)) throw invalid("脚本必须为对象");
            JSONObject incoming = (JSONObject)value;
            checkKeys(incoming,"id","name","action","code","target");
            String id = id(incoming.get("id"));if (!changed.add(id)) throw invalid("脚本ID重复或同时删除和更新："+id);
            JSONObject entry = entries.get(id);
            if (entry == null) {entry = new JSONObject(true);entry.put("id",id);entries.put(id,entry);}
            if (incoming.containsKey("target") && !incoming.containsKey("action")) throw invalid("更换目标需同时提供action");
            if (incoming.containsKey("action")) {
                entry.remove("target");
                if (incoming.containsKey("target") && !(incoming.get("target") instanceof JSONObject)) throw invalid("target必须是对象");
            }
            entry.putAll(incoming);
        }
        if (entries.size()>100) throw invalid("每个表单最多100条受管脚本");
        for (JSONObject entry : entries.values()) validate(entry,targets,html);
        spec.put("managedScripts",summary(entries));
        return html.substring(0,start) + block(entries) + html.substring(stop);
    }
    private static String id(Object value) {
        if (!(value instanceof String) || !value.toString().matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")) throw invalid("脚本ID需为1至128位字母数字、点、短横线或下划线");
        return value.toString();
    }
    private static JSONArray array(JSONObject object,String key) {
        if (!object.containsKey(key)) return new JSONArray();
        if (!(object.get(key) instanceof JSONArray) || object.getJSONArray(key).size()>100) throw invalid(key+"需要最多100项的数组");
        return object.getJSONArray(key);
    }
    private static void checkKeys(JSONObject object,String... keys) {
        if (!Arrays.asList(keys).containsAll(object.keySet())) throw invalid("不支持的脚本参数，请核对目标类型及定位字段");
    }
    private static String key(JSONObject target,String name) {
        String text = ModelPlanService.text(target.get(name)).toUpperCase(Locale.ROOT);
        if (!text.matches("[A-Z_][A-Z0-9_]{0,127}")) throw invalid(name+"需要有效标识符");
        target.put(name,text);return text;
    }
    private static void validate(JSONObject entry,Targets targets,String html) {
        String action = entry.getString("action");
        if (!(entry.get("code") instanceof String) || action==null) throw invalid("新增脚本必须有action和code");
        String code = entry.getString("code");
        if (code.length()>30000 || code.toLowerCase(Locale.ROOT).contains("</script") || code.contains("MCP63:events") || code.contains("[#"))
            throw invalid("脚本过长或含模板定界符");
        try {
            org.mozilla.javascript.ast.AstRoot root=new Parser().parse("function handler(eventContext){\n"+code+"\n}","script",1);
            if (!root.hasChildren() || root.getFirstChild()!=root.getLastChild()) throw invalid("需要单个函数体");
        }
        catch (RuntimeException ex) { throw error("FORM_SCRIPT_SYNTAX","请检查6.3浏览器脚本语法："+entry.getString("id")); }
        JSONObject t = entry.getJSONObject("target");
        if (t==null) {t=new JSONObject(true);t.put("type","FORM");entry.put("target",t);}
        String type=t.getString("type");boolean ok;
        if ("FORM".equals(type)) {
            checkKeys(t,"type");
            // Use a short wire name so the 6.3 request parser preserves the following code property.
            if ("load".equals(action)) {action="formOnload";entry.put("action",action);}
            ok=FORM.contains(action);
        }
        else if ("FIELD".equals(type)) {
            checkKeys(t,"type","fieldName");String field=key(t,"fieldName");String slot="[#"+field+"]";
            if (!targets.fields.contains(field) || !html.contains(slot) || html.indexOf(slot)!=html.lastIndexOf(slot)) throw missing(field);
            ok=FIELD.contains(action);
        } else if ("GRID".equals(type)||"GRID_FIELD".equals(type)) {
            String name=key(t,"boName");Set<String> fields=targets.grids.get(name);
            if (fields==null)throw missing(name);
            if ("GRID".equals(type)) {checkKeys(t,"type","boName");ok=GRID.contains(action);}
            else {checkKeys(t,"type","boName","fieldName");String field=key(t,"fieldName");if(!fields.contains(field))throw missing(field);ok=COLUMN.contains(action);}
        } else throw invalid("target.type只支持FORM、FIELD、GRID、GRID_FIELD");
        if (!ok) throw error("UNSUPPORTED_FORM_EVENT","6.3GA不支持该目标事件："+type+"/"+action);
    }
    private static String block(Map<String,JSONObject> entries) {
        if(entries.isEmpty())return "";
        // Canonical metadata keeps plans deterministic across Fastjson store/read cycles.
        List<Object> metadata = new ArrayList<>();
        StringBuilder js = new StringBuilder("(function(w,$){\n'use strict';\n");
        Map<String,List<String>> hooks = new LinkedHashMap<>();int n=0;
        for (JSONObject entry : entries.values()) {
            JSONObject t=entry.getJSONObject("target");Map<String,Object> item=new TreeMap<>(entry);item.put("target",new TreeMap<>(t));metadata.add(item);
            String type=t.getString("type"),act=entry.getString("action"),bo=t.getString("boName"),field=t.getString("fieldName");
            String fn="h"+(n++);
            js.append("function ").append(fn).append("(eventContext){\n").append(entry.getString("code")).append("\n}\n");
            if ("FIELD".equals(type)) {
                String selector="#"+field+",[name=\""+field+"\"]";
                js.append("$(document).on('").append(act).append(".mcp63','").append(selector).append("',function(e){return ").append(fn)
                  .append(".call(this,{event:e,fieldName:'").append(field).append("',value:ui('").append(field).append("')});});\n");
            } else {
                String hook=bo==null?act:bo+"_"+act;
                hooks.computeIfAbsent(hook,k->new ArrayList<>()).add(field==null?fn:"(c.fieldName==='"+field+"'?"+fn+":null)");
            }
        }
        for(Map.Entry<String,List<String>> group:hooks.entrySet()) {
            String hook=group.getKey();int pos=hook.lastIndexOf('_');String act=hook.substring(pos+1),bo=pos<0?"":hook.substring(0,pos);
            js.append("(function(prev){w['").append(hook).append("']=function(){var a=arguments,c={args:a,action:'").append(act).append("',boName:'").append(bo).append("'},r;\n");
            if ("formSave".equals(act)) js.append("c.isTransact=a[0];\n");
            if ("auditMenuChange".equals(act)) js.append("c.commentObj=a[0];\n");
            if ("beforeedit".equals(act)) js.append("c.row=a[0].rowData;c.fieldName=a[2];c.uiSetting=a[3];\n");
            if ("rowsinserted".equals(act)) js.append("c.rowIndex=a[0];c.row=a[1];\n");
            if ("rowremoved".equals(act)) js.append("c.ids=a[0];\n");
            if (COLUMN.contains(act)&&!"beforeedit".equals(act)) {
                js.append("c.rowIndex=a[0];c.colIndex=a[1];");
                if ("afteredit".equals(act)) js.append("var opt=AWSGrid.getGrid(c.boName).awsGrid('option');c.column=opt.colModel[c.colIndex];c.row=(a[3]||[])[c.rowIndex];");
                else js.append("c.column=a[2];c.row=").append("cellclick".equals(act)?"a[4]":"(a[4]||[])[c.rowIndex]").append(";");
                js.append("c.fieldName=c.column&&c.column.dataIndx;\n");
            }
            js.append("try{if(typeof prev==='function'){r=prev.apply(this,a);if(r===false)return false;}\n")
              .append("var f=[").append(String.join(",",group.getValue())).append("];for(var i=0;i<f.length;i++){if(!f[i])continue;var v=f[i].call(this,c);if(v===false)return false;if(v!==undefined)r=v;}\n");
            if ("formSave".equals(act)) js.append("if(r&&typeof r.then==='function')return false;\n");
            js.append("return r;}catch(e){if(w.console)console.error('MCP63 hook failed: ").append(hook).append("');return false;}};})(w['").append(hook).append("']);\n");
        }
        String code=js.append("})(window,jQuery);").toString();
        String data=Base64.getEncoder().encodeToString(JSON.toJSONString(metadata).getBytes(StandardCharsets.UTF_8));
        return START+data+" -->\n<script type=\"text/javascript\">\n"+code+"\n</script>\n"+END;
    }
    private static McpServiceException missing(String name){return error("SCRIPT_TARGET_NOT_FOUND","模板或Ajax子表绑定中没有唯一目标："+name);}
    private static McpServiceException invalid(String message){return error("INVALID_ARGUMENT",message);}
    private static McpServiceException conflict(){return error("FORM_SCRIPT_CONFLICT","受管区被手改或标记损坏，请先核对模板源文件");}
    private static McpServiceException error(String code,String message){return new McpServiceException(code,message);}
}
