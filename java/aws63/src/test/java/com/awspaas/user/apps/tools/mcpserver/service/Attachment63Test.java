package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.*;
import com.actionsoft.exception.AWSException;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Attachment63Test {
    @Test void defaultsAndNoMutation() {
        JSONObject input=JSON.parseObject("{fields:[{name:'DOC',attachment:{}}]}");
        String before=input.toJSONString();
        JSONObject item=ModelInputExpander.expandBo(input,null).model().getJSONArray("items").getJSONObject(0);
        assertEquals(before,input.toJSONString());assertEquals("AWSUI.File",item.getString("componentId"));
        assertEquals("TEXT",item.getString("columnType"));assertEquals("512",item.getString("length"));
        JSONObject settings=JSON.parseObject(item.getString("componentSetting"));
        assertEquals("1",settings.get("fileCount"));assertEquals("10",settings.get("fileMaxSize"));
    }
    @Test void existingConfig() {
        JSONObject old=Attachment63.settings(JSON.parseObject("{maxFiles:2,maxSizeMB:1,extensions:['TXT','pdf']}"),null);
        old.put("manualSort",true);JSONObject next=Attachment63.settings(JSON.parseObject("{maxFiles:3}"),old);
        assertEquals("2",old.get("fileCount"));assertEquals("3",next.get("fileCount"));assertTrue(next.getBooleanValue("manualSort"));
        assertEquals("txt,pdf",next.getJSONObject("uiSetting").getString("anyFileExtList"));
    }
    @Test void badSettings() {
        for (String spec:new String[]{"{maxFiles:0}","{maxFiles:1.2}","{maxSizeMB:-1}","{extensions:[]}","{extensions:['.txt']}","{extensions:['txt','TXT']}","{extra:1}"})
            assertThrows(McpServiceException.class,()->Attachment63.settings(JSON.parseObject(spec),null));
    }
    @Test void noImplicitConversion() {
        for (String f:new String[]{"type:'NUMBER'","componentId:'AWSUI.Text'","addressPicker:{type:'user'}","defaultValue:'x'"})
            assertThrows(McpServiceException.class,()->Attachment63.prepare(JSON.parseArray("[{name:'F',attachment:{},"+f+"}]"),null));
        assertThrows(McpServiceException.class,()->Attachment63.prepare(JSON.parseArray("[{name:'F',attachment:{}}]"),JSON.parseObject("{items:[{name:'F',componentId:'AWSUI.Text'}]}")));
    }
    @Test void digestCountsDecodedBytes() {
        byte[] bytes="MCP63 attachment sample\n".getBytes(StandardCharsets.UTF_8);
        assertEquals("8f5f58ccf80d92c5439020cd09c89ab76aebad19997678efb15f42fcdf3b16b1",AttachmentSample63.digest(new ByteArrayInputStream(bytes)).sha);
        assertEquals(bytes.length, AttachmentSample63.digest(new ByteArrayInputStream(bytes)).bytes);
        assertEquals(1048576,AttachmentSample63.digest(new ByteArrayInputStream(new byte[1048576])).bytes);
        for(int n:new int[]{0,1048577})
            assertThrows(AWSException.class,()->AttachmentSample63.digest(new ByteArrayInputStream(new byte[n])));
    }
    @Test void mixedComponentsAndMappingTargets() {
        JSONArray input = JSON.parseArray("[{name:'PROOF',attachment:{}},{name:'WHO',addressPicker:{type:'user'}}]");
        JSONArray fields = BoDisplay63.prepare(input, null);
        assertEquals("AWSUI.File", fields.getJSONObject(0).getString("componentId"));
        assertEquals("AWSUI.Address", fields.getJSONObject(1).getString("componentId"));
        input.getJSONObject(1).getJSONObject("addressPicker").put("nameField", "PROOF");
        assertThrows(McpServiceException.class,()->BoDisplay63.prepare(input, null));
    }
    @Test void existingUnknownConfigurationIsPreserved() {
        JSONArray request = JSON.parseArray("[{name:'F',attachment:{maxFiles:2}}]");
        for(String value:new String[]{"","invalid","{}","{anyFile:false}"}) {
            JSONObject base = JSON.parseObject("{items:[{name:'F',componentId:'AWSUI.File',columnType:'TEXT'}]}");
            base.getJSONArray("items").getJSONObject(0).put("componentSetting",value);
            assertThrows(McpServiceException.class,()->BoDisplay63.prepare(request,base));
        }
    }
}
