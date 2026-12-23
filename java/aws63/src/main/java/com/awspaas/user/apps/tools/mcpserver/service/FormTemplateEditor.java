package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSONArray;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.swing.text.AttributeSet;
import javax.swing.text.MutableAttributeSet;
import javax.swing.text.html.HTML;
import javax.swing.text.html.HTMLEditorKit;
import javax.swing.text.html.parser.ParserDelegator;

/** Edits the generated 6.3 template using source offsets so unrelated HTML and scripts survive. */
final class FormTemplateEditor {
    private static final String APPROVAL = "[#Actionsoft]";
    private static final Pattern GRID_SLOT = Pattern.compile("\\[#Grid[1-9][0-9]*\\]");
    private static final Pattern COLUMN = Pattern.compile("(?i)<col(?:\\s|/|>)");
    private static final Pattern TAG_END = Pattern.compile("\"[^\"]*\"|'[^']*'|>");
    private static final List<String> TAGS = Arrays.asList("table", "tr", "td", "colgroup", "label");

    private FormTemplateEditor() {
    }

    static String update(String html, Map<String, String> labels, Integer columns) {
        if (!labels.isEmpty()) {
            Template template = new Template(html);
            for (Map.Entry<String, String> field : labels.entrySet()) {
                String name = field.getKey();
                List<Element> matches = new ArrayList<>();
                for (Element label : template.elements) {
                    if ("label".equals(label.tag) && name.equalsIgnoreCase(label.attribute("for"))) {
                        matches.add(label);
                    }
                }
                if (matches.size() != 1 || !html.contains("[#" + name + "]")) {
                    throw new McpServiceException("FORM_FIELD_NOT_FOUND", "模板中找不到唯一的字段标签: " + name);
                }
                Element label = matches.get(0);
                if (template.inner(label).contains("<")) {
                    throw unsupported("字段 " + name + " 的标签含自定义 HTML，可用 form.source 修改");
                }
                template.edit(label.openEnd, label.close, escapeLabel(field.getValue()));
            }
            html = template.edited();
        }
        return columns == null ? html : withColumns(html, columns);
    }

