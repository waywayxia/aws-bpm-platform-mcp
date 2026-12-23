package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AddressPicker63Test {
    private JSONObject expand(String fields) {
        return ModelInputExpander.expandBo(JSON.parseObject("{fields:" + fields + "}"), null).model().getJSONArray("items").getJSONObject(0);
    }
    @Test void userDefaults() {
        JSONObject f = expand("[{name:'PERSON',addressPicker:{type:'user',current:true}}]");
        assertEquals("AWSUI.Address", f.getString("componentId"));assertEquals("@uid",f.getString("defaultValue"));
        JSONObject c=JSON.parseObject(f.getString("componentSetting"));assertEquals("UID",c.getString("sourceField"));
        AddressPicker63.checkRoute("PERSON",c);assertEquals("single",c.getJSONObject("addressSetting").getString("choiceType"));
    }
    @Test void mapsPersonAndDepartment() {
        JSONObject f = expand("[{name:'PERSON',addressPicker:{type:'user',nameField:'N',deptIdField:'D',deptNameField:'DN'}},{name:'N',type:'TEXT'},{name:'D',type:'TEXT'},{name:'DN',type:'TEXT'}]");
        JSONObject c=JSON.parseObject(f.getString("componentSetting"));assertEquals("UID,USERNAME,DEPTID,DEPTNAME",c.getString("sourceField"));
        assertEquals("PERSON,N,D,DN",c.getString("targetField"));
    }
    @Test void departmentDefaults() {
        JSONObject f = expand("[{name:'DEPT',addressPicker:{type:'dept',current:true,nameField:'DN'}},{name:'DN',type:'TEXT'}]");
        JSONObject c = JSON.parseObject(f.getString("componentSetting"));assertEquals("@departmentId()",f.getString("defaultValue"));
        assertEquals("DEPTID,DEPTNAME",c.getString("deptSourceField"));assertEquals("DEPT,DN",c.getString("deptTargetField"));
        assertThrows(McpServiceException.class,()->AddressPicker63.checkRoute("DEPT",c));
    }
    @Test void multiNotARoute() {
        JSONObject f=expand("[{name:'PEOPLE',addressPicker:{type:'user',multiple:true}}]");
        JSONObject c=JSON.parseObject(f.getString("componentSetting"));assertEquals("512",f.getString("length"));
        assertThrows(McpServiceException.class,()->AddressPicker63.checkRoute("PEOPLE",c));
    }
    @Test void badSettings() {
        for(String f:new String[]{"{type:'bad'}","{type:'user',multiple:'false'}","{type:'user',nameField:'NOT_FOUND'}","{type:'dept',deptNameField:'NAME'}","{type:'user',nameField:'PERSON'}","{type:'user',extra:1}"})
            assertThrows(McpServiceException.class,()->expand("[{name:'PERSON',addressPicker:"+f+"}]"));
        assertThrows(McpServiceException.class,()->expand("[{name:'PERSON',type:'NUMBER',addressPicker:{type:'user'}}]"));
        assertThrows(McpServiceException.class,()->expand("[{name:'PERSON',defaultValue:'x',addressPicker:{type:'user',current:true}}]"));
    }
    @Test void updateDoesNotChangeExistingLengthAndKeepsInput() {
        JSONObject base=JSON.parseObject("{items:[{name:'A',columnType:'TEXT',length:'256',componentId:'AWSUI.Text'},{name:'N',columnType:'TEXT',componentId:'AWSUI.Text'}]}");
        JSONObject request=JSON.parseObject("{fields:[{name:'A',addressPicker:{type:'user',nameField:'N'}}]}");
        String before=request.toJSONString();JSONObject f=ModelInputExpander.expandBo(request,base).model().getJSONArray("items").getJSONObject(0);
        assertEquals("256",f.getString("length"));assertEquals(before,request.toJSONString());
    }
    @Test void protectsExistingCustomSourceAndOtherComponents() {
        JSONObject base=JSON.parseObject("{items:[{name:'A',columnType:'TEXT',componentId:'AWSUI.Address'},{name:'B',columnType:'TEXT',componentId:'AWSUI.ComboBox'}]}");
        JSONObject old=base.getJSONArray("items").getJSONObject(0);
        old.put("componentSetting", "{addressType:'user',addressSetting:{filterClass:'sample.Filter'}}");
        assertThrows(McpServiceException.class,()->AddressPicker63.prepare(JSON.parseArray("[{name:'A',addressPicker:{type:'user'}}]"),base));
        old.put("componentSetting", "{addressType:'user'}");
        assertThrows(McpServiceException.class,()->AddressPicker63.prepare(JSON.parseArray("[{name:'A',addressPicker:{type:'dept'}}]"),base));
        assertThrows(McpServiceException.class,()->AddressPicker63.prepare(JSON.parseArray("[{name:'A',addressPicker:{type:'user',nameField:'B'}}]"),base));
    }
}
