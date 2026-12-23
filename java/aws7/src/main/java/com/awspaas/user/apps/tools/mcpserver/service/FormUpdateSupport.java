package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.util.*;

/** Safe form UPDATE patches: omitted fields/grids/behaviors are retained, IDs never regenerated. */
final class FormUpdateSupport {
    private FormUpdateSupport(){}
    static JSONObject prepare(JSONObject request,JSONObject baseline) {
        JSONObject input=copy(request),base=baseline.getJSONObject("formConfig");
        if(base==null)throw new McpServiceException("FORM_BASELINE_REQUIRED","无法读取表单设计基线");
        if(!input.containsKey("title"))input.put("title",base.getString("formTitle"));
        if(input.getJSONArray("fields")==null || input.getJSONArray("fields").isEmpty()) {
            JSONArray list=new JSONArray();
            for(Object item:array(base.get("fields")))if(item instanceof JSONObject f && !f.getBooleanValue("isSysField")) {
                JSONObject field=new JSONObject(true);field.put("name",f.getString("fieldName"));field.put("id",f.getString("id"));list.add(field);
            }
            input.put("fields",list);
        }
        for(Object item:array(input.get("fields")))if(item instanceof JSONObject field) {
            if(field.containsKey("renameFrom") || field.containsKey("oldName"))throw new McpServiceException("UNSUPPORTED_FORM_CHANGE","本更新入口不重命名/删除物理字段，请另行设计数据演进");
            JSONObject old=find(array(base.get("fields")),"fieldName",field.getString("name"));
            if(old!=null)field.put("id",old.getString("id"));
        }
        return input;
    }
    static void merge(JSONObject define,JSONObject baseline,JSONObject input) {
        JSONObject base=baseline.getJSONObject("formConfig"),built=define.getJSONObject("formConfig"),merged=copy(base);
        JSONArray fields=cloneArray(array(base.get("fields")));
        for(Object item:array(input.get("fields")))if(item instanceof JSONObject request) {
            String name=request.getString("name").toUpperCase(Locale.ROOT);
            JSONObject old=find(fields,"fieldName",name),generated=find(array(built.get("fields")),"fieldName",name);
            if(generated==null)throw new McpServiceException("INVALID_ARGUMENT","无法生成字段"+name);
            if(old==null){fields.add(copy(generated));continue;}
            for(String k:List.of("type","fieldType","component","componentId","length","fieldLength"))if(request.containsKey(k)) {
                String target= switch(k){case "type"->"fieldType";case "length"->"fieldLength";case "component"->"componentId";default->k;};
                if(!String.valueOf(old.get(target)).equals(String.valueOf(generated.get(target))))throw new McpServiceException("UNSUPPORTED_FORM_CHANGE","已有字段类型/组件/长度变更需单独数据演进，不在安全更新中隐式修改");
            }
            if(request.containsKey("title")) {
                old.put("label",generated.get("label"));JSONObject settings=old.getJSONObject("componentSetting");
                if(settings==null){settings=new JSONObject(true);old.put("componentSetting",settings);}settings.put("label",generated.get("label"));
            }
            for(String k:List.of("defaultValue","helpInfo","extendCode","showRule","columnWidth"))if(request.containsKey(k))old.put(k,generated.get(k));
            for(String k:List.of("required","readonly","isDisplay"))if(request.containsKey(k)) {
                old.put(k,generated.get(k));JSONObject security=old.getJSONObject("security");if(security==null){security=new JSONObject(true);old.put("security",security);}
                security.put(k.equals("isDisplay")?"display":k,generated.get(k));
            }
        }
        merged.put("fields",fields);merged.put("formTitle",input.get("title"));
        JSONArray grids=cloneArray(array(base.get("grids")));
        if(input.containsKey("grids"))for(Object item:array(built.get("grids")))if(item instanceof JSONObject grid) {
            JSONObject old=find(grids,"boDefId",grid.getString("boDefId"));if(old==null)grids.add(copy(grid));else {int i=grids.indexOf(old);grids.set(i,copy(grid));}
        }
        merged.put("grids",grids);
        if(input.containsKey("grids") && built.getJSONObject("fieldGrids")!=null) {
            JSONObject nested=merged.getJSONObject("fieldGrids");if(nested==null)nested=new JSONObject(true);nested.putAll(built.getJSONObject("fieldGrids"));merged.put("fieldGrids",nested);
        }
        if(input.containsKey("layoutColumns")) {
            JSONArray layout=layout(fields,input.getIntValue("layoutColumns"));appendGridRows(layout,grids);merged.put("layout",layout);
            JSONArray mobile=layout(fields,1);appendGridRows(mobile,grids);merged.put("layoutMobile",mobile);
        } else {
            for(String k:List.of("layout","layoutMobile")) {
                JSONArray layout=cloneArray(array(base.get(k)));String serialized=layout.toJSONString();
                for(Object f:fields)if(f instanceof JSONObject field && !field.getBooleanValue("isSysField") && !serialized.contains(field.getString("id")))layout.add(firstGridRow(layout,grids),row(field));
                for(Object g:grids)if(g instanceof JSONObject grid && !serialized.contains(grid.getString("id")))layout.add(gridRow(grid));
                merged.put(k,layout);
            }
        }
        JSONObject index=merged.getJSONObject("indexs");if(index==null)index=new JSONObject(true);if(built.getJSONObject("indexs")!=null)built.getJSONObject("indexs").forEach(index::putIfAbsent);merged.put("indexs",index);
        define.put("formConfig",merged);define.put("isCreate",false);
        define.put("fieldHasMap",fieldVisibility(fields));
        JSONObject gridMap=new JSONObject(true);for(Object g:grids)if(g instanceof JSONObject grid)gridMap.put(grid.getString("id"),visible());define.put("gridHasMap",gridMap);
        define.put("deleteField",new JSONObject(true));define.put("renameFlat",new JSONObject(true));
    }
    static JSONArray layout(JSONArray fields,int columns) {
        int size=Math.max(1,Math.min(3,columns));JSONArray rows=new JSONArray(),items=new JSONArray();
        for(Object item:fields)if(item instanceof JSONObject field && !field.getBooleanValue("isSysField"))items.add(field);
        for(int i=0;i<items.size();i+=size){JSONArray children=new JSONArray();for(int j=i;j<Math.min(i+size,items.size());j++)children.add(child(items.getJSONObject(j)));JSONObject r=new JSONObject(true);r.put("id",UUID.randomUUID().toString());r.put("totalPart",children.size());r.put("children",children);rows.add(r);}return rows;
    }
    private static int firstGridRow(JSONArray layout, JSONArray grids) {
        Set<String> ids = new HashSet<>();
        for (Object value : grids) if (value instanceof JSONObject grid) ids.add(grid.getString("id"));
        for (int i = 0; i < layout.size(); i++) {
            for (Object value : array(layout.getJSONObject(i).get("children"))) {
                if (value instanceof JSONObject child && (ids.contains(child.getString("id"))
                        || "grid".equals(child.getString("uiStructure")))) return i;
            }
        }
        return layout.size();
    }
    private static JSONObject row(JSONObject field){JSONObject r=new JSONObject(true);r.put("id",UUID.randomUUID().toString());r.put("totalPart",1);r.put("children",List.of(child(field)));return r;}
    private static JSONObject child(JSONObject field){JSONObject out=new JSONObject(true);out.put("id",field.getString("id"));out.put("fieldName",field.getString("fieldName"));out.put("componentId",field.getString("componentId"));out.put("numPart",1);out.put("uiStructure","item");return out;}
    private static JSONObject gridRow(JSONObject grid){JSONObject row=new JSONObject(true);JSONObject child=new JSONObject(true);child.put("id",grid.getString("id"));child.put("componentId","AWSUI.AjaxTable");child.put("numPart",1);child.put("uiStructure","grid");row.put("id",UUID.randomUUID().toString());row.put("totalPart",1);row.put("children",List.of(child));return row;}
    private static void appendGridRows(JSONArray layout,JSONArray grids){for(Object item:grids)if(item instanceof JSONObject grid)layout.add(gridRow(grid));}
    private static JSONObject fieldVisibility(JSONArray fields){JSONObject map=new JSONObject(true);for(Object item:fields)if(item instanceof JSONObject field)map.put(field.getString("id"),visible());return map;}
    private static JSONObject visible(){return new JSONObject(Map.of("pc",true,"m",true));}
    private static JSONObject find(JSONArray items,String key,String value){if(value==null)return null;for(Object item:items)if(item instanceof JSONObject f && value.equalsIgnoreCase(f.getString(key)))return f;return null;}
    private static JSONObject copy(JSONObject o){return JSON.parseObject(o.toJSONString());}
    private static JSONArray cloneArray(JSONArray a){return JSON.parseArray(a.toJSONString());}
    private static JSONArray array(Object v){return v instanceof JSONArray a?a:new JSONArray();}
}
