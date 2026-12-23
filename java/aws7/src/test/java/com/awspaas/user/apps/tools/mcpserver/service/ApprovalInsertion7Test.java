package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ApprovalInsertion7Test {
    private static JSONObject initial() {
        JSONObject input=JSON.parseObject("""
          {appId:'test',title:'加审',formId:'f',executionListeners:[{event:'PROCESS_AFTER_COMPLETE',clazz:'test.OnEnd'}],
           tasks:[{title:'填报',route:{type:'creator'}},{title:'归档',route:{type:'creator'},
           _operatingAuthorization:[{mainFormID:'f',f:{isFormDataModify:false}}],
           fieldPermissions:[{id:'old',boDefId:'b',fieldName:'NOTE',display:false,modify:false}],
           executionListeners:[{event:'TASK_AFTER_COMPLETE',clazz:'test.AfterTask'}]}]}
          """);
        JSONObject d=ProcessDefineBuilder.build(input,null,"obj_test").define();
        JSONObject meta=ProcessGraph7.object(d.get("processProperties"));meta.put("versionStatus",0);d.put("processProperties",meta.toJSONString());
        return d;
    }
    private static JSONObject find(JSONObject graph,String title) {
        for(Object item:graph.getJSONObject("elements").values()) {
            JSONObject e=(JSONObject)item;
            if ("userTask".equals(e.get("name")) && title.equals(e.get("title"))) return e;
        }
        throw new AssertionError(title);
    }
    private static JSONObject request(JSONObject base) {
        JSONObject input=JSON.parseObject("{insertApproval:{title:'合规复核',uid:'test'}}");
        input.getJSONObject("insertApproval").put("afterTaskId",find(base,"填报").getString("id"));return input;
    }
    @Test void retainEventsPermissionsAndMenus() {
        JSONObject base=initial(),preview=new JSONObject();String before=base.toJSONString();
        JSONObject out=ApprovalInsertion7.plan(base,"obj_test",request(base),preview);
        assertEquals(before,base.toJSONString());assertEquals(base.get("processProperties"),out.get("processProperties"));
        assertFalse(ProcessGraph7.object(out.get("processProperties")).getJSONArray("executionListeners").isEmpty());
        JSONObject old=ApprovalInsertion7.attrs(find(base,"归档")), kept=ApprovalInsertion7.attrs(find(out,"归档"));
        JSONObject added=ApprovalInsertion7.attrs(find(out,"合规复核"));
        for (String key:List.of("id","executionListeners","commentModels","formSets","operatingAuthorization","routeTxt"))
            assertEquals(old.get(key),kept.get(key),key);
        assertEquals(1,kept.getJSONArray("executionListeners").size());assertTrue(added.getJSONArray("executionListeners").isEmpty());
        assertNotEquals(old.getJSONArray("commentModels").getJSONObject(0).get("id"),added.getJSONArray("commentModels").getJSONObject(0).get("id"));
        JSONObject field=added.getJSONArray("formSets").getJSONObject(0).getJSONArray("boPropertys").getJSONObject(0);
        assertFalse(field.getBoolean("display"));assertNotEquals("old",field.get("id"));
        assertEquals(added.get("id"),preview.get("taskId"));
    }
    @Test void rejectWritableAndPublished() {
        JSONObject base=initial(),node=find(base,"归档"),props=ApprovalInsertion7.attrs(node);
        props.put("operatingAuthorization","[]");ApprovalInsertion7.put(node,props);
        assertThrows(McpServiceException.class,()->ApprovalInsertion7.plan(base,"obj_test",request(base),new JSONObject()));
        assertThrows(McpServiceException.class,()->ApprovalInsertion7.requireMode("PROCESS","UPDATE","PUBLISH"));
        assertThrows(McpServiceException.class,()->ApprovalInsertion7.requireMode("PROCESS","CREATE","DRAFT"));
    }
}
