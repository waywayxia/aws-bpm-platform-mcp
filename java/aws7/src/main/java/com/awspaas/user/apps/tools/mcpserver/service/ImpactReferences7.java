package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import java.util.regex.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ProcessGraph7.*;

/** Match typed BO references exactly. Textual occurrences are review leads, never proven dependencies. */
final class ImpactReferences7 {
    final String bo,field,boId;
    final boolean whole;
    private final Pattern boToken,fieldToken;

    ImpactReferences7(String name,String id,String column) {
        bo=name;boId=id;field=column;whole=column.isEmpty();
        boToken=token(bo);fieldToken=whole?boToken:token(column);
    }
    private static Pattern token(String name) {
        return Pattern.compile("(?<![A-Za-z0-9_])"+Pattern.quote(name)+"(?![A-Za-z0-9_])",Pattern.CASE_INSENSITIVE);
    }
    // The designer's simple SELECT pattern also accepts aliases. They do not prove column identity.
    static boolean directProjection(String sql) {
        return sql.matches("(?is)SELECT\\s+[a-z0-9_]+(?:\\s*,\\s*[a-z0-9_]+)*\\s+FROM\\s+.*");
    }
    boolean mentions(String text) {return text!=null && fieldToken.matcher(text).find();}
    boolean mentionsBo(String text) {return text!=null && boToken.matcher(text).find();}
    boolean matches(String table,String name) {
        return bo.equalsIgnoreCase(table) && (whole || field.equalsIgnoreCase(name));
    }
    boolean qualified(String path,String fallback) {
        String[] parts=path.split("\\.",-1);
        return parts.length==1 ? matches(fallback,path) : parts.length==2 && matches(parts[0],parts[1]);
    }
    static JSONObject item(String kind,Object... pairs) {
        JSONObject o=new JSONObject(true);o.put("kind",kind);
        for(int i=0;i<pairs.length;i+=2) if(pairs[i+1]!=null) o.put((String)pairs[i],pairs[i+1]);
        return o;
    }
    void constraints(JSONObject model,JSONArray refs,JSONArray review) {
        String owner=text(model,"name");
        for (Object value:array(model,"relations")) {
            JSONObject relation=(JSONObject)value;
            for (String side:Arrays.asList("primary","foreign")) {
                String table=text(relation,side+"Table"), key=text(relation,side+"Key");
                if (!table.equalsIgnoreCase(bo) && !table.equals(boId)) continue;
                JSONObject entry=item("RELATION","owner",owner,"name",relation.get("name"),"side",side);
                if (whole || field.equalsIgnoreCase(key)) refs.add(entry);
                else if (mentions(key)) review.add(entry);
            }
        }
        if (bo.equalsIgnoreCase(owner)) for (Object value:array(model,"indexes")) {
            JSONObject index=(JSONObject)value;
            if (whole || mentions(text(index,"items"))) review.add(item("INDEX","boName",owner,"name",index.get("name")));
        }
    }
    static boolean binds(JSONObject model,String boId) {
        for (Object x:array(model,"items")) if (boId.equals(((JSONObject)x).get("boModelId"))) return true;
        return false;
    }
    JSONObject form(JSONObject model,JSONObject fc) {
        JSONArray refs=new JSONArray(),leads=new JSONArray();
        String binding="";
        for (Object raw:array(model,"tables")) {
            JSONObject table=(JSONObject)raw;
            String owner=text(table,"boName");boolean grid=table.getBooleanValue("grid");
            boolean bound=boId.equals(table.get("boDefId"));
            if (bound) binding=grid?"grid":"main";
            for(Object value:array(table,"fields")) {
                JSONObject col=(JSONObject)value;String name=text(col,"name"),control=owner+"."+name;
                if (bound && matches(owner,name)) {
                    JSONObject f=pick(col,"name","label","componentId","display","readonly","required");
                    f.put("kind","FIELD_BINDING");f.put("grid",grid);f.put("itemId",table.get("itemId"));refs.add(f);
                }
                JSONObject source=col.getJSONObject("source");if (source==null) continue;
                if (bound && matches(owner,name) && "KEYDICT".equals(source.get("type")))
                    refs.add(item("KEY_DICTIONARY","control",control,"key",source.get("keydict"),"appId",source.get("dictAppId")));
                if (source.getBooleanValue("sqlReview")) leads.add(item("DICTIONARY_SQL_TEXT","control",control,"file",source.get("file")));
                String origin=text(source,"sourceBo");
                for(Object entry:array(source,"columns")) {
                    JSONObject mapping=(JSONObject)entry;
                    String output=text(mapping,"name"),dst=text(mapping,"targetName");
                    String originTable=mapping.containsKey("sourceBo")?text(mapping,"sourceBo"):origin;
                    String src=mapping.containsKey("sourceField")?text(mapping,"sourceField"):output;
                    if (!src.isBlank() && matches(originTable,src)) refs.add(item("DICTIONARY_SOURCE","control",control,
                            "file",source.get("file"),"column",src,"output",output,"target",dst,"searchable",mapping.get("filter")));
                    if (bound && !dst.isBlank() && matches(owner,dst)) refs.add(item("DICTIONARY_TARGET","control",control,
                            "file",source.get("file"),"sourceBo",originTable,"source",src,"output",output,"target",dst));
                }
            }
        }
        for (Object raw:array(model,"rules")) {
            JSONObject rule=(JSONObject)raw;
            Set<String> sources=new TreeSet<>(),dest=new TreeSet<>();
            for (Object dep:array(rule,"dependencies")) sources.add(String.valueOf(dep));
            for (Object cond:array(rule,"conditions")) sources.add(text((JSONObject)cond,"field"));
            for (Object effect:array(rule,"effects")) for(Object target:array((JSONObject)effect,"targets")) dest.add(String.valueOf(target));
            for(String src:sources) if (qualified(src,"")) refs.add(item("RULE_INPUT","source",src,"rule",rule.get("type"),"targets",new ArrayList<>(dest)));
            for(String target:dest) if (qualified(target,"")) refs.add(item("RULE_TARGET","target",target,"rule",rule.get("type"),"sources",new ArrayList<>(sources)));
        }
        for(Object raw:array(model,"bindings")) {
            JSONObject hook=(JSONObject)raw;
            if (boId.equals(hook.get("boDefId")) && (whole || qualified(text(hook,"target"),"")))
                refs.add(item("SCRIPT_TARGET","eventId",hook.get("eventId"),"action",hook.get("actionId"),"target",hook.get("target")));
        }
        JSONObject event=fc.getJSONObject("event");
        if(event!=null) for(Object raw:array(event,"data")) if(raw instanceof JSONObject script) {
            String body=text(script,"code");
            if ((!binding.isEmpty() || mentionsBo(body)) && (whole || mentions(body)))
                leads.add(item("SCRIPT_TEXT","eventId",script.get("id")));
        }
        for(String key:List.of("rules","securityJsCode","formCustomDataSource")) {
            String raw=text(fc,key);
            if (!raw.isEmpty() && (!binding.isEmpty() || mentionsBo(raw)) && (whole || mentions(raw)))
                leads.add(item("CONFIG_TEXT","property",key));
        }
        if (binding.isEmpty() && refs.isEmpty() && leads.isEmpty()) return null;
        JSONObject out=pick(model,"formDefId","title","checksum");
        out.put("binding",binding.isEmpty()?(refs.isEmpty()?"reviewOnly":"indirect"):binding);
        out.put("references",refs);out.put("review",leads);return out;
    }
    JSONObject window(String id,JSONObject view) {
        String source=text(view,"dataSource");if (!source.equalsIgnoreCase("bo:"+bo)) return null;
        JSONArray refs=new JSONArray();
        for (String key:Arrays.asList("columns","filters")) for(Object raw:array(view,key)) {
            JSONObject col=(JSONObject)raw;String name=text(col,"field");
            if (!qualified(name,bo)) continue;
            JSONObject ref=pick(col,"field","label","visible","sort","component","operator");
            ref.put("kind","columns".equals(key)?"DW_COLUMN":"DW_FILTER");refs.add(ref);
        }
        JSONObject result=pick(view,"title","windowTitle","viewType","processGroupId","scopeChecksum");
        result.put("dwViewId",id);result.put("references",refs);return result;
    }
}
