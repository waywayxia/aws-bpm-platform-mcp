package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class ModelReadbackTest {
    @Test
    void numericCompletionConditionIsComparedByValue() {
        JSONObject d=process("group", "title", "5000", "creator", "form");
        JSONObject attr=d.getJSONObject("elements").getJSONObject("user").getJSONArray("dataAttributes").getJSONObject(0);
        JSONObject other=JSON.parseObject(d.toJSONString());
        JSONObject actual=other.getJSONObject("elements").getJSONObject("user").getJSONArray("dataAttributes").getJSONObject(0);
        attr.put("value", JSON.parseObject("{completionCondition:1}"));
        actual.put("value",JSON.parseObject("{completionCondition:1.0}"));
        assertTrue(ProcessReadback.verify(d,other,false,new ArrayList<>()));
        actual.put("value",JSON.parseObject("{completionCondition:0.9}"));
        assertFalse(ProcessReadback.verify(d,other,false,new ArrayList<>()));
    }

    @Test
    void listenerGroupsCanMoveButSameEventOrderAndClassesMustMatch() {
        JSONObject expected = process("group", "title", "5000", "creator", "form");
        JSONObject actual = process("group", "title", "5000", "creator", "form");
        JSONArray events = JSON.parseArray("[{event:'A',clazz:'a.One'},{event:'B',clazz:'a.Two'},{event:'A',clazz:'a.Three'}]");
        expected.getJSONObject("processProperties").put("executionListeners",events);
        JSONArray reordered = new JSONArray(); reordered.add(events.get(1));reordered.add(events.get(0));reordered.add(events.get(2));
        actual.getJSONObject("processProperties").put("executionListeners",reordered);
        assertTrue(ProcessReadback.verify(expected,actual,false,new ArrayList<>()));
        java.util.Collections.swap(reordered,1,2);
        assertFalse(ProcessReadback.verify(expected,actual,false,new ArrayList<>()));
        reordered.remove(1);
        assertFalse(ProcessReadback.verify(expected,actual,false,new ArrayList<>()));
    }

    @Test
    void processAcceptsDesignerEncodingAndGeneratedValues() {
        JSONObject expected = process("临时分组", "部门审批", "5000", "creator", "form-1");
        JSONObject actual = process("平台分组", "%u90E8%u95E8%u5BA1%u6279", "5000", "creator", "form-1");
        actual.put("uuid", "designer-uuid");
        actual.getJSONObject("processProperties").put("versionStatus", 0);
        List<String> errors = new ArrayList<>();
        assertTrue(ProcessReadback.verify(expected, actual, true, errors), errors.toString());
    }

    @Test
    void readableProcessWithStaleNodeRouteConditionOrFormFailsVerification() {
        JSONObject expected = process("流程分组", "部门复核", "6000", "deptLeader", "form-2");
        JSONObject actual = process("流程分组", "部门审批", "5000", "creator", "form-1");
        List<String> errors = new ArrayList<>();
        assertFalse(ProcessReadback.verify(expected, actual, false, errors));
        for (String path : Arrays.asList("elements.user.title", "elements.user.AWSProperties.routeClazzName",
                "elements.link.AWSProperties.conditionItem[0].compareValue", "elements.user.AWSProperties.formSets[0].formId")) {
            assertTrue(errors.stream().anyMatch(error -> error.endsWith(path)), errors.toString());
        }
    }

    @Test
    void boPatchPreservesOtherFieldsAndVerifiesChanges() {
        JSONArray existing = JSON.parseArray("[{\"FIELD_NAME\":\"KEEP\",\"FIELD_TYPE\":\"NUMBER\",\"FIELD_LENGTH\":\"12\","
                + "\"FIELD_TITLE\":\"金额\",\"ISCOPY\":false,\"rowid\":\"original\"}]");
        JSONArray patch = JSON.parseArray("[{\"name\":\"NEW_NOTE\",\"title\":\"备注\",\"columnType\":\"string\"}]");
        JSONArray saved = BoReadback.merge(existing, patch);
        assertEquals(2, saved.size());
        assertEquals(existing.getJSONObject(0), saved.getJSONObject(0));
        assertEquals("TEXT", saved.getJSONObject(1).getString("FIELD_TYPE"));
        BoReadback.guardData(existing, saved, 12);

        JSONArray actual = JSON.parseArray("[{\"name\":\"KEEP\",\"columnType\":\"NUMBER\",\"length\":\"12\",\"title\":\"金额\"}]");
        List<String> errors = new ArrayList<>();
        assertFalse(BoReadback.verifyFields(saved, actual, errors));
        assertTrue(errors.get(0).contains("fields.NEW_NOTE"), errors.toString());
    }

    @Test
    void nonemptyBoRejectsATypeChange() {
        JSONArray existing = JSON.parseArray("[{\"FIELD_NAME\":\"AMOUNT\",\"FIELD_TYPE\":\"NUMBER\",\"FIELD_LENGTH\":\"12\"}]");
        JSONArray desired = BoReadback.merge(existing, JSON.parseArray("[{\"name\":\"AMOUNT\",\"type\":\"TEXT\"}]"));
        assertEquals("BO_DATA_MIGRATION_REQUIRED",
                assertThrows(McpServiceException.class, () -> BoReadback.guardData(existing, desired, 1)).errorCode());
    }

    private static JSONObject process(String group, String title, String threshold, String route, String formId) {
        JSONObject define = new JSONObject(true);
        JSONObject props = new JSONObject(true);
        props.put("processGroupId", group);
        props.put("versionStatus", 0);
        define.put("processProperties", props);
        define.put("elements", new JSONObject(true));

        JSONObject node = new JSONObject(true);
        node.put("title", title);
        node.put("type", "Node");
        JSONObject task = new JSONObject(true);
        task.put("name", title);
        task.put("routeClazzName", route);
        JSONObject binding = new JSONObject(true);
        binding.put("formId", formId);
        JSONArray forms = new JSONArray();
        forms.add(binding);
        task.put("formSets", forms);
        node.put("dataAttributes", attributes(task));
        define.getJSONObject("elements").put("user", node);

        JSONObject link = new JSONObject(true);
        link.put("type", "Linker");
        JSONObject linkProperties = new JSONObject(true);
        JSONObject condition = new JSONObject(true);
        condition.put("compareValue", threshold);
        JSONArray conditions = new JSONArray();
        conditions.add(condition);
        linkProperties.put("conditionItem", conditions);
        link.put("dataAttributes", attributes(linkProperties));
        define.getJSONObject("elements").put("link", link);
        return define;
    }

    private static JSONArray attributes(JSONObject props) {
        JSONObject attribute = new JSONObject(true);
        attribute.put("name", "AWSProperties");
        attribute.put("value", ProcessDefineBuilder.urlEncode(props.toJSONString()));
        JSONArray attributes = new JSONArray();
        attributes.add(attribute);
        return attributes;
    }
}
