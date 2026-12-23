package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Choice63Test {
    private static final String PAIRS="options:[{code:'N',label:'普通'},{code:'HH',label:'紧急'}]";
    private JSONObject expand(String spec) {
        JSONObject input=JSON.parseObject("{fields:[{name:'F',"+spec+"}]}");
        String before=input.toJSONString();
        JSONObject result=ModelInputExpander.expandBo(input,null).model().getJSONArray("items").getJSONObject(0);
        assertEquals(before,input.toJSONString());
        return result;
    }
    @Test void classicDictShape() {
        JSONObject item=expand("choice:{dictKey:'test.modeling.category'}");
        assertEquals("AWSUI.ComboBox",item.getString("componentId"));
        assertEquals("TEXT",item.getString("columnType"));
        assertEquals("128",item.getString("length"));
        JSONObject config=JSON.parseObject(item.getString("componentSetting"));
        assertEquals("dictKey",config.getString("dataType"));
        assertFalse(config.getBooleanValue("isAdvance"));
        assertEquals("test.modeling.category",config.getString("dictKey"));
    }
    @Test void radioDefaultAndLabels() {
        JSONObject item=expand("defaultValue:'N',choice:{type:'radio',"+PAIRS+"}");
        assertEquals("AWSUI.RadioGroups",item.getString("componentId"));
        assertEquals("N",item.getString("defaultValue"));
        JSONObject config=JSON.parseObject(item.getString("componentSetting"));
        assertEquals("N:普通|HH:紧急",config.getString("data"));
        assertEquals(false,config.get("readonlyDisplayAll"));
    }
    @Test void checkboxJoinedCodes() {
        JSONObject item=expand("defaultValue:'N,HH',choice:{type:'checkbox',"+PAIRS+"}");
        assertEquals("AWSUI.CheckboxGroups",item.getString("componentId"));
        assertEquals("512",item.getString("length"));
        JSONObject config=JSON.parseObject(item.getString("componentSetting"));
        assertEquals(",",config.getString("separator"));
        assertEquals(true,config.get("multiple"));
    }
    @Test void invalidSourceAndEncoding() {
        for(String spec:new String[]{"", "type:'bad',"+PAIRS,PAIRS+",dictKey:'a'", "options:[]", "dictKey:' '","options:[{code:'N',label:'A'},{code:'N',label:'B'}]", "options:[{code:'X',label:'中|文'}]", "options:[{code:'X',label:'中:文'}]", "sourceBo:'BO_EU_X',codeField:'K',labelField:'V',parent:'F'", "dictKey:'a',sql:'x'"})
            assertThrows(McpServiceException.class,()->expand("choice:{"+spec+"}"),spec);
    }
    @Test void rejectConflictingFieldsAndShortValues() {
        for(String field:new String[]{"defaultValue:'普通'","defaultValue:'N,N'","length:'3'","componentId:'AWSUI.Text'","attachment:{}","type:'NUMBER'","addressPicker:{type:'user'}"})
            assertThrows(McpServiceException.class,()->expand(field+",choice:{type:'checkbox',"+PAIRS+"}"),field);
        assertThrows(McpServiceException.class,()->expand("defaultValue:'N,HH',choice:{"+PAIRS+"}"));
    }
    @Test void updatePreservesOtherColumnsAndRejectsCustomControls() {
        JSONObject original=expand("choice:{"+PAIRS+"}");
        JSONObject base=JSON.parseObject("{items:[{name:'OTHER',columnType:'TEXT',title:'保留'}]}");
        base.getJSONArray("items").add(original);
        JSONObject update=JSON.parseObject("{fields:[{name:'F',choice:{"+PAIRS+"}}]}");
        JSONArray out=ModelInputExpander.expandBo(update,base).model().getJSONArray("items");
        assertEquals(base.getJSONArray("items").get(0),out.get(0));
        original.put("componentSetting","{dataType:'sampleText',isAdvance:true}");
        assertThrows(McpServiceException.class,()->ModelInputExpander.expandBo(update,base));
    }
}
