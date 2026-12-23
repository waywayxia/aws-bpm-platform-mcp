package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AddressPicker7Test {
    @Test void noCrossBoComponentLeak() {
        var base=JSON.parseObject("{formConfig:{boDefName:'BO_OTHER',fields:[{fieldName:'CATEGORY',componentId:'AWSUI.ComboBox',componentSetting:{dataSource:{type:'KEYDICT',keydict:'other'}}}]}}");
        var input=JSON.parseObject("{title:'选择',boName:'BO_EU_NEW',fields:[{name:'CATEGORY',type:'TEXT'},{name:'U',addressPicker:{type:'user'}},{name:'D',addressPicker:{type:'dept'}}]}");
        var fc=FormDefineBuilder.build("app","cat",null,input,base,null).define().getJSONObject("formConfig");
        var f=fc.getJSONArray("fields");assertEquals("AWSUI.Text",f.getJSONObject(0).getString("componentId"));
        assertFalse(f.toJSONString().contains("KEYDICT"));assertEquals("BO_EU_NEW.U",AddressPicker7.qualified(fc,"BO_EU_NEW","U"));
        assertEquals("AWSUI.AddressDepartment",f.getJSONObject(2).getString("componentId"));
        for(String name:List.of("CATEGORY","D","MISSING"))assertThrows(McpServiceException.class,()->AddressPicker7.qualified(fc,"BO_EU_NEW",name));
        f.getJSONObject(1).getJSONObject("componentSetting").put("choiceType","multiple");
        assertThrows(McpServiceException.class,()->AddressPicker7.qualified(fc,"BO_EU_NEW","U"));
    }
    @Test void invalidSpec() {
        for(String field:List.of("{addressPicker:{type:'team'}}","{addressPicker:{type:'user',multiple:'false'}}","{type:'NUMBER',addressPicker:{type:'user'}}","{component:'Text',addressPicker:{type:'user'}}"))
            assertThrows(McpServiceException.class,()->AddressPicker7.component(JSON.parseObject(field)));
    }
    @Test void parentCodesAndNativeFilter() {
        var req=JSON.parseObject("{dictKey:'test',name:'demo',items:[{code:'A1',name:'a',parentCode:'A'}]}");
        var def=KeyDictionaryService.normalize("app",req);
        assertEquals("A",def.getJSONArray("items").getJSONObject(0).getString("extText1"));
        var children=KeyDictionaryService.normalizeRead(JSON.parseArray("[{ITEMNO:'A1',CNNAME:'a',ORDERINDEX:10,ISACTIVE:1,EXTTEXT1:'A'}]"));
        assertTrue(KeyDictionaryService.sameItems(def.getJSONArray("items"),children));
        var ds=new JSONObject();var cfg=new JSONObject();var parents=JSON.parseArray("[{code:'A'}]");
        FormDictionaryService.cascade(cfg,ds,"CATEGORY",parents,children);
        assertEquals("$[CATEGORY]",ds.getString("filterValue"));assertEquals("EXTTEXT1",ds.getString("filterField"));
        children.getJSONObject(0).put("parentCode","B");assertFalse(KeyDictionaryService.sameItems(def.getJSONArray("items"),children));
        assertThrows(McpServiceException.class,()->FormDictionaryService.cascade(cfg,ds,"CATEGORY",parents,children));
    }
}
