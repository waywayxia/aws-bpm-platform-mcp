package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MultiApproval63Test {
    private static JSONObject task(String props) {
        return JSON.parseObject("{sign:'parallel',route:{type:'fixedUsers',users:['a','b','c']},"+props+"}");
    }
    private static void reject(JSONObject t) {
        assertThrows(McpServiceException.class, () -> MultiApproval63.validate(t,false));
    }
    @Test void ratesAndCardinality() {
        for(String value:new String[]{"0.01","0.34","0.5","0.6","0.67","1"})
            MultiApproval63.validate(task("completionCondition:"+value+",loopCardinality:-1"),false);
        for(String value:new String[]{"0","-1","1.01","'0.6'","null"}) reject(task("completionCondition:"+value));
        for(String value:new String[]{"-2","0","1.5","'3'","2147483648"}) reject(task("loopCardinality:"+value));
        reject(JSON.parseObject("{sign:'sequential',completionCondition:0.5}"));
    }
    @Test void roleIsOneSharedTask() {
        MultiApproval63.validate(JSON.parseObject("{route:{type:'claimRole',roleId:'abc-def'}}"),false);
        for(String value:new String[]{"{route:{type:'claimDepartment',departmentId:'a'}}","{route:{type:'claimTeam'}}",
                "{route:{type:'claimRole',roleId:''}}","{route:{type:'claimRole',roleId:'a b'}}",
                "{sign:'parallel',route:{type:'claimRole',roleId:'r'}}","{route:{type:'claimRole',roleId:'r',users:['a']}}"})
            reject(JSON.parseObject(value));
    }
    @Test void personalRace() {
        MultiApproval63.validate(task("firstReceive:true"),false);
        for(String extra:new String[]{"completionCondition:0.5","loopCardinality:1","parallelReturn:'start'","collaboration:{manageParticipants:true}"})
            reject(task("firstReceive:true,"+extra));
        reject(task("firstReceive:'true'"));
    }
    @Test void returnMenu() {
        MultiApproval63.validate(task("parallelReturn:'start'"),false);
        reject(task("parallelReturn:'start',completionCondition:0.34"));
        reject(task("parallelReturn:'start',commentModels:[]"));
        JSONObject back=MultiApproval63.menu().getJSONObject(1);
        assertFalse(back.getBooleanValue("isDefault"));
        assertEquals("JUMP_TO_USERSTART",back.getString("actionType"));
        assertEquals("退回申请",back.getString("actionName"));
    }
    @Test void scope() {
        for(String ts:new String[]{"[{parallelReturn:'start'}]","[{branch:{}},{parallelReturn:'start'}]",
                "[{sign:'parallel'},{parallelReturn:'start'}]","[{branch:{paths:[{tasks:[{parallelReturn:'start'}]}]}}]"})
            assertThrows(McpServiceException.class,()->MultiApproval63.validateScope(JSON.parseObject("{tasks:"+ts+"}")));
    }
    @Test void onlyNativeOperations() {
        assertEquals("CLIENT_BPM_TASK_CLAIMTASK",TaskClaim63.command("claim"));
        assertEquals("CLIENT_BPM_TASK_UNCLAIMTASK",TaskClaim63.command("unclaim"));
        assertEquals("CLIENT_BPM_TASK_RECEIVE_TRANSACT",TaskClaim63.command("receive"));
        assertThrows(McpServiceException.class,()->TaskClaim63.command("assign"));
        assertThrows(McpServiceException.class,()->new TaskClaim63().execute(null,null,
                JSON.parseObject("{operation:'claim',taskInstanceId:'t',target:'a'}")));
    }
}
