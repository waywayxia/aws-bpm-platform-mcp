package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;
import java.io.IOException;
import java.io.StringReader;
import java.util.*;
import java.util.regex.*;

/** Physical PC template order, with coordinates local to each nested table. */
final class FormLayout63 extends HTMLEditorKit.ParserCallback {
    private static final Pattern SLOT=Pattern.compile("\\[#([A-Za-z_][A-Za-z0-9_.-]*)\\]");
    private static final Pattern HIDDEN=Pattern.compile("(?i)(?:display\\s*:\\s*none|visibility\\s*:\\s*hidden)\\b");
    private static final class Table {
        final int index;
        final String id;
        final Map<Integer,Integer> occupied=new HashMap<>();
        int row,col,next,colspan=1,rowspan=1;
        boolean inCell;
        Table(int index,String id) {this.index=index;this.id=id;}
        void cell(MutableAttributeSet a) {
            inCell=true;col=next;
            colspan=span(a,HTML.Attribute.COLSPAN);rowspan=span(a,HTML.Attribute.ROWSPAN);
            while (occupied.getOrDefault(col,0)>=Math.max(1,row)) col++;
            next=col+colspan;
            if (rowspan>1) for(int i=col;i<next;i++) occupied.put(i,row+rowspan-1);
        }
    }
    private final Deque<Table> tables=new ArrayDeque<>();
    private final Deque<Boolean> hidden=new ArrayDeque<>();
    private final Set<String> fields;
    private final List<String> grids;
    private final Map<String,Integer> seen=new LinkedHashMap<>();
    private final JSONArray layout=new JSONArray(),issues;
    private final StringBuilder heading=new StringBuilder();
    private String group="",headingTag="";
    private int tableCount,ignored;
    private boolean approval;

