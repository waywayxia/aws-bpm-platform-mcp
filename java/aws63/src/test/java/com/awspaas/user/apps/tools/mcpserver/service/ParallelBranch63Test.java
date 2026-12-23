package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ParallelBranch63Test {
    private static JSONObject spec() {
        return JSON.parseObject("{appId:'test',title:'Fork',tasks:[{title:'Apply',route:{type:'creator'},"
                + "branch:{type:'parallel',paths:[{label:'财务',tasks:[{title:'A',route:{type:'fixedUsers',users:['a']}},"
                + "{title:'C',route:{type:'fixedUsers',users:['c']}}]},"
                + "{label:'法务',tasks:[{title:'B',branchReturn:'start',route:{type:'fixedUsers',users:['b']}}]}]}},"
                + "{title:'Confirm',route:{type:'creator'}}]}");
    }
    private static JSONObject branch(JSONObject spec) {return spec.getJSONArray("tasks").getJSONObject(0).getJSONObject("branch");}
    private static JSONObject sub(JSONObject spec,int i) {
        return branch(spec).getJSONArray("paths").getJSONObject(i).getJSONArray("tasks").getJSONObject(0);
    }
    private static JSONObject properties(JSONObject e) {
        for (Object item:e.getJSONArray("dataAttributes")) {
            JSONObject attr=(JSONObject)item;
            if ("AWSProperties".equals(attr.get("name"))) return JSON.parseObject(ProcessDefineBuilder.urlDecode(attr.getString("value")));
        }
        throw new AssertionError("missing AWSProperties");
    }
    @Test void derivesReferencesFromActualGraphOnEveryBuild() {
        JSONObject input=spec();
        String original=input.toJSONString();
        Set<String> targets=new HashSet<>();
        for(int pass=0;pass<2;pass++) {
            JSONObject elements=ProcessDefineBuilder.build(input,null,"obj_abc",null).define().getJSONObject("elements");
            Map<String,String> ids=new HashMap<>();
            String target="", join="", split="";
            for(String id : elements.keySet()) {
                JSONObject e=elements.getJSONObject(id);
                if ("userTask".equals(e.getString("name"))) {
                    JSONObject p=properties(e);ids.put(p.getString("name"),id);
                    if ("B".equals(p.getString("name"))) {
                        JSONObject m=p.getJSONArray("commentModels").getJSONObject(1);
                        assertEquals("JUMP_TO_USERSTART",m.getString("actionType"));
                        assertFalse(m.getBooleanValue("isDefault"));target=m.getString("targetDefId");
                    }
                } else if ("parallelGateway".equals(e.getString("name"))) {
                    if (properties(e).getJSONArray("incoming").size()==2) join=id;else split=id;
                }
            }
            assertFalse(join.isEmpty());assertFalse(split.isEmpty());
            String link="";int labels=0;
            for(String id:elements.keySet()) {
                JSONObject e=elements.getJSONObject(id);
                if (!"linker".equals(e.getString("name"))) continue;
                String from=e.getJSONObject("from").getString("id");
                if (ids.get("C").equals(from) && join.equals(e.getJSONObject("to").getString("id"))) link=id;
                if (split.equals(from)) {
                    assertTrue(Arrays.asList("财务","法务").contains(e.getString("text")));
                    assertTrue(properties(e).getJSONArray("conditionItem").isEmpty());labels++;
                }
            }
            assertEquals(2,labels);assertFalse(link.isEmpty());
            assertEquals(ids.get("A")+","+ids.get("C")+"|i:"+join+":"+link,target);
            assertTrue(targets.add(target));assertEquals(original,input.toJSONString());
        }
    }
    @Test void threePathsExcludeOwnBranch() {
        JSONObject data=spec();JSONArray paths=branch(data).getJSONArray("paths");
        paths.add(JSON.parseObject("{tasks:[{title:'D',route:{type:'fixedUsers',users:['d']}}]}"));
        Map<String,String> targets=new HashMap<>();
        ParallelBranch63.bind(Arrays.asList(paths.getJSONObject(0),paths.getJSONObject(1),paths.getJSONObject(2)),
                Arrays.asList(Arrays.asList("a","c"),Collections.singletonList("b"),Collections.singletonList("d")),
                "join",Arrays.asList("ac","b","d"),targets);
        assertEquals(Collections.singletonMap("b","a,c,d|i:join:ac,i:join:d"),targets);
    }
    @Test void noConditionsOrSingleArm() {
        for(String key:new String[]{"default","condition"}) {
            JSONObject input=spec();branch(input).getJSONArray("paths").getJSONObject(0).put(key,"default".equals(key)?true:new JSONObject());
            assertThrows(McpServiceException.class,()->ParallelBranch63.validate(input));
        }
        JSONObject input=spec();branch(input).getJSONArray("paths").remove(1);
        assertThrows(McpServiceException.class,()->ParallelBranch63.validate(input));
    }
    @Test void noAmbiguousReturnMenus() {
        for(String value:new String[]{"{commentModels:[]}","{branch:{} }","{signalWait:{}}","{sign:'parallel'}","{branchReturn:'previous'}","{route:{type:'any'}}"}) {
            JSONObject input=spec();sub(input,1).putAll(JSON.parseObject(value));
            assertThrows(McpServiceException.class,()->ParallelBranch63.validate(input));
        }
        JSONObject input=spec();sub(input,1).remove("branchReturn");
        sub(input,1).put("commentModels",JSON.parseArray("[{actionType:'JUMP_TO_USERSTART'}]"));
        assertThrows(McpServiceException.class,()->ParallelBranch63.validate(input));
    }
    @Test void exclusiveAndInclusiveStillWork() {
        for(String type:new String[]{"inclusive","exclusive"}) {
            JSONObject input=spec();branch(input).put("type",type);
            assertThrows(McpServiceException.class,()->ParallelBranch63.validate(input));
            sub(input,1).remove("branchReturn");branch(input).getJSONArray("paths").getJSONObject(1).put("default",true);
            assertDoesNotThrow(()->ParallelBranch63.validate(input));
        }
    }
    @Test void rejectsUnknownTypesAndMisplacedShortcuts() {
        for(String data:new String[]{"{branchReturn:'start'}","{tasks:[{branchReturn:'start'}]}","{tasks:[{branch:{type:'parallell',paths:[]}}]}","{tasks:[{branch:{paths:[{}]}}]}"})
            assertThrows(McpServiceException.class,()->ParallelBranch63.validate(JSON.parseObject(data)));
    }
}
