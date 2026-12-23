package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import java.util.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FormDescribe63Test {
    private final JSONArray problems=new JSONArray();
    private JSONArray layout(String html) {
        return FormLayout63.parse("<html><body>"+html+"</body></html>",new LinkedHashSet<>(Arrays.asList("A","B")),Collections.singletonList("BO_LINE"),problems);
    }
    private boolean issue(String code) {
        return problems.stream().anyMatch(v->code.equals(((JSONObject)v).get("code")));
    }
    @Test void nestedTablesPositionsSpansAndGroup() {
        JSONArray x=layout("<h3>申请信息</h3><table><tr><td><table id='table_container'>"
                +"<tr><td rowspan='2'>标签</td><td colspan='3'>[#A]</td></tr>"
                +"<tr><td style='display:none'>[#B]</td></tr></table></td></tr>"
                +"<tr><td>[#Grid1]</td></tr><tr><td>[#Actionsoft]</td></tr></table>");
        assertEquals(4,x.size());assertTrue(problems.isEmpty());
        JSONObject a=x.getJSONObject(0),b=x.getJSONObject(1);
        assertEquals("申请信息",a.getString("group")); assertEquals(2,a.getIntValue("table"));
        assertEquals(3,a.getIntValue("colSpan"));assertEquals(2,b.getIntValue("column"));assertEquals(2,b.getIntValue("row"));
        assertTrue(b.getBooleanValue("hiddenInTemplate"));assertEquals("BO_LINE",x.getJSONObject(2).get("boName"));
    }
    @Test void scriptAndCommentAreNotFields() {
        JSONArray result=layout("<script>var v='[#B]';</script><!-- [#Grid1] --><div>[#A][#A][#OLD][#Actionsoft][#Grid2]</div>");
        assertEquals(5,result.size());
        for (String code:Arrays.asList("FIELD_NOT_PLACED","GRID_NOT_PLACED","GRID_AFTER_APPROVAL","DUPLICATE_SLOT","UNKNOWN_SLOT","UNKNOWN_GRID")) assertTrue(issue(code),code);
    }
    @Test void doNotGuessBetweenForms() {
        JSONObject p=JSON.parseObject("{nodes:[{forms:[{formId:'f'},{formId:'g'}]}]}");
        assertEquals("AMBIGUOUS_FORM",assertThrows(McpServiceException.class,()->FormDescribe63.resolve("",p)).errorCode());
        assertThrows(McpServiceException.class,()->FormDescribe63.resolve("other",p));
        assertEquals("g",FormDescribe63.resolve("g",p));assertThrows(McpServiceException.class,()->FormDescribe63.resolve("",null));
        p.getJSONArray("nodes").getJSONObject(0).getJSONArray("forms").remove(1);
        assertEquals("f",FormDescribe63.resolve("",p));
    }
    @Test void rawQueryNeverReturned() {
        JSONObject data=new JSONObject();FormComponents63.local(data,"SELECT CODE, TITLE FROM BO_EU_TEST WHERE GROUP_CODE = '$CATEGORY' ORDER BY CODE",problems,"x");
        assertEquals("CATEGORY",data.get("parentField"));assertEquals("GROUP_CODE",data.get("sourceParentField"));assertFalse(data.toJSONString().contains("SELECT"));
        FormComponents63.local(data,"SELECT * FROM t JOIN other ON t.id=other.id",problems,"x");assertTrue(issue("CUSTOM_DATA_SOURCE"));
    }
    @Test void componentMappingAndMissingTargets() {
        JSONObject col=JSON.parseObject("{name:'OWNER',componentId:'AWSUI.Address',componentSetting:{addressType:'user',sourceField:'UID,USERNAME',targetField:'OWNER,MISSING'}}");
        JSONObject out=new FormComponents63(null,"offline").component(col,"BO_MAIN",Collections.singletonMap("BO_MAIN",Collections.singleton("OWNER")),new JSONObject(),problems);
        assertEquals(2,out.getJSONArray("mapping").size());assertTrue(issue("MAPPING_TARGET_MISSING"));
    }
    @Test void staleRuleTargetAndScriptConflict() {
        JSONObject item=JSON.parseObject("{ruleControl:{calcRule:[{targetField:'BO_MAIN.GONE',changeField:['BO_MAIN.QTY'],formula:'BO_MAIN.QTY*2'}]}}");
        JSONArray rules=new JSONArray();FormHooks63.rules(item,"BO_MAIN",Collections.singletonMap("BO_MAIN",Collections.singleton("QTY")),rules,problems);
        assertTrue(issue("RULE_FIELD_MISSING"));assertEquals(1,rules.size());
        JSONObject events=FormHooks63.inspect("<!-- MCP63:events:v1 broken -->",new HashMap<>(),new HashSet<>(),new ArrayList<>(),new JSONArray(),problems);
        assertTrue(issue("FORM_SCRIPT_CONFLICT"));assertTrue(events.getJSONArray("managed").isEmpty());
    }
    @Test void inlineHookIsNotExecutedOrExported() {
        JSONObject events=FormHooks63.inspect("<script>function formSave(){throw Error('PRIVATE');} window.BO_EU_X_afteredit=function(){};</script>",new HashMap<>(),new HashSet<>(),new ArrayList<>(),new JSONArray(),problems);
        assertTrue(issue("CUSTOM_SCRIPT"));assertFalse(events.toJSONString().contains("PRIVATE"));
        assertEquals(Arrays.asList("formSave","BO_EU_X_afteredit"),events.getJSONArray("other").getJSONObject(0).getJSONArray("hooks"));
    }
    @Test void unlistedIsDifferentFromHidden() {
        JSONObject p=JSON.parseObject("{nodes:[{id:'a',forms:[{formId:'f',fields:[{boDefId:'b',fieldName:'A',access:'hidden'}]}]},{id:'c',forms:[{formId:'f',fields:[]}]}]}");
        JSONArray tables=JSON.parseArray("[{boDefId:'b',boName:'BO_MAIN',fields:[{name:'A'}]}]");
        JSONObject result=FormDescribe63.permissions(p,"f",tables,problems);
        assertEquals("unlisted",result.getJSONArray("fieldDifferences").getJSONObject(0).getJSONObject("byTaskId").get("c"));
    }
    @Test void literalFieldBindingsAndGridCallback() {
        String html="<script>$('#TOTAL').on('change.page',function(){});$(document).on('blur','#TOTAL',fn);"
                +"window['BO_EU_DETAIL_rowsinserted']=function(){};</script>";
        JSONObject scripts=FormHooks63.inspect(html,new HashMap<>(),Collections.singleton("TOTAL"),new ArrayList<>(),new JSONArray(),problems);
        assertEquals(Arrays.asList("#TOTAL.change","#TOTAL.blur","BO_EU_DETAIL_rowsinserted"),
                scripts.getJSONArray("other").getJSONObject(0).getJSONArray("hooks"));
    }
    @Test void onlyPartialMainListsTriggerWarning() {
        JSONObject p=JSON.parseObject("{nodes:[{id:'a',forms:[{formId:'f',fields:[{boDefId:'b',fieldName:'A',access:'editable'}]}]}]}");
        JSONArray t=JSON.parseArray("[{boDefId:'b',boName:'MAIN',fields:[{name:'A'}]},{boDefId:'l',grid:true,boName:'LINE',fields:[{name:'X'}]}]");
        FormDescribe63.permissions(p,"f",t,problems);assertTrue(problems.isEmpty());
        t.getJSONObject(0).getJSONArray("fields").add(JSON.parseObject("{name:'B'}"));
        FormDescribe63.permissions(p,"f",t,problems);assertTrue(issue("MAIN_PERMISSION_GAP"));
    }
}
