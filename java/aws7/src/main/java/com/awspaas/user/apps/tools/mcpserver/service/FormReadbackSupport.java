package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.util.*;

/** Compare native design content after save, without disclosing scripts or business values in errors. */
final class FormReadbackSupport {
    private FormReadbackSupport() {}
    static boolean verify(JSONObject expected, JSONObject observed, List<String> errors) {
        ReadbackReport report = new ReadbackReport("FORM",errors);
        if(observed==null){errors.add("READBACK_MISMATCH: FORM native designer content unavailable");return false;}
        for(String key:List.of("boDefId","boDefName","formTitle"))report.check(key,expected.get(key),observed.get(key));
        report.check("event",hash(event(expected)),hash(event(observed)));
        for(String key:List.of("layout","layoutMobile"))report.check(key,hash(shape(expected.get(key))),hash(shape(observed.get(key))));
        Map<String,JSONObject> actual=byName(observed.getJSONArray("fields"));
        for(JSONObject field:byName(expected.getJSONArray("fields")).values()) {
            if(field.getBooleanValue("isSysField"))continue;
            JSONObject found=actual.get(field.getString("fieldName"));
            if(found==null){report.mismatch("fields."+field.getString("fieldName"));continue;}
            for(String key:List.of("id","componentId","label"))report.check("fields."+field.getString("fieldName")+"."+key,field.get(key),found.get(key));
            for(String key:List.of("display","readonly","required"))report.check("fields."+field.getString("fieldName")+".security."+key,state(field,key),state(found,key));
        }
        Map<String,JSONObject> actualGrids=byKey(observed.getJSONArray("grids"),"boDefId");
        for(JSONObject grid:byKey(expected.getJSONArray("grids"),"boDefId").values()) {
            JSONObject found=actualGrids.get(grid.getString("boDefId"));
            if(found==null){report.mismatch("grids."+grid.getString("boDefId"));continue;}
            for(String key:List.of("id","boDefName"))report.check("grids."+grid.getString("boDefId")+"."+key,grid.get(key),found.get(key));
            Map<String,JSONObject> columns=byName(found.getJSONArray("columnModel"));
            report.check("gridColumns.order",businessNames(grid),businessNames(found));
            for(JSONObject col:byName(grid.getJSONArray("columnModel")).values()) {
                if(col.getBooleanValue("isSysField"))continue;
                JSONObject match=columns.get(col.getString("fieldName"));
                if(match==null){report.mismatch("gridColumns."+col.getString("fieldName"));continue;}
                for(String key:List.of("id","componentId","label","readonly","required","isDisplay"))
                    if(col.containsKey(key))report.check("gridColumns."+col.getString("fieldName")+"."+key,col.get(key),match.get(key));
            }
        }
        return report.verified();
    }
    private static List<String> businessNames(JSONObject grid) {
        List<String> names=new ArrayList<>();
        if(grid.getJSONArray("columnModel")!=null) for(Object raw:grid.getJSONArray("columnModel"))
            if(raw instanceof JSONObject col && !col.getBooleanValue("isSysField")) names.add(col.getString("fieldName"));
        return names;
    }
    private static JSONObject event(JSONObject fc) {
        JSONObject event=fc.getJSONObject("event");if(event!=null&&!event.isEmpty())return event;
        JSONObject empty=new JSONObject(true);empty.put("data",new JSONArray());empty.put("relation",new JSONObject(true));return empty;
    }
    private static boolean state(JSONObject field,String key) {
        JSONObject security=field.getJSONObject("security");String rootKey=key.equals("display")?"isDisplay":key;
        Object value=security!=null&&security.containsKey(key)?security.get(key):field.get(rootKey);
        return value==null?key.equals("display"):Boolean.parseBoolean(String.valueOf(value));
    }
    private static Map<String,JSONObject> byName(JSONArray fields) { return byKey(fields,"fieldName"); }
    private static Map<String,JSONObject> byKey(JSONArray fields,String key) {
        Map<String,JSONObject> found=new LinkedHashMap<>();if(fields!=null)for(Object v:fields)if(v instanceof JSONObject f)found.put(f.getString(key),f);return found;
    }
    static Object shape(Object raw) {
        if(raw instanceof JSONArray a){JSONArray out=new JSONArray();for(Object v:a)out.add(shape(v));return out;}
        if(raw instanceof JSONObject obj){JSONObject out=new JSONObject(true);for(String key:List.of("id","componentId","fieldName","uiStructure","numPart","totalPart","children"))if(obj.containsKey(key))out.put(key,shape(obj.get(key)));return out;}
        return raw;
    }
    private static String hash(Object value){return ModelSnapshotService.checksum(value);}
}
