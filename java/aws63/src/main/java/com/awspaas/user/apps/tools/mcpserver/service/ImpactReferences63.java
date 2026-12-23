package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import java.util.regex.*;
import static com.awspaas.user.apps.tools.mcpserver.service.ProcessGraph63.*;

/** Match typed BO references exactly. Textual occurrences are review leads, never proven dependencies. */
final class ImpactReferences63 {
    private static final Pattern SCRIPT=Pattern.compile("(?is)<!--.*?-->|<script\\b[^>]*>(.*?)</script\\s*>");
    final String bo,field,boId;
    final boolean whole;
    private final Pattern boToken,fieldToken;

    ImpactReferences63(String name,String id,String column) {
        bo=name;boId=id;field=column;whole=column.isEmpty();
        boToken=token(bo);fieldToken=whole?boToken:token(column);
    }
    private static Pattern token(String name) {
        return Pattern.compile("(?<![A-Za-z0-9_])"+Pattern.quote(name)+"(?![A-Za-z0-9_])",Pattern.CASE_INSENSITIVE);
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
    JSONObject form(JSONObject model,String html) {
        JSONArray refs=new JSONArray(),leads=new JSONArray();boolean bound=false,main=false;
        String mainName="";
        for(Object raw:array(model,"tables")) {
            JSONObject table=(JSONObject)raw;String name=text(table,"boName");boolean grid=table.getBooleanValue("grid");
            if (!grid) mainName=name;
            if (boId.equals(table.get("boDefId"))) {
                bound=true;main|=!grid;
                for (Object o:array(table,"fields")) {
                    JSONObject f=(JSONObject)o;
                    if (matches(name,text(f,"name")) && !whole)
                        refs.add(item("FIELD_BINDING","itemId",table.get("itemId"),"grid",grid,"componentId",f.get("componentId")));
                }
            }
            for(Object o:array(table,"fields")) component(name,(JSONObject)o,refs);
        }
        if (bound) {
            for(Object raw:array(model,"layout")) {
                JSONObject slot=(JSONObject)raw;
                if (main && "field".equals(slot.get("kind")) && (whole || field.equalsIgnoreCase(text(slot,"slot"))))
                    refs.add(item("LAYOUT","position",pick(slot,"slot","table","row","column","group")));
                if (main && "unknown".equals(slot.get("kind")) && field.equalsIgnoreCase(text(slot,"slot")))
                    leads.add(item("UNRESOLVED_SLOT","slot",slot.get("slot")));
                if ("grid".equals(slot.get("kind")) && bo.equalsIgnoreCase(text(slot,"boName")))
                    refs.add(item("GRID_BINDING","slot",slot.get("slot")));
            }
            for(Object raw:array(model,"rules")) rule((JSONObject)raw,refs);
            JSONObject scripts=model.getJSONObject("scripts");
            for (Object raw:array(scripts,"clearRules")) {
                JSONObject rule=(JSONObject)raw;
                for (String key:Arrays.asList("thenClear","elseClear")) for(Object target:array(rule,key)) {
                    if (matches(mainName,text(rule,"field")) || matches(mainName,String.valueOf(target)))
                        refs.add(item("CLEAR_RULE","source",rule.get("field"),"target",target,"branch",key));
                }
            }
            for(Object raw:array(scripts,"managed")) {
                JSONObject hook=(JSONObject)raw,t=hook.getJSONObject("target");
                String name="FIELD".equals(t.get("type"))?mainName:text(t,"boName");
                if (matches(name,text(t,"fieldName")))
                    refs.add(item("SCRIPT_TARGET","hookId",hook.get("id"),"action",hook.get("action"),"targetType",t.get("type")));
            }
        }
        scriptHints(html,bound,leads);
        if (!bound && refs.isEmpty() && leads.isEmpty()) return null;
        JSONObject out=pick(model,"formDefId","title","checksum","templateChecksum");
        out.put("binding",main?"main":bound?"grid":refs.isEmpty()?"reviewOnly":"indirect");out.put("references",refs);out.put("review",leads);
        return out;
    }

    private void component(String owner,JSONObject column,JSONArray refs) {
        JSONObject config=column.getJSONObject("component");if(config==null) return;
        String trigger=owner+"."+text(column,"name"),source=text(config,"sourceBo");
        if (matches(owner,text(config,"parentField")) && !text(config,"parentField").isEmpty())
            refs.add(item("CASCADE_PARENT","control",trigger));
        if ("localJDBC".equals(config.get("dataType"))) {
            JSONObject map=config.getJSONObject("mapping");
            for(String role:Arrays.asList("source","display","sourceParentField")) {
                String key=text("source".equals(role)?map:config,role);
                if(!key.isEmpty() && matches(source,key)) refs.add(item("CHOICE_SOURCE","control",trigger,"role",role,"column",key));
            }
        }
        if (config.get("mapping") instanceof JSONArray) {
            for(Object v:array(config,"mapping")) {
                JSONObject m=(JSONObject)v;
                if (matches(owner,text(m,"target"))) refs.add(item("ADDRESS_TARGET","control",trigger,"source",m.get("source"),"target",m.get("target")));
            }
        }
        for(Object v:array(config,"columns")) {
            JSONObject m=(JSONObject)v;String src=text(m,"source"),to=text(m,"target");
            if(matches(source,src)) refs.add(item("DICTIONARY_SOURCE","control",trigger,"column",src,"searchable",m.get("searchable")));
            if(!to.isEmpty() && matches(owner,to)) refs.add(item("DICTIONARY_TARGET","control",trigger,"source",src,"target",to));
        }
        JSONObject mapping=config.getJSONObject("gridMapping");
        if (mapping!=null) for(Object v:array(mapping,"columns")) {
            JSONObject m=(JSONObject)v;String src=text(m,"source"),to=text(m,"target"),grid=text(mapping,"targetGrid");
            if (!to.isEmpty() && (matches(source,src)||matches(grid,to)))
                refs.add(item("GRID_FILL","control",trigger,"source",src,"target",grid+"."+to,"key",src.equals(mapping.get("uniqueField"))));
        }
    }
    private void rule(JSONObject rule,JSONArray refs) {
        String name=text(rule,"boName"),type=text(rule,"kind");
        if ("calcRule".equals(type)) {
            String target=text(rule,"targetField");
            if (qualified(target,name)) refs.add(item("CALC_TARGET","target",target));
            for (Object source:array(rule,"changeField")) if (qualified(String.valueOf(source),name))
                refs.add(item("CALC_INPUT","source",source,"target",target));
        } else for (Object raw:array(rule,"actions")) {
            JSONObject a=(JSONObject)raw;String target=text(a,a.containsKey("domId")?"domId":"dom");
            if (qualified(target,name)) refs.add(item("RULE_TARGET","rule",type,"target",target));
            for(Object value:array(rule,"when")) {
                String source=text((JSONObject)value,"expression");
                if (!source.isEmpty() && qualified(source,name)) refs.add(item("RULE_INPUT","rule",type,"source",source,"target",target));
            }
        }
    }
    private void scriptHints(String html,boolean bound,JSONArray leads) {
        if (html==null) return;
        try {
            for (JSONObject hook:FormScripts63.readBlock(html).values()) {
                String body=hook.getString("code");
                if (hit(body,bound)) leads.add(item("SCRIPT_TEXT","hookId",hook.get("id"),"action",hook.get("action")));
            }
            int begin=html.indexOf(FormScripts63.START);
            if(begin>=0) html=html.substring(0,begin)+html.substring(html.indexOf(FormScripts63.END)+FormScripts63.END.length());
        } catch (McpServiceException ex) {if (bound) leads.add(item("UNVERIFIED_SCRIPT_BLOCK"));}
        Matcher script=SCRIPT.matcher(html);int index=0;
        while (script.find()) if (script.group(1)!=null) {
            index++;if (hit(script.group(1),bound)) leads.add(item("INLINE_SCRIPT_TEXT","index",index));
        }
    }
    private boolean hit(String body,boolean bound) {
        return (bound || mentionsBo(body)) && (whole || mentions(body));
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
