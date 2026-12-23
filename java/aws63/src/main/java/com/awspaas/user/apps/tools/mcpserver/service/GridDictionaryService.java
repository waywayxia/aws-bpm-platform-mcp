package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.bo.design.cache.BOCache;
import com.actionsoft.bpms.bo.design.model.BOItemModel;
import com.actionsoft.bpms.bo.design.model.BOModel;
import com.actionsoft.bpms.form.design.cache.FormCache;
import com.actionsoft.bpms.form.design.model.FormItemModel;
import com.actionsoft.bpms.form.design.model.FormModel;
import com.actionsoft.bpms.server.UserContext;
import com.actionsoft.sdk.local.SDK;
import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.awspaas.user.apps.tools.mcpserver.security.ApplyPolicy;
import com.awspaas.user.apps.tools.mcpserver.util.Compat;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** 6.3GA 平面 SQL 网格字典及主表字段绑定。 */
public final class GridDictionaryService {
    private static final String COMPONENT = "AWSUI.GridDictionary";
    private static final String ADAPTER = "com.actionsoft.bpms.commons.dictionary.core.datasource.local.AWSDBData";
    private static final String READ_DICTIONARY = "CONSOLE_M_XMLDICT_EDIT_FILEINFO_AJAX";
    private static final String SAVE_DICTIONARY = "CONSOLE_M_XMLDICT_FILE_SAVE";
    private static final String SAVE_DISPLAY = "CONSOLE_M_BO_DESIGN_DISPLAY_SAVE";
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_COLUMNS = 30;
    private static final int MAX_PAGE_SIZE = 50;

    private final PlatformCmdClient platform;

    public GridDictionaryService(PlatformCmdClient platform) {
        this.platform = platform;
    }

    public synchronized Map<String, Object> configure(UserContext user, Map<String, Object> payload) {
        if (!SDK.getPermAPI().isSystemAdministrator(user.getUID())) {
            throw new McpServiceException("FORBIDDEN", "配置网格字典需要系统管理员会话");
        }
        String formId = required(payload.get("formDefId"), "formDefId");
        synchronized (FormSourceService.writeLock(formId)) {
            return configureLocked(user,payload,formId);
        }
    }