    static void verifyFields(String html, Map<String, String> expected, int columns, ReadbackReport report) {
        Template template = new Template(html);
        Element fields = template.table("table_container");
        String source = template.inner(fields);
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            String marker = "[#" + entry.getKey() + "]";
            if (!source.contains(marker) || source.indexOf(marker) != source.lastIndexOf(marker)) {
                report.mismatch("template.pc.fields." + entry.getKey());
                continue;
            }
            if (entry.getValue().isEmpty()) {
                continue;
            }
            String label = "";
            for (Element element : template.elements) {
                if ("label".equals(element.tag) && entry.getKey().equalsIgnoreCase(element.attribute("for"))
                        && element.start > fields.openEnd && element.end < fields.close) {
                    label = org.apache.commons.lang.StringEscapeUtils.unescapeHtml(template.inner(element).trim());
                    break;
                }
            }
            report.check("template.pc.fields." + entry.getKey() + ".label", entry.getValue(), label);
        }
        List<Element> groups = template.children(fields, "colgroup");
        int count = 0;
        if (groups.size() == 1) {
            Matcher matcher = COLUMN.matcher(template.inner(groups.get(0)));
            while (matcher.find()) {
                count++;
            }
        }
        report.check("template.pc.layoutColumns", columns * 2, count);
    }

    static String withRows(String html, JSONArray rows) {
        return withRows(html,rows,java.util.Collections.emptyMap());
    }

    static String withRows(String html, JSONArray rows, Map<String,String> additions) {
        int width = 0;
        if (rows.isEmpty()) throw unsupported("layoutRows不能为空");
        for (Object v : rows) {
            if (!(v instanceof JSONArray) || ((JSONArray)v).isEmpty() || ((JSONArray)v).size() > 3)
                throw unsupported("每行须有1至3个字段名");
            width = Math.max(width, ((JSONArray)v).size());
        }
        return regroup(html, width, rows, additions);
    }

    private static String withColumns(String html, int columns) {
        return regroup(html, columns, null, java.util.Collections.emptyMap());
    }

    private static String regroup(String html, int columns, JSONArray requested, Map<String,String> additions) {
        Template template = new Template(html);
        Element main = template.table("aws-form-maintable");
        Element fields = template.table("table_container");
        if (fields.parent == null || fields.parent.parent == null || fields.parent.parent.parent != main
                || !"aws-form-formcontent".equals(fields.parent.parent.attribute("id"))) {
            throw unsupported("无法定位标准主表字段区，可用 form.source 修改布局");
        }
        List<Element> rows = template.children(fields, "tr");
        List<Element> colgroups = template.children(fields, "colgroup");
        if (rows.isEmpty() || colgroups.size() != 1) {
            throw unsupported("主表没有标准列结构，可用 form.source 修改布局");
        }
        List<String> cells = new ArrayList<>();
        int previousEnd = rows.get(0).start;
        for (Element row : rows) {
            if (!"<tr>".equalsIgnoreCase(html.substring(row.start, row.openEnd))
                    || !html.substring(previousEnd, row.start).trim().isEmpty()) {
                throw unsupported("主表包含自定义行，可用 form.source 修改布局");
            }
            List<Element> rowCells = template.children(row, "td");
            int cellEnd = row.openEnd;
            int cellIndex = 0;
            for (Element cell : rowCells) {
                if (!html.substring(cellEnd, cell.start).trim().isEmpty()) {
                    throw unsupported("主表行包含自定义内容，可用 form.source 修改布局");
                }
                cellEnd = cell.end;
                if (cellIndex % 2 == 0 && cell == rowCells.get(rowCells.size() - 1)
                        && cell.attribute("colspan").matches("[246]") && template.inner(cell).trim().isEmpty()) {
                    continue;
                }
                String css = cellIndex % 2 == 0 ? "awsui-ux-title" : "aws-form-ux-content";
                String owned = " data-mcp63-span=\"1\" colspan=\"" + cell.attribute("colspan") + "\"";
                String original = html.substring(cell.start, cell.end);
                if (cellIndex % 2 == 1 && "1".equals(cell.attribute("data-mcp63-span"))
                        && cell.attribute("colspan").matches("[35]") && html.substring(cell.start,cell.openEnd).endsWith(owned+">")) {
                    if (!cell.hasClass(css) || !cell.attribute("rowspan").isEmpty()) throw unsupported("受管跨列结构已改变");
                    cells.add(original.substring(0,cell.openEnd-cell.start-1-owned.length()) + original.substring(cell.openEnd-cell.start-1));
                    cellIndex++;
                    continue;
                }
                if (!cell.hasClass(css) || !cell.attribute("rowspan").isEmpty()
                        || !cell.attribute("colspan").isEmpty()) {
                    throw unsupported("主表包含非标准单元格，可用 form.source 修改布局");
                }
                cells.add(html.substring(cell.start, cell.end));
                cellIndex++;
            }
            if (cellIndex == 0 || cellIndex % 2 != 0 || !html.substring(cellEnd, row.close).trim().isEmpty()) {
                throw unsupported("主表标签和控件无法配对，可用 form.source 修改布局");
            }
            previousEnd = row.end;
        }
        StringBuilder cols = new StringBuilder();
        String width = columns == 3 ? "33.3333" : columns == 2 ? "50.0" : "100.0";
        for (int i = 0; i < columns; i++) {
            cols.append("<col class=\"awsui-ux-title\"/><col style=\"width:").append(width).append("%\"/>");
        }
        StringBuilder body = new StringBuilder();
        int cellsPerRow = columns * 2;
        if (requested != null) {
            Map<String,String[]> pairs = new LinkedHashMap<>();
            for (int i=0; i<cells.size(); i+=2) {
                String left=cells.get(i), right=cells.get(i+1);
                Matcher slot=Pattern.compile("\\[#([A-Z_][A-Z0-9_]*)\\]").matcher(right);
                if (!slot.find()) throw unsupported("主表控件缺少标准占位符");
                String name=slot.group(1);
                if (slot.find() || !Pattern.compile("(?i)<label\\s+[^>]*?\\bfor=['\"]"+name+"['\"]").matcher(left).find()
                        || pairs.put(name,new String[]{left,right})!=null) throw unsupported("主表字段标签或占位符不唯一："+name);
            }
            for (Map.Entry<String,String> field : additions.entrySet()) {
                String name=field.getKey();
                if (!name.matches("[A-Z_][A-Z0-9_]{0,127}")) throw unsupported("新增字段名不合法");
                String marker="[#"+name+"]";
                if (pairs.containsKey(name)) {
                    if (html.indexOf(marker)!=html.lastIndexOf(marker)) throw unsupported("重复字段占位符："+name);
                    continue; // same request: retain the current label, HTML and existing control
                }
                if (html.contains(marker)) throw unsupported("字段占位符在主表区域外："+name);
                for (Element el:template.elements) if ("label".equals(el.tag) && name.equalsIgnoreCase(el.attribute("for")))
                    throw unsupported("已有同名标签："+name);
                pairs.put(name,new String[]{"<td class='awsui-ux-title'><label for='"+name+"' class='aws-form-ux-label'>"
                        +escapeLabel(field.getValue())+"</label></td>","<td class='aws-form-ux-content'>"+marker+"</td>"});
            }
            for (Object value:requested) {
                JSONArray line=(JSONArray)value; body.append("<tr>");
                for(int i=0;i<line.size();i++) {
                    String key=String.valueOf(line.get(i)).toUpperCase(Locale.ROOT);
                    String[] pair=pairs.remove(key);
                    if(pair==null) throw unsupported("字段不存在或重复："+key);
                    int span=1+(i==line.size()-1?2*(columns-line.size()):0);
                    String right=pair[1];
                    if (span>1) {
                        int close=right.indexOf('>');
                        if(close<0 || right.substring(0,close).contains("data-mcp63-span"))throw unsupported("单元格结构不支持跨列");
                        right=right.substring(0,close)+" data-mcp63-span=\"1\" colspan=\""+span+"\""+right.substring(close);
                    }
                    body.append(pair[0]).append(right);
                }
                body.append("</tr>");
            }
            if(!pairs.isEmpty()) throw unsupported("layoutRows未列出所有主表字段："+pairs.keySet());
        } else for (int i = 0; i < cells.size(); i += cellsPerRow) {
            int end = Math.min(i + cellsPerRow, cells.size());
            body.append("<tr>");
            for (String cell : cells.subList(i, end)) {
                body.append(cell);
            }
            if (end - i < cellsPerRow) {
                body.append("<td colspan=\"").append(cellsPerRow - (end - i)).append("\"></td>");
            }
            body.append("</tr>");
        }
        Element colgroup = colgroups.get(0);
        template.edit(colgroup.openEnd, colgroup.close, cols.toString());
        template.edit(rows.get(0).start, rows.get(rows.size() - 1).end, body.toString());
        return template.edited();
    }

    static String placeGrid(String html, String gridKey, String gridRow) {
        Template template = new Template(html);
        Element main = template.table("aws-form-maintable");
        String marker = "[#" + gridKey + "]";
        List<Element> rows = template.children(main, "tr");
        Element fields = null;
        Element approval = null;
        Element existing = null;
        for (Element row : rows) {
            if ("aws-form-formcontent".equals(row.attribute("id"))) {
                fields = row;
            }
            String content = template.inner(row);
            if (content.contains(APPROVAL)) {
                approval = row;
            }
            if (content.contains(marker)) {
                existing = row;
            }
        }
        if (fields == null || (html.contains(APPROVAL) && (approval == null || approval.start < fields.end
                || html.indexOf(APPROVAL) != html.lastIndexOf(APPROVAL)))) {
            throw unsupported("无法定位主表字段和审批区，请检查模板布局");
        }
        if (html.contains(marker)) {
            if (existing == null || html.indexOf(marker) != html.lastIndexOf(marker) || existing.start < fields.end) {
                throw unsupported("无法定位唯一的独立子表行: " + gridKey);
            }
            if (approval == null || existing.start < approval.start) {
                return html;
            }
            List<Element> cells = template.children(existing, "td");
            Matcher slots = GRID_SLOT.matcher(template.inner(existing));
            if (existing == approval || cells.size() != 1 || !cells.get(0).hasClass("aws-form-ux-gridbg")
                    || !slots.find() || slots.find()) {
                throw unsupported("无法单独移动子表行: " + gridKey);
            }
            gridRow = html.substring(existing.start, existing.end);
            template.edit(existing.start, existing.end, "");
        }
        int insertAt = approval == null ? rows.get(rows.size() - 1).end : approval.start;
        template.edit(insertAt, insertAt, gridRow + "\n");
        return template.edited();
    }

    private static String escapeLabel(String value) {
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("[", "&#91;").replace("]", "&#93;");
    }

    private static McpServiceException unsupported(String message) {
        return new McpServiceException("FORM_TEMPLATE_LAYOUT_UNSUPPORTED", message);
    }

    private static final class Template extends HTMLEditorKit.ParserCallback {
        final String html;
        final List<Element> elements = new ArrayList<>();
        final Deque<Element> open = new ArrayDeque<>();
        final List<Edit> edits = new ArrayList<>();

        Template(String html) {
            this.html = html;
            try {
                new ParserDelegator().parse(new StringReader(html), this, true);
            } catch (IOException e) {
                throw unsupported("无法读取表单 HTML 结构: " + e.getMessage());
            }
        }

        @Override
        public void handleStartTag(HTML.Tag tag, MutableAttributeSet attributes, int pos) {
            start(tag.toString(), attributes, pos);
        }

        @Override
        public void handleEndTag(HTML.Tag tag, int pos) {
            end(tag.toString(), pos);
        }

        @Override
        public void handleSimpleTag(HTML.Tag tag, MutableAttributeSet attributes, int pos) {
            if ("true".equals(attributes.getAttribute(HTML.Attribute.ENDTAG))) {
                end(tag.toString(), pos);
            } else {
                start(tag.toString(), attributes, pos);
            }
        }

        private void start(String tag, MutableAttributeSet attributes, int pos) {
            if (TAGS.contains(tag) && !attributes.isDefined(IMPLIED) && tagAt("<" + tag, pos)) {
                open.push(new Element(tag, attributes.copyAttributes(), pos, tagEnd(pos), open.peek()));
            }
        }

        private void end(String tag, int pos) {
            if (!open.isEmpty() && open.peek().tag.equals(tag)) {
                Element element = open.pop();
                if (tagAt("</" + tag, pos)) {
                    element.close = pos;
                    element.end = tagEnd(pos);
                    elements.add(element);
                }
            }
        }

        private boolean tagAt(String start, int pos) {
            return pos >= 0 && html.regionMatches(true, pos, start, 0, start.length())
                    && pos + start.length() < html.length()
                    && (html.charAt(pos + start.length()) == '>'
                        || Character.isWhitespace(html.charAt(pos + start.length())));
        }

        private int tagEnd(int pos) {
            Matcher tagEnd = TAG_END.matcher(html);
            tagEnd.region(pos, html.length());
            while (tagEnd.find()) {
                if (">".equals(tagEnd.group())) {
                    return tagEnd.end();
                }
            }
            throw unsupported("表单 HTML 标签未结束");
        }

        Element table(String id) {
            Element found = null;
            for (Element element : elements) {
                if ("table".equals(element.tag) && id.equals(element.attribute("id"))) {
                    if (found != null) {
                        throw unsupported("模板中存在多个表格: " + id);
                    }
                    found = element;
                }
            }
            if (found == null) {
                throw unsupported("模板中找不到表格: " + id);
            }
            return found;
        }

        List<Element> children(Element parent, String tag) {
            List<Element> children = new ArrayList<>();
            for (Element el : elements) {
                if (el.parent == parent && tag.equals(el.tag)) {
                    children.add(el);
                }
            }
            return children;
        }

        String inner(Element element) {
            return html.substring(element.openEnd, element.close);
        }

        void edit(int start, int end, String replacement) {
            edits.add(new Edit(start, end, replacement));
        }

        String edited() {
            edits.sort((a, b) -> Integer.compare(b.start, a.start));
            StringBuilder result = new StringBuilder(html);
            for (Edit edit : edits) {
                result.replace(edit.start, edit.end, edit.text);
            }
            return result.toString();
        }
    }

    private static final class Element {
        final String tag;
        final AttributeSet attributes;
        final int start;
        final int openEnd;
        final Element parent;
        int close;
        int end;

        Element(String tag, AttributeSet attributes, int start, int openEnd, Element parent) {
            this.tag = tag;
            this.attributes = attributes;
            this.start = start;
            this.openEnd = openEnd;
            this.parent = parent;
        }

        String attribute(String name) {
            Object key = HTML.getAttributeKey(name);
            Object value = attributes.getAttribute(key == null ? name : key);
            return value == null ? "" : value.toString();
        }

        boolean hasClass(String name) {
            return Arrays.asList(attribute("class").split("\\s+")).contains(name);
        }
    }

    private static final class Edit {
        final int start;
        final int end;
        final String text;

        Edit(int start, int end, String text) {
            this.start = start;
            this.end = end;
            this.text = text;
        }
    }
}
