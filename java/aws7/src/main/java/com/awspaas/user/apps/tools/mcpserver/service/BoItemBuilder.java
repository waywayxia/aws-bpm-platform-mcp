package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 把 BO 最小字段展开成设计器 {@code MAPS_SAVE} 需要的字段对象。
 *
 * <p>字段对象是 28 键的平台结构，实测可以完全由代码构造，不必克隆已有 BO 模板。
 * 更新已有字段时保留 {@code id/rowid/UUID} 与未显式覆盖的配置，避免整表保存后
 * 丢失组件设置。
 */
public final class BoItemBuilder {

    private static final int DEFAULT_COLUMN_WIDTH = 150;

    private static final Map<String, TypeDefaults> TYPES = new LinkedHashMap<>();

    static {
        TYPES.put("TEXT", new TypeDefaults("AWSUI.Text", "单行文本", "64", "&#xe86b;"));
        TYPES.put("NUMBER", new TypeDefaults("AWSUI.Number", "数字", "128", "&#xe77a;"));
        TYPES.put("DATE", new TypeDefaults("AWSUI.DateTime", "日期时间", "", "&#xe7a3;"));
        TYPES.put("BIGTEXT", new TypeDefaults("AWSUI.HTMLEditor", "富文本", "40000", "&#xe86b;"));
        TYPES.put("TEXTAREA", new TypeDefaults("AWSUI.Textarea", "多行文本", "64", "&#xe86b;"));
        TYPES.put("MONEY", new TypeDefaults("AWSUI.Number", "金额", "128", "&#xe77a;"));
    }

    private BoItemBuilder() {
    }

    private record TypeDefaults(String componentId, String componentText, String length, String icon) {
    }

    /**
     * @param desired  最小字段：name/title/type/columnType/length/nullable/display/encrypt/columnWidth
     * @param existing 同名现有字段（更新时传入），为空表示新增
     */
    public static JSONObject build(JSONObject desired, JSONObject existing) {
        if (desired == null) {
            throw new McpServiceException("INVALID_ARGUMENT", "BO 字段不能为空");
        }
        String name = upper(text(desired.get("name")));
        if (name.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "BO 字段缺少 name");
        }
        String fieldType = firstNonEmpty(
                upper(text(desired.get("type"))),
                upper(text(desired.get("columnType"))),
                existing == null ? "" : upper(text(existing.get("FIELD_TYPE"))),
                "TEXT");
        TypeDefaults type = TYPES.get(fieldType);
        if (type == null) {
            // 与 ModelInputExpander 的默认保持一致：未知类型按 TEXT 处理。
            fieldType = "TEXT";
            type = TYPES.get("TEXT");
        }

        JSONObject item = existing == null
                ? new JSONObject(true) : JSON.parseObject(JSON.toJSONString(existing));
        String id = existing == null ? "" : firstNonEmpty(
                text(existing.get("id")),
                text(existing.get("rowid")),
                text(existing.get("UUID")));
        if (id.isEmpty()) {
            id = UUID.randomUUID().toString();
        }
        String title = firstNonEmpty(
                text(desired.get("title")),
                existing == null ? "" : text(existing.get("FIELD_TITLE")),
                name);

        item.put("MAP_TYPE", "ENTITY");
        item.put("ISDISPLAY", bool(desired.get("display"), Boolean.TRUE));
        item.put("FIELD_NAME", name);
        item.put("FIELD_TITLE", title);
        item.put("FIELD_TYPE", fieldType);
        item.put("FIELD_LENGTH", firstNonEmpty(
                text(desired.get("length")),
                existing == null ? "" : text(existing.get("FIELD_LENGTH")),
                type.length()));
        item.put("FIELD_NULLABLE", bool(desired.get("nullable"), Boolean.TRUE));
        item.put("ISMODIFY", Boolean.TRUE);
        item.put("ISCOPY", Boolean.TRUE);
        item.put("ISENCRYPT", bool(desired.get("encrypt"), Boolean.FALSE));
        item.put("DISPLAY_TYPE", firstNonEmpty(
                text(desired.get("componentId")),
                existing == null ? "" : text(existing.get("DISPLAY_TYPE")),
                type.componentId()));
        item.putIfAbsent("VALIDATETYPE", "");
        item.putIfAbsent("VALIDATERULE", "");
        item.putIfAbsent("VALIDATEERR", 0);
        item.putIfAbsent("VALIDATETIP", "");
        item.putIfAbsent("SET_VALIDATE", Boolean.FALSE);
        item.putIfAbsent("TOOLTIP", "");
        item.putIfAbsent("SEMANTIC_DESCRIPTION", "");
        item.putIfAbsent("FIELD_DEFAULT", "");
        item.put("COLUMN_WIDTH", integer(desired.get("columnWidth"),
                existing == null ? null : integer(existing.get("COLUMN_WIDTH"), null),
                DEFAULT_COLUMN_WIDTH));
        item.putIfAbsent("FIELD_COMPONENT_SETTING", componentSetting(type));
        item.putIfAbsent("FIELD_DEFAULT_VALUE_CONFIG", defaultValueConfig());
        item.put("component", component(type));
        item.putIfAbsent("config", new JSONObject(true));
        item.put("id", id);
        item.put("rowid", id);
        item.put("UUID", id);
        item.put("isSave", Boolean.TRUE);
        return item;
    }

    private static JSONObject componentSetting(TypeDefaults type) {
        JSONObject setting = new JSONObject(true);
        setting.put("barWidth", "70%");
        setting.put("columnWidth", DEFAULT_COLUMN_WIDTH);
        return setting;
    }

    private static JSONObject defaultValueConfig() {
        JSONObject config = new JSONObject(true);
        config.put("isDataLinkage", Boolean.FALSE);
        config.put("isOpenCheck", Boolean.FALSE);
        config.put("dataSource", new JSONObject(true));
        return config;
    }

    private static JSONObject component(TypeDefaults type) {
        JSONObject component = new JSONObject(true);
        component.put("name", type.componentId());
        component.put("text", type.componentText());
        component.put("color", "#0c6e9f");
        component.put("icon", type.icon());
        return component;
    }

    private static Integer integer(Object explicit, Integer fallback) {
        if (explicit instanceof Number number) {
            return number.intValue();
        }
        try {
            String value = text(explicit);
            return value.isEmpty() ? fallback : Integer.valueOf(value);
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static int integer(Object first, Integer second, int fallback) {
        if (first instanceof Number number) {
            return number.intValue();
        }
        String value = text(first);
        if (!value.isEmpty()) {
            try {
                return Integer.parseInt(value);
            } catch (NumberFormatException ignored) {
                // 回落到第二优先级
            }
        }
        return second == null ? fallback : second;
    }

    private static Boolean bool(Object value, Boolean fallback) {
        if (value instanceof Boolean flag) {
            return flag;
        }
        String text = text(value);
        if ("true".equalsIgnoreCase(text) || "1".equals(text)) {
            return Boolean.TRUE;
        }
        if ("false".equalsIgnoreCase(text) || "0".equals(text)) {
            return Boolean.FALSE;
        }
        return fallback;
    }

    private static String firstNonEmpty(String... values) {
        for (String value : values) {
            if (value != null && !value.isEmpty()) {
                return value;
            }
        }
        return "";
    }

    private static String upper(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
