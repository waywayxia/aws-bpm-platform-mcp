package com.awspaas.user.apps.tools.mcpserver.service;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class FormTemplateEditorTest {
    private static final String SCRIPT = "<script>window.example = '<tr>template</tr>';</script>";
    private static final String FIELDS = "<tr id='aws-form-formcontent'><td><table id='table_container'>"
            + "<colgroup><col class=\"awsui-ux-title\"/><col style=\"width:100.0%\"/></colgroup><tbody>"
            + "<tr>" + field("APPLICANT", "申请人") + "</tr>"
            + "<tr>" + field("AMOUNT", "报销金额") + "</tr>"
            + "<tr>" + field("REASON", "报销事由") + "</tr>"
            + "</tbody></table></td></tr>";
    private static final String APPROVAL = "<tr class='aws-form-bottom'><td>[#Actionsoft]</td></tr>";
    private static final String GRID1 = grid("Grid1");
    private static final String GRID2 = grid("Grid2");

    @Test void addsKnownFieldsOnceAndPreservesTheRest() {
        String original=form(FIELDS+GRID1+APPROVAL);
        com.alibaba.fastjson.JSONArray layout=com.alibaba.fastjson.JSON.parseArray("[['APPLICANT','AMOUNT'],['CONTRACT_NO','CONTRACT_AMT'],['REASON']]");
        java.util.Map<String,String> fields=new java.util.LinkedHashMap<>();
        fields.put("CONTRACT_NO","合同编号 <编号>");fields.put("CONTRACT_AMT","合同金额");
        String next=FormTemplateEditor.withRows(original,layout,fields);
        assertTrue(next.contains("合同编号 &lt;编号&gt;"));assertTrue(next.contains("[#CONTRACT_NO]"));
        assertTrue(next.contains(SCRIPT));assertTrue(next.contains(GRID1+APPROVAL));
        assertEquals(next,FormTemplateEditor.withRows(next,layout,fields));
        assertThrows(McpServiceException.class,()->FormTemplateEditor.withRows(original,layout));
        for(String rows:new String[]{"[['APPLICANT','AMOUNT'],['CONTRACT_NO','CONTRACT_AMT']]",
                "[['APPLICANT','AMOUNT'],['CONTRACT_NO','CONTRACT_NO'],['REASON']]","[['APPLICANT','AMOUNT'],['REASON']]"})
            assertThrows(McpServiceException.class,()->FormTemplateEditor.withRows(original,com.alibaba.fastjson.JSON.parseArray(rows),fields));
        assertThrows(McpServiceException.class,()->FormTemplateEditor.withRows(original+"[#CONTRACT_NO]",layout,fields));
    }

    @Test
    void editsLabelAndLayoutWithoutChangingDataSlotsOrOtherSections() {
        String html = form(FIELDS + GRID1 + APPROVAL);
        String updated = FormTemplateEditor.update(html, Collections.singletonMap("AMOUNT", "金额 <元> & [含税]"), 2);
        assertTrue(updated.contains("金额 &lt;元&gt; &amp; &#91;含税&#93;"));
        assertTrue(updated.contains("[#APPLICANT]</td><td class='awsui-ux-title'><label for='AMOUNT'"));
        assertTrue(updated.contains("[#REASON]</td><td colspan=\"2\"></td></tr>"));
        assertTrue(updated.contains(SCRIPT));
        assertTrue(updated.contains(GRID1 + APPROVAL));
        assertEquals(updated, FormTemplateEditor.update(updated, Collections.emptyMap(), 2));
        String oneColumn = FormTemplateEditor.update(updated, Collections.emptyMap(), 1);
        assertTrue(oneColumn.contains("[#APPLICANT]</td></tr><tr>"));
        assertTrue(oneColumn.contains("[#AMOUNT]</td></tr><tr>"));
        assertFalse(oneColumn.contains("colspan=\"2\"></td>"));
    }

    @Test
    void insertsEachSubgridOnceInOrderBeforeApproval() {
        String withGrid = FormTemplateEditor.placeGrid(form(FIELDS + APPROVAL), "Grid1", GRID1);
        String withTwo = FormTemplateEditor.placeGrid(withGrid, "Grid2", GRID2);
        assertTrue(withTwo.contains(FIELDS + GRID1 + "\n" + GRID2 + "\n" + APPROVAL));
        assertEquals(withTwo, FormTemplateEditor.placeGrid(withTwo, "Grid1", GRID1));
        assertEquals(withTwo, FormTemplateEditor.placeGrid(withTwo, "Grid2", GRID2));
    }

    @Test
    void repositionsLateDefaultGridAndReportsAmbiguousLayout() {
        String moved = FormTemplateEditor.placeGrid(form(FIELDS + APPROVAL + GRID1), "Grid1", GRID1);
        assertTrue(moved.contains(FIELDS + GRID1 + "\n" + APPROVAL));
        assertFalse(moved.contains(APPROVAL + GRID1));
        assertThrows(McpServiceException.class,
                () -> FormTemplateEditor.placeGrid(form(FIELDS + GRID1 + APPROVAL + GRID1), "Grid1", GRID1));
        assertThrows(McpServiceException.class, () -> FormTemplateEditor.update(form(FIELDS),
                Collections.singletonMap("MISSING", "不存在的字段"), null));
    }

    @Test
    void refusesToRegroupCustomRows() {
        String html = form(FIELDS.replace("<tr><td", "<tr class='custom'><td"));
        assertThrows(McpServiceException.class, () -> FormTemplateEditor.update(html, Collections.emptyMap(), 2));
    }

    @Test
    void verificationReportsSavedTemplateWithOldLabelAndLayout() {
        List<String> errors = new ArrayList<>();
        ReadbackReport report = new ReadbackReport("FORM", errors);
        FormTemplateEditor.verifyFields(form(FIELDS + APPROVAL), Collections.singletonMap("AMOUNT", "新金额标签"), 2, report);
        assertFalse(report.verified());
        assertTrue(errors.stream().anyMatch(error -> error.endsWith("template.pc.fields.AMOUNT.label")));
        assertTrue(errors.stream().anyMatch(error -> error.endsWith("template.pc.layoutColumns")));
    }

    private static String form(String rows) {
        return "<!doctype html><html><head>" + SCRIPT + "</head><body>"
                + "<form><table id='aws-form-maintable'>" + rows + "</table></form></body></html>";
    }

    private static String field(String name, String label) {
        return "<td class='awsui-ux-title'><label for='" + name + "'>" + label + "</label></td>"
                + "<td class='aws-form-ux-content'>[#" + name + "]</td>";
    }

    private static String grid(String key) {
        return "<tr><td colspan=\"2\" class=\"aws-form-ux-gridbg\"><div class=\"aws-form-ux-grid\" border=\"0\">[#"
                + key + "]</div></td></tr>";
    }
}