    private Map<String,Object> configureLocked(UserContext user,Map<String,Object> payload,String formId) {
        FormModel form = FormCache.getInstance().getModel(formId);
        if (form == null || form.isDeleted()) {
            throw new McpServiceException("MODEL_NOT_FOUND", "找不到表单 " + formId);
        }
        String appId = form.getAppId();
        if (!ApplyPolicy.isAppAllowed(appId)) {
            throw new McpServiceException("APP_NOT_ALLOWED", "表单应用不在 apply 白名单 " + appId);
        }
        BOModel target = mainBo(form);
        String fieldName = identifier(payload.get("fieldName"), "fieldName");
        BOItemModel field = textField(target, fieldName);
        String sourceName = identifier(payload.get("sourceBo"), "sourceBo");
        BOModel source = BOCache.getInstance().getModelByEntityName(sourceName);
        if (!sourceName.startsWith("BO_EU_") || source == null || source.isDeleted()
                || !appId.equals(source.getAppId()) || !"TABLE".equals(source.getEntityType())
                || !text(source.getTarget()).isEmpty()) {
            throw invalid("sourceBo 须为同一应用下的本地业务 BO 表");
        }
        GridMulti63 multi=GridMulti63.enabled(payload) ? new GridMulti63(form,
                identifier(payload.get("targetGrid"),"targetGrid"), identifier(payload.get("uniqueField"),"uniqueField")) : null;
        List<Column> columns = columns(payload.get("columns"), source, multi==null?target:multi.grid, fieldName, multi);
        int pageSize = payload.get("pageSize") == null ? DEFAULT_PAGE_SIZE : pageSize(payload.get("pageSize"));
        String title = label(payload.get("title"), field.getTitle());
        String sql = "SELECT " + columns.stream().map(c -> c.source).collect(Collectors.joining(", "))
                + " FROM " + sourceName + " ORDER BY " + columns.get(0).source + ", ID";
        String dictionaryId = UUID.nameUUIDFromBytes(("grid-dictionary/" + target.getId() + "/" + fieldName)
                .getBytes(StandardCharsets.UTF_8)).toString();
        String dictionaryName = "dic_" + dictionaryId.replace("-", "") + ".xml";
        JSONObject setting = binding(appId, dictionaryName);
        if (multi!=null) {
            setting.put("multiple",true); setting.put("separator",GridMulti63.SEPARATOR);
        }
        boolean bound = checkBinding(field, setting);
        String sid = user.getSessionId();
        Element dictionary = read(sid, appId, dictionaryName);
        boolean created = dictionary == null;
        if (created && bound) {
            throw conflict("字段已引用缺失的网格字典，请先在设计器核对 " + dictionaryName);
        }
        if (created) {
            saveDictionary(user, form, dictionaryId, dictionaryName, title, sql, pageSize, columns);
            dictionary = read(sid, appId, dictionaryName);
        }
        if (!matches(dictionary, dictionaryId, form.getCategoryName(), title, sql, pageSize, columns)) {
            if (!created) {
                throw conflict("已有网格字典配置与本次请求不一致 " + dictionaryName);
            }
            throw new McpServiceException("GRID_DICTIONARY_NOT_VERIFIED", "新建字典未通过回读 " + dictionaryName);
        }
        if (!bound) {
            // 写字典后重新检查字段，避免覆盖期间在设计器绑定的其他组件。
            BOModel current = BOCache.getInstance().getModel(target.getId());
            if (current == null || current.isDeleted()) {
                throw conflict("目标 BO 已变化，请重新读取表单");
            }
            field = textField(current, fieldName);
            if (!checkBinding(field, setting)) {
                saveBinding(sid, current, field, setting);
            }
            BOModel refreshed = BOCache.getInstance().getModel(target.getId());
            if (refreshed == null || !hasBinding(textField(refreshed, fieldName), setting)) {
                throw new McpServiceException("GRID_DICTIONARY_NOT_VERIFIED",
                        "已保存网格字典，组件绑定未通过回读 " + dictionaryName);
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("formDefId", formId);
        result.put("fieldName", fieldName);
        result.put("appId", appId);
        result.put("sourceBo", sourceName);
        result.put("dictionaryId", dictionaryId);
        result.put("dictionaryName", dictionaryName);
        result.put("created", created);
        result.put("pageSize", pageSize);
        if (multi!=null) {
            result.put("multiple",true);result.put("targetGrid",multi.grid.getName());result.put("uniqueField",multi.unique);
            result.put("scriptsChanged",multi.install());
        }
        return result;
    }

    private static BOModel mainBo(FormModel form) {
        List<FormItemModel> items = form.getFormItems();
        FormItemModel main = items == null ? null : items.stream()
                .filter(Objects::nonNull).filter(item -> !item.isGrid()).findFirst().orElse(null);
        if (main == null) {
            throw invalid("表单没有绑定主 BO");
        }
        BOModel model = BOCache.getInstance().getModel(main.getBoModelId());
        if (model == null || model.isDeleted() || !form.getAppId().equals(model.getAppId())
                || !"TABLE".equals(model.getEntityType()) || !text(model.getTarget()).isEmpty()) {
            throw invalid("主表须绑定同一应用下的本地 BO 表");
        }
        return model;
    }

    private static BOItemModel textField(BOModel model,String name) {
        return mappedField(model,name,false);
    }

    private static BOItemModel mappedField(BOModel model, String name, boolean allowNumber) {
        List<BOItemModel> items = model.getBoItems();
        BOItemModel item = items == null ? null : items.stream().filter(Objects::nonNull)
                .filter(field -> !field.isDeleted() && name.equals(field.getName())).findFirst().orElse(null);
        if (item == null) {
            throw invalid("BO " + model.getName() + " 中没有字段 " + name);
        }
        if (!("TEXT".equals(item.getColumnType()) || (allowNumber && "NUMBER".equals(item.getColumnType()))) || item.isFileStorage() || Attachment63.COMPONENT.equals(item.getComponentId())) {
            throw invalid((allowNumber?"多选仅支持 TEXT 或 NUMBER 字段 ":"单选仅支持 TEXT 字段 ") + name);
        }
        return item;
    }

    private static List<Column> columns(Object input, BOModel source, BOModel target, String fieldName, GridMulti63 multi) {
        if (!(input instanceof List) || ((List<?>) input).isEmpty() || ((List<?>) input).size() > MAX_COLUMNS) {
            throw invalid("columns 须包含 1 至 " + MAX_COLUMNS + " 列");
        }
        Set<String> sources = new HashSet<>();
        Set<String> targets = new HashSet<>();
        List<Column> columns = new ArrayList<>();
        JSONArray mapping=new JSONArray();int index=-1;
        for (Object value : (List<?>) input) {
            if (!(value instanceof Map)) {
                throw invalid("columns 的每项须为对象");
            }
            Map<?, ?> column = (Map<?, ?>) value;
            String name = identifier(column.get("source"), "columns.source");
            BOItemModel item = mappedField(source,name,multi!=null);
            if (!sources.add(name)) {
                throw invalid("源字段重复 " + name);
            }
            String to = text(column.get("target"));
            if (!to.isEmpty()) {
                to = identifier(to, "columns.target");
                BOItemModel dest=mappedField(target,to,multi!=null);
                if (multi!=null && !item.getColumnType().equals(dest.getColumnType())) throw invalid("回填列类型不一致："+name+" / "+to);
                if (!targets.add(to)) {
                    throw invalid("回填字段重复 " + to);
                }
            }
            if (multi!=null) {
                boolean key=multi.unique.equals(name);
                boolean hiddenColumn=Boolean.TRUE.equals(column.get("hidden"));
                if (hiddenColumn && !key && !to.isEmpty()) throw invalid("多选回填的非键列必须在弹窗可见");
                if (key) {
                    if (to.isEmpty() || !"TEXT".equals(item.getColumnType())) throw invalid("uniqueField 必须映射到子表文本列");
                    index=columns.size();
                }
                JSONObject mappingColumn=new JSONObject(true);mappingColumn.put("source",name);mappingColumn.put("target",to);
                mappingColumn.put("hidden",hiddenColumn);mappingColumn.put("number","NUMBER".equals(item.getColumnType()));mapping.add(mappingColumn);
                // Native multi-choice returns the key to the main form. The managed script maps each selected row.
                to=key?fieldName:"";
            }
            boolean hidden = Boolean.TRUE.equals(column.get("hidden"));
            boolean searchable = column.containsKey("searchable") ? Boolean.TRUE.equals(column.get("searchable")) : !hidden;
            if (hidden && searchable) {
                throw invalid("隐藏列不能设为搜索列 " + name);
            }
            columns.add(new Column(name, to, label(column.get("title"), item.getTitle()), hidden, searchable));
        }
        if (multi!=null) {
            if (index<0 || columns.stream().allMatch(c -> c.hidden)) throw invalid("请映射 uniqueField 且至少显示一列");
            multi.prepare(fieldName,mapping,index);
        } else if (!targets.contains(fieldName) || columns.stream().allMatch(c -> c.hidden)) {
            throw invalid("须有一列回填字段 " + fieldName + "，且至少一列可见");
        }
        return columns;
    }

    Element read(String sid, String appId, String name) {
        JSONObject response = platform.callEnvelope(sid, READ_DICTIONARY,
                Compat.mapOf("appId", appId, "dictXMLName", name, "type", "dic"));
        String xml = response.getString("xml");
        if (xml == null) {
            throw new McpServiceException("GRID_DICTIONARY_NOT_VERIFIED", "平台未返回字典定义 " + name);
        }
        // 文件不存在时平台仅返回 XML 声明和固定注释。
        if (xml.replaceAll("<\\?xml[^?]*\\?>|(?s:<!--.*?-->)", "").trim().isEmpty()) {
            return null;
        }
        try {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            DocumentBuilder builder = factory.newDocumentBuilder();
            builder.setErrorHandler(new DefaultHandler());
            return builder.parse(new InputSource(new StringReader(xml))).getDocumentElement();
        } catch (ParserConfigurationException | SAXException | IOException e) {
            throw new McpServiceException("GRID_DICTIONARY_NOT_VERIFIED", "平台字典定义无法解析 " + name, e);
        }
    }

    private void saveDictionary(UserContext user, FormModel form, String id, String name, String title,
            String sql, int pageSize, List<Column> columns) {
        Map<String, String> args = new LinkedHashMap<>();
        args.put("appId", form.getAppId());
        args.put("categoryName", text(form.getCategoryName()));
        args.put("dictId", id);
        args.put("type", "save");
        args.put("dictName", name);
        args.put("dictTitle", title);
        args.put("dictLine", String.valueOf(pageSize));
        args.put("dictSql", base64(sql));
        StringBuilder mapping = new StringBuilder();
        for (Column c : columns) {
            mapping.append("@@@@");
            tag(mapping, "name", c.source);
            tag(mapping, "targetName", c.target);
            tag(mapping, "nameType", "文本");
            tag(mapping, "UICOMPONET", "文本");
            tag(mapping, "title", c.title);
            tag(mapping, "width", "150");
            tag(mapping, "isFilter", String.valueOf(c.searchable));
            tag(mapping, "isHidden", String.valueOf(c.hidden));
            tag(mapping, "exact", "false");
        }
        args.put("dictMapping", mapping.toString());
        args.put("dataAdapter", "<dataAdapter class=\"" + ADAPTER + "\"/>");
        args.put("config", "{}");
        args.put("isCheckNotNull", "true");
        args.put("administrator", user.getUID());
        JSONObject response = platform.callEnvelope(user.getSessionId(), SAVE_DICTIONARY, args);
        if (!"success".equals(response.getString("msg")) || !name.equals(response.getString("dicName"))) {
            throw new McpServiceException("GRID_DICTIONARY_NOT_VERIFIED", "平台未确认保存网格字典 " + name);
        }
    }

    private void saveBinding(String sid, BOModel bo, BOItemModel field, JSONObject setting) {
        Map<String, String> args = new LinkedHashMap<>();
        args.put("boDefId", bo.getId());
        args.put("mapId", field.getId());
        args.put("componentId", COMPONENT);
        args.put("componentSetting", base64(setting.toJSONString()));
        args.put("columnWidth", String.valueOf(field.getColumnWidth()));
        args.put("inputWidth", "");
        args.put("inputHeight", "");
        args.put("componentExtendCode", text(field.getComponentExtendCode()));
        args.put("tooltip", text(field.getTooltip()));
        args.put("displayRule", text(field.getDisplayRule()));
        platform.callEnvelope(sid, SAVE_DISPLAY, args);
    }

    private static JSONObject binding(String appId, String name) {
        JSONObject setting = new JSONObject(true);
        setting.put("mode", "dialog");
        setting.put("separator", ",");
        setting.put("dictionryName", name);
        setting.put("sourceAppId", appId);
        setting.put("multiple", false);
        setting.put("xmlShowRule", false);
        setting.put("validate", false);
        setting.put("clearData", false);
        setting.put("boUrlFormData", new JSONObject(Compat.mapOf("hrefSelVal", "nothing")));
        return setting;
    }

    private static boolean checkBinding(BOItemModel field, JSONObject expected) {
        if (hasBinding(field, expected)) {
            return true;
        }
        if (!"AWSUI.Text".equals(field.getComponentId()) || !text(field.getComponentExtendCode()).isEmpty()) {
            throw conflict("字段已有组件配置，请在设计器核对 " + field.getName());
        }
        return false;
    }

    private static boolean hasBinding(BOItemModel field, JSONObject expected) {
        if (!COMPONENT.equals(field.getComponentId())) {
            return false;
        }
        try {
            JSONObject actual = JSON.parseObject(field.getComponentSetting());
            return actual != null && expected.entrySet().stream()
                    .allMatch(entry -> entry.getValue().equals(actual.get(entry.getKey())));
        } catch (RuntimeException e) {
            return false;
        }
    }

    private static boolean matches(Element root, String id, String category, String title, String sql,
            int pageSize, List<Column> columns) {
        if (root == null || !"dictionary".equals(root.getTagName()) || !id.equals(value(root, "id"))
                || !text(category).equals(value(root, "categoryName")) || !title.equals(value(root, "title"))
                || !sql.equals(value(root, "data")) || !String.valueOf(pageSize).equals(value(root, "page"))
                || !"{}".equals(value(root, "configParam")) || !"false".equals(value(root, "saveForm"))) {
            return false;
        }
        List<Element> fields = new ArrayList<>();
        boolean localAdapter = false;
        for (Node n = root.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element)) {
                continue;
            }
            Element element = (Element) n;
            switch (element.getTagName()) {
                case "field":
                    fields.add(element);
                    break;
                case "dataAdapter":
                    localAdapter = ADAPTER.equals(element.getAttribute("class")) && text(element.getTextContent()).isEmpty();
                    break;
                case "id": case "categoryName": case "title": case "data": case "page":
                case "wordWrap": case "saveForm": case "checkNotNull": case "aftersaveAlert":
                case "showChoose": case "managed": case "configParam": case "administrator": case "createUser":
                    break;
                default:
                    return false;
            }
        }
        if (!localAdapter || fields.size() != columns.size()) {
            return false;
        }
        for (int i = 0; i < columns.size(); i++) {
            Column c = columns.get(i);
            Element field = fields.get(i);
            if (!c.source.equals(value(field, "name")) || !c.target.equals(value(field, "targetName"))
                    || !c.title.equals(value(field, "title")) || !"文本".equals(value(field, "nameType"))
                    || !"文本".equals(value(field, "uicomponent")) || !"false".equals(value(field, "exact"))
                    || !String.valueOf(c.searchable).equals(value(field, "filter"))
                    || !String.valueOf(c.hidden).equals(value(field, "hidden"))
                    || !value(field, "UIRef").isEmpty() || !value(field, "DWID").isEmpty()) {
                return false;
            }
        }
        return true;
    }

