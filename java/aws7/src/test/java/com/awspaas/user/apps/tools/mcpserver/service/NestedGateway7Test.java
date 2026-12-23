package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NestedGateway7Test {
    private static JSONObject menu(String name, JSONObject next) {
        var task = JSON.parseObject("{menuActions:['正常','专项'],branch:{type:'exclusive',paths:["
                +"{condition:{scope:'USER_COMMENT',field:'专项'},tasks:[]},{default:true,tasks:[{title:'常规'}]}]}}");
        task.put("title",name);
        paths(task).getJSONObject(0).getJSONArray("tasks").add(next);
        return task;
    }
    private static com.alibaba.fastjson.JSONArray paths(JSONObject task) {
        return task.getJSONObject("branch").getJSONArray("paths");
    }
    private static JSONObject build(JSONObject task, String direction) {
        var spec = JSON.parseObject("{appId:'test',title:'费用',tasks:[{title:'归档'}]}");
        spec.getJSONArray("tasks").add(0,task);
        spec.put("layout",direction);
        return ProcessDefineBuilder.build(spec,null,"obj_test").define().getJSONObject("elements");
    }
    private static JSONObject props(JSONObject el) {
        var attr=el.getJSONArray("dataAttributes").toJavaList(JSONObject.class).stream()
                .filter(a -> "AWSProperties".equals(a.getString("name"))).findFirst().orElseThrow();
        return JSON.parseObject(ProcessDefineBuilder.urlDecode(attr.getString("value")));
    }
    @Test void bindsSameLabelToDistinctLocalIds() {
        for (String layout : List.of("horizontal","vertical")) {
            var els=build(menu("申请",menu("部门",JSON.parseObject("{title:'专项审批'}"))), layout);
            Set<String> ids=new HashSet<>();
            int joins=0;
            for(Object raw:els.values()) {
                JSONObject gateway=(JSONObject)raw;
                if(!"exclusiveGateway".equals(gateway.getString("name"))) continue;
                var cfg=props(gateway);
                var out=cfg.getJSONArray("outgoing");
                if(out.size()==1) {joins++;continue;}
                var in=els.getJSONObject(cfg.getJSONArray("incoming").getJSONObject(0).getString("id"));
                var source=els.getJSONObject(in.getJSONObject("from").getString("id"));
                var menus=ConditionalBranch7.menusOf(source);
                assertTrue(menus.getJSONObject(0).getBooleanValue("isDefault"));
                var id=menus.getJSONObject(1).getString("id");
                assertTrue(ids.add(id));
                var link=els.getJSONObject(out.getJSONObject(0).getString("id"));
                var c=props(link).getJSONArray("conditionItem").getJSONObject(0);
                assertEquals(id,c.getString("itemName"));
                assertEquals(id,c.getString("resourceSet"));
                assertEquals("专项",c.getString("compareValue"));
                assertEquals("false",c.getString("itemTitle"));
                assertEquals("select",c.getString("compareType"));
                assertEquals(out.getJSONObject(1).getString("id"),cfg.getString("defaultSequenceFlow"));
            }
            assertEquals(2,ids.size());assertEquals(2,joins);
        }
    }
    @Test void rejectsUnboundOrAmbiguousMenus() {
        for (String problem:List.of("missing","duplicate","unknown","badValue","raw","uncovered")) {
            var t=menu("申请",JSON.parseObject("{title:'审核'}"));
            var c=paths(t).getJSONObject(0).getJSONObject("condition");
            switch(problem) {
                case "missing" -> t.remove("branch");
                case "duplicate" -> t.getJSONArray("menuActions").add("专项");
                case "unknown" -> c.put("field","错名");
                case "badValue" -> c.put("value","正常");
                case "raw" -> t.put("commentModels",JSON.parseArray("[]"));
                case "uncovered" -> paths(t).getJSONObject(1).remove("default");
            }
            assertThrows(McpServiceException.class,()->build(t,"horizontal"),problem);
        }
    }
    @Test void rejectsThirdLevelAndNestedReturn() {
        var leaf=JSON.parseObject("{title:'终审'}");
        var inner=menu("内",leaf);
        var outer=menu("外",inner);
        assertThrows(McpServiceException.class,()->build(menu("再外",outer),"horizontal"));
        leaf.put("branchReturn","start");
        assertThrows(McpServiceException.class,()->build(outer,"horizontal"));
        leaf.remove("branchReturn");
        inner.getJSONObject("branch").put("type","parallel");
        assertThrows(McpServiceException.class,()->build(outer,"horizontal"));
    }
}
