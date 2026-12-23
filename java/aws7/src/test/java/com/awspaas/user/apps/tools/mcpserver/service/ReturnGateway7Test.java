package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ReturnGateway7Test {
    private static JSONObject properties(JSONObject node) {
        var attribute = node.getJSONArray("dataAttributes").toJavaList(JSONObject.class).stream()
                .filter(a -> "AWSProperties".equals(a.getString("name"))).findFirst().orElseThrow();
        return JSON.parseObject(ProcessDefineBuilder.urlDecode(attribute.getString("value")));
    }
    @Test void bindsTargetOnNewDefinitionOnly() {
        for (boolean resume : List.of(true, false)) {
            var spec=JSON.parseObject("{appId:'test',title:'费用',tasks:[{title:'申请'},{title:'部门'},"
                    +"{title:'财务',returnAction:{target:'申请',resume:"+resume+"}}]}");
            var nodes=ProcessDefineBuilder.build(spec,null,"obj_test").define().getJSONObject("elements").values()
                    .stream().map(JSONObject.class::cast).filter(e -> "userTask".equals(e.getString("name"))).toList();
            var start=nodes.stream().filter(e -> "申请".equals(properties(e).getString("name"))).findFirst().orElseThrow();
            var back=nodes.stream().map(ReturnGateway7Test::properties).filter(e -> "财务".equals(e.getString("name")))
                    .findFirst().orElseThrow().getJSONArray("commentModels").getJSONObject(1);
            assertEquals((resume?"":"%")+start.getString("id"),back.getString("targetDefId"));
            assertEquals(resume?"JUMP_TO_USERTASK":"JUMP_TO_SPECIFY_USERTASK",back.getString("actionType"));
            assertTrue(spec.getJSONArray("tasks").getJSONObject(2).containsKey("returnAction"));
        }
    }
    @Test void rejectAmbiguityAndUnsupportedPlacement() {
        for(String tasks:List.of("[{title:'申请'},{title:'申请'},{returnAction:{target:'申请'}}]",
                "[{title:'申请'},{returnAction:{target:'后续'}},{title:'后续'}]", "[{}, {returnAction:{resume:true}}]",
                "[{branchReturn:'start'}]", "[{branch:{type:'parallel',paths:[{tasks:[{branchReturn:'start'}]},{tasks:[{}]}]}}]",
                "[{route:{type:'creator'},branch:{type:'parallel',paths:[{tasks:[{route:{type:'creator'},branchReturn:'start',commentModels:[]}]},{tasks:[{route:{type:'creator'}}]}]}}]"))
            assertThrows(McpServiceException.class, () -> ReviewMenu7.validate(JSON.parseObject("{tasks:"+tasks+"}")));
    }
    @Test void cleanupTargetsSiblingChainAndRealEdges() {
        var paths=List.of(JSON.parseObject("{tasks:[{},{}]}"),JSON.parseObject("{tasks:[{branchReturn:'start'}]}"));
        for(boolean inclusive:List.of(false,true)) {
            var result=ReviewMenu7.cleanup(paths,List.of(List.of("obj_a","obj_b"),List.of("obj_c")),"obj_s","obj_j",
                    List.of("obj_1","obj_2"),List.of("obj_3","obj_4"),inclusive);
            assertEquals(1,result.size());
            assertEquals("obj_a,obj_b|i:obj_j:obj_3"+(inclusive?",o:obj_s:obj_1,o:obj_s:obj_2":",i:obj_j:obj_4"),result.get("obj_c"));
        }
    }
    @Test void noBareJumpOrImplicitReturn() {
        for (String target:List.of("", "obj_a", "obj_a|o:obj_b:obj_c", "obj_a|i:obj_b:", "obj_a|i:obj_b:obj_c")) {
            var action=new TaskCommentSupport.Action("退回申请","JUMP_TO_USERSTART",false,target);
            assertThrows(McpServiceException.class,()->TaskCommentSupport.select(List.of(action),action.name(),action.name(),"需修改"));
        }
        for (var action:List.of(new TaskCommentSupport.Action("退回申请","JUMP_TO_USERSTART",false,"obj_a|i:obj_b:obj_c,i:obj_b:obj_d"),
                new TaskCommentSupport.Action("补正","JUMP_TO_USERTASK",false,"obj_a"),
                new TaskCommentSupport.Action("重审","JUMP_TO_SPECIFY_USERTASK",false,"%obj_a"))) {
            assertThrows(McpServiceException.class,()->TaskCommentSupport.select(List.of(action),action.name(),"","需修改"));
            assertThrows(McpServiceException.class,()->TaskCommentSupport.select(List.of(action),action.name(),action.name()," "));
            assertEquals(action.name(),TaskCommentSupport.select(List.of(action),action.name(),action.name(),"需修改"));
        }
    }
}