    static String value(Element parent, String name) {
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (name.equals(node.getNodeName())) {
                return text(node.getTextContent());
            }
        }
        return "";
    }

    private static int pageSize(Object number) {
        String size = text(number);
        if (!size.matches("[1-9][0-9]?") || Integer.parseInt(size) > MAX_PAGE_SIZE) {
            throw invalid("pageSize 须在 1 至 " + MAX_PAGE_SIZE + " 之间");
        }
        return Integer.parseInt(size);
    }

    private static String label(Object value, String fallback) {
        String label = text(value);
        if (label.isEmpty()) {
            label = text(fallback);
        }
        if (label.isEmpty() || label.length() > 100 || label.contains("@@@@")
                || label.chars().anyMatch(c -> "<>&\"'\\".indexOf(c) >= 0 || Character.isISOControl(c))) {
            throw invalid("字典和列标题须为 1 至 100 个普通文本字符");
        }
        return label;
    }

    private static String identifier(Object value, String key) {
        String name = required(value, key).toUpperCase(Locale.ROOT);
        if (!name.matches("[A-Z][A-Z0-9_]{0,127}")) {
            throw invalid(key + " 须为 BO 表名或字段名");
        }
        return name;
    }

    private static String required(Object value, String key) {
        String result = text(value);
        if (result.isEmpty()) {
            throw invalid("缺少 " + key);
        }
        return result;
    }

    private static String text(Object value) {
        return ModelPlanService.text(value);
    }

    private static String base64(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    private static void tag(StringBuilder output, String key, String value) {
        output.append('<').append(key).append('>').append(value).append("</").append(key).append('>');
    }

    private static McpServiceException invalid(String message) {
        return new McpServiceException("INVALID_ARGUMENT", message);
    }

    private static McpServiceException conflict(String message) {
        return new McpServiceException("GRID_DICTIONARY_CONFLICT", message);
    }

    private static final class Column {
        final String source;
        final String target;
        final String title;
        final boolean hidden;
        final boolean searchable;

        Column(String source, String target, String title, boolean hidden, boolean searchable) {
            this.source = source;
            this.target = target;
            this.title = title;
            this.hidden = hidden;
            this.searchable = searchable;
        }
    }
}