    private FormLayout63(Set<String> fields,List<String> grids,JSONArray issues) {
        this.fields=fields;this.grids=grids;this.issues=issues;
    }
    static JSONArray parse(String html,Set<String> fields,List<String> grids,JSONArray issues) {
        FormLayout63 parser=new FormLayout63(fields,grids,issues);
        try { new ParserDelegator().parse(new StringReader(html),parser,true); }
        catch (IOException e) {throw new McpServiceException("INVALID_FORM_LAYOUT","无法解析 PC 表单模板",e);}
        parser.finish(); return parser.layout;
    }
    private static int span(MutableAttributeSet a,HTML.Attribute key) {
        try {return Math.min(512,Math.max(1,Integer.parseInt(String.valueOf(a.getAttribute(key)))));}
        catch(NumberFormatException e) {return 1;}
    }
    private static String attr(MutableAttributeSet a,Object key) {
        Object v=a.getAttribute(key);return v==null?"":v.toString();
    }
    private boolean invisible(MutableAttributeSet a) {
        return Boolean.TRUE.equals(hidden.peek()) || a.isDefined("hidden") || HIDDEN.matcher(attr(a,HTML.Attribute.STYLE)).find();
    }
    @Override public void handleStartTag(HTML.Tag tag,MutableAttributeSet a,int pos) {
        hidden.push(invisible(a));
        if (tag==HTML.Tag.SCRIPT || tag==HTML.Tag.STYLE || tag==HTML.Tag.HEAD) ignored++;
        if (tag==HTML.Tag.TABLE) tables.push(new Table(++tableCount,attr(a,HTML.Attribute.ID)));
        if (!tables.isEmpty()) {
            Table t=tables.peek();
            if (tag==HTML.Tag.TR) {t.row++;t.next=1;t.inCell=false;}
            if (tag==HTML.Tag.TD || tag==HTML.Tag.TH) t.cell(a);
        }
        if (tag.toString().matches("h[1-6]") || tag==HTML.Tag.CAPTION || (tag==HTML.Tag.TH && span(a,HTML.Attribute.COLSPAN)>1)
                || attr(a,HTML.Attribute.CLASS).matches("(?i).*(?:group-title|groupTitle|section-title|aws-form-ux-group).*")) startHeading(tag.toString());
    }
    @Override public void handleEndTag(HTML.Tag tag,int pos) {
        if (tag.toString().equals(headingTag)) endHeading();
        if (tag==HTML.Tag.TABLE && !tables.isEmpty()) tables.pop();
        if ((tag==HTML.Tag.TD || tag==HTML.Tag.TH) && !tables.isEmpty()) tables.peek().inCell=false;
        if (tag==HTML.Tag.SCRIPT || tag==HTML.Tag.STYLE || tag==HTML.Tag.HEAD) ignored--;
        if (!hidden.isEmpty()) hidden.pop();
    }
    @Override public void handleSimpleTag(HTML.Tag tag,MutableAttributeSet a,int pos) {
        if ("legend".equalsIgnoreCase(tag.toString())) {
            if (a.isDefined(HTML.Attribute.ENDTAG)) endHeading();else startHeading("legend");
        }
    }
    private void startHeading(String name) {heading.setLength(0);headingTag=name;}
    private void endHeading() {
        String label=heading.toString().trim();headingTag="";
        if (!label.isEmpty() && !SLOT.matcher(label).find()) group=label.substring(0,Math.min(label.length(),120));
    }
    @Override public void handleText(char[] chars,int pos) {
        if (ignored>0) return;
        if (!headingTag.isEmpty() && heading.length()<120) heading.append(chars);
        Matcher m=SLOT.matcher(new String(chars));
        while(m.find()) {
            String key=m.group(1);
            if (key.equals("AWSImport") || key.equals("AWSUIImport")) continue;
            JSONObject cell=new JSONObject(true);cell.put("slot",key);
            if (!group.isEmpty()) cell.put("group",group);
            if (!tables.isEmpty() && tables.peek().inCell) {
                Table t=tables.peek();cell.put("table",t.index);if (!t.id.isEmpty()) cell.put("tableId",t.id);
                cell.put("row",t.row);cell.put("column",t.col);cell.put("colSpan",t.colspan);cell.put("rowSpan",t.rowspan);
            }
            if (Boolean.TRUE.equals(hidden.peek())) cell.put("hiddenInTemplate",true);
            if ("Actionsoft".equals(key)) {cell.put("kind","approval");approval=true;}
            else if (key.matches("Grid[0-9]+")) {
                int n=key.length()>10?0:Integer.parseInt(key.substring(4));cell.put("kind","grid");
                if (n>0 && n<=grids.size()) cell.put("boName",grids.get(n-1));
                else issue("UNKNOWN_GRID",key,"子表占位符没有对应数据源");
                if (approval) issue("GRID_AFTER_APPROVAL",key,"子表应放在审批记录之前");
            } else if (fields.contains(key)) cell.put("kind","field");
            else {cell.put("kind","unknown");issue("UNKNOWN_SLOT",key,"未匹配主表字段或已知系统占位符");}
            if (seen.merge(key,1,Integer::sum)==2) issue("DUPLICATE_SLOT",key,"占位符重复");
            layout.add(cell);
        }
    }
    private void finish() {
        if (layout.isEmpty()) {issue("CUSTOM_LAYOUT","pc","未找到标准模板占位符，请查自定义布局");return;}
        for (String field:fields) if (!seen.containsKey(field)) issue("FIELD_NOT_PLACED",field,"主表字段没有标准占位符，请核对是否有意不展示");
        for (int i=1;i<=grids.size();i++) if (!seen.containsKey("Grid"+i)) issue("GRID_NOT_PLACED","Grid"+i,"子表已绑定但未定位到占位符");
        if (!approval) issue("NO_APPROVAL_SLOT","Actionsoft","未找到审批记录占位符，请结合表单用途确认");
    }
    private void issue(String code,String key,String message) { FormDescribe63.issue(issues,code,key,message); }
}
