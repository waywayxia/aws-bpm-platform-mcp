package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.util.Compat;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONException;
import com.alibaba.fastjson.JSONObject;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * 基于平台 Fastjson 的 MCP JSON Schema 子集校验器。
 *
 * <p>支持本项目实际使用的 type、properties、required、additionalProperties、items、
 * enum、minimum/maximum、minLength/maxLength、minItems/maxItems。未实现的关键字会在
 * 加载发布配置时被拒绝，避免 MCP 描述与 BPM 服务端校验语义不一致。</p>
 */
public final class JsonSchemaService {

    private static final int MAX_SCHEMA_LENGTH = 65_536;
    private static final int MAX_PAYLOAD_LENGTH = 1_048_576;
    private static final int MAX_VALIDATION_DEPTH = 32;
    private static final Set<String> SUPPORTED_KEYWORDS = Compat.setOf(
            "$schema", "title", "description", "default",
            "type", "properties", "required", "additionalProperties", "items", "enum",
            "minimum", "maximum", "minLength", "maxLength", "minItems", "maxItems");

    public JSONObject parseObjectSchema(String text, String fieldName, boolean required) {
        if (text == null || Compat.isBlank(text)) {
            if (required) {
                throw new McpServiceException("INVALID_CONFIGURATION", fieldName + " 不能为空");
            }
            return null;
        }
        if (text.length() > MAX_SCHEMA_LENGTH) {
            throw new McpServiceException("INVALID_CONFIGURATION", fieldName + " 超过长度限制");
        }
        Object parsed = parseJson(text, fieldName, "INVALID_CONFIGURATION");
        if (!(parsed instanceof JSONObject) || !acceptsType(((JSONObject) parsed).get("type"), "object")) {
            throw new McpServiceException(
                    "INVALID_CONFIGURATION", fieldName + " 的根类型必须是 object");
        }
        JSONObject schema = (JSONObject) parsed;
        validateSchemaShape(schema, fieldName, 0);
        return schema;
    }

    public Map<String, Object> parsePayload(String text) {
        String payload = text == null || Compat.isBlank(text) ? "{}" : text;
        if (payload.length() > MAX_PAYLOAD_LENGTH) {
            throw new McpServiceException("INVALID_ARGUMENT", "payload 超过长度限制");
        }
        Object parsed = parseJson(payload, "payload", "INVALID_ARGUMENT");
        if (!((parsed) instanceof JSONObject)) { throw new McpServiceException("INVALID_ARGUMENT", "payload 必须是 JSON object"); }
            JSONObject object = (JSONObject) (parsed);
        return new LinkedHashMap<>(object);
    }

    public void validate(JSONObject schema, Object value, String errorCode, String label) {
        if (schema == null) {
            return;
        }
        Object instance = JSON.toJSON(value);
        try {
            validateNode(schema, instance, "$", 0);
        } catch (SchemaViolation violation) {
            throw new McpServiceException(
                    errorCode, label + "校验失败: " + violation.getMessage());
        }
    }

    private void validateSchemaShape(JSONObject schema, String path, int depth) {
        requireDepth(depth, "Schema 嵌套过深: " + path);
        for (String key : schema.keySet()) {
            if (!SUPPORTED_KEYWORDS.contains(key)) {
                invalid(path + " 使用了服务端未支持的 JSON Schema 关键字: " + key);
            }
        }

        Object type = schema.get("type");
        if (type != null && !(type instanceof String) && !(type instanceof JSONArray)) {
            invalid(path + ".type 必须是字符串或字符串数组");
        }
        if ((type) instanceof JSONArray) {
            JSONArray types = (JSONArray) (type);
            for (Object item : types) {
                if (!(item instanceof String)) {
                    invalid(path + ".type 数组只能包含字符串");
                }
            }
        }

        Object propertiesValue = schema.get("properties");
        if (propertiesValue != null) {
            if (!(propertiesValue instanceof JSONObject)) {
                invalid(path + ".properties 必须是 object");
            }
            JSONObject properties = (JSONObject) propertiesValue;
            for (Map.Entry<String, Object> field : properties.entrySet()) {
                if (!(field.getValue() instanceof JSONObject)) {
                    invalid(path + ".properties." + field.getKey() + " 必须是 object");
                }
                JSONObject fieldSchema = (JSONObject) field.getValue();
                validateSchemaShape(fieldSchema, path + "." + field.getKey(), depth + 1);
            }
        }

        Object requiredValue = schema.get("required");
        if (requiredValue != null) {
            if (!(requiredValue instanceof JSONArray)) {
                invalid(path + ".required 必须是 array");
            }
            JSONArray required = (JSONArray) requiredValue;
            for (Object item : required) {
                if (!(item instanceof String)) {
                    invalid(path + ".required 只能包含字段名字符串");
                }
            }
        }

        Object itemsValue = schema.get("items");
        if (itemsValue != null) {
            if (!(itemsValue instanceof JSONObject)) {
                invalid(path + ".items 必须是 object");
            }
            JSONObject items = (JSONObject) itemsValue;
            validateSchemaShape(items, path + ".items", depth + 1);
        }

        Object enumValue = schema.get("enum");
        if (enumValue != null && !(enumValue instanceof JSONArray)) {
            invalid(path + ".enum 必须是 array");
        }
        Object additional = schema.get("additionalProperties");
        if (additional != null && !(additional instanceof Boolean)) {
            invalid(path + ".additionalProperties 当前只支持 boolean");
        }
    }

    private void validateNode(JSONObject schema, Object value, String path, int depth) {
        requireDepth(depth, path + " 嵌套过深");
        if (!matchesDeclaredType(schema.get("type"), value)) {
            throw new SchemaViolation(path + " 类型不符合 Schema");
        }
        if (value == null) {
            return;
        }

        JSONArray enumValues = schema.getJSONArray("enum");
        if (enumValues != null && !enumValues.contains(value)) {
            throw new SchemaViolation(path + " 不在允许的枚举值中");
        }

        if ((value) instanceof JSONObject) {
            JSONObject object = (JSONObject) (value);
            validateObject(schema, object, path, depth);
        } else if ((value) instanceof JSONArray) {
            JSONArray array = (JSONArray) (value);
            validateArray(schema, array, path, depth);
        } else if ((value) instanceof String) {
            String text = (String) (value);
            validateString(schema, text, path);
        } else if ((value) instanceof Number) {
            Number number = (Number) (value);
            validateNumber(schema, number, path);
        }
    }

    private void validateObject(
            JSONObject schema, JSONObject value, String path, int depth) {
        JSONObject properties = schema.getJSONObject("properties");
        JSONArray required = schema.getJSONArray("required");
        if (required != null) {
            for (Object field : required) {
                String fieldName = String.valueOf(field);
                if (!value.containsKey(fieldName)) {
                    throw new SchemaViolation(path + " 缺少必填字段 " + fieldName);
                }
            }
        }

        boolean rejectAdditional = Boolean.FALSE.equals(schema.getBoolean("additionalProperties"));
        for (Map.Entry<String, Object> field : value.entrySet()) {
            JSONObject fieldSchema = properties == null
                    ? null
                    : properties.getJSONObject(field.getKey());
            if (fieldSchema == null) {
                if (rejectAdditional) {
                    throw new SchemaViolation(path + " 包含未声明字段 " + field.getKey());
                }
                continue;
            }
            validateNode(fieldSchema, field.getValue(), path + "." + field.getKey(), depth + 1);
        }
    }

    private void validateArray(JSONObject schema, JSONArray value, String path, int depth) {
        Integer minItems = schema.getInteger("minItems");
        Integer maxItems = schema.getInteger("maxItems");
        if (minItems != null && value.size() < minItems) {
            throw new SchemaViolation(path + " 元素数量小于 minItems");
        }
        if (maxItems != null && value.size() > maxItems) {
            throw new SchemaViolation(path + " 元素数量超过 maxItems");
        }
        JSONObject itemSchema = schema.getJSONObject("items");
        if (itemSchema != null) {
            for (int i = 0; i < value.size(); i++) {
                validateNode(itemSchema, value.get(i), path + "[" + i + "]", depth + 1);
            }
        }
    }

    private void validateString(JSONObject schema, String value, String path) {
        int length = value.codePointCount(0, value.length());
        Integer minLength = schema.getInteger("minLength");
        Integer maxLength = schema.getInteger("maxLength");
        if (minLength != null && length < minLength) {
            throw new SchemaViolation(path + " 长度小于 minLength");
        }
        if (maxLength != null && length > maxLength) {
            throw new SchemaViolation(path + " 长度超过 maxLength");
        }
    }

    private void validateNumber(JSONObject schema, Number value, String path) {
        BigDecimal number = new BigDecimal(String.valueOf(value));
        BigDecimal minimum = decimal(schema.get("minimum"));
        BigDecimal maximum = decimal(schema.get("maximum"));
        if (minimum != null && number.compareTo(minimum) < 0) {
            throw new SchemaViolation(path + " 小于 minimum");
        }
        if (maximum != null && number.compareTo(maximum) > 0) {
            throw new SchemaViolation(path + " 大于 maximum");
        }
    }

    private static boolean matchesDeclaredType(Object declared, Object value) {
        if (declared == null) {
            return true;
        }
        if ((declared) instanceof String) {
            String type = (String) (declared);
            return matchesType(type, value);
        }
        if ((declared) instanceof JSONArray) {
            JSONArray types = (JSONArray) (declared);
            for (Object type : types) {
                if (type instanceof String && matchesType((String) type, value)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean matchesType(String type, Object value) {
        if ("object".equals(type)) {
            return value instanceof JSONObject;
        }
        if ("array".equals(type)) {
            return value instanceof JSONArray;
        }
        if ("string".equals(type)) {
            return value instanceof String;
        }
        if ("integer".equals(type)) {
            return value instanceof Byte
                    || value instanceof Short
                    || value instanceof Integer
                    || value instanceof Long
                    || value instanceof BigInteger;
        }
        if ("number".equals(type)) {
            return value instanceof Number;
        }
        if ("boolean".equals(type)) {
            return value instanceof Boolean;
        }
        if ("null".equals(type)) {
            return value == null;
        }
        return false;
    }

    private static boolean acceptsType(Object declared, String expected) {
        if ((declared) instanceof String) {
            String type = (String) (declared);
            return expected.equals(type);
        }
        if ((declared) instanceof JSONArray) {
            JSONArray types = (JSONArray) (declared);
            return types.contains(expected);
        }
        return false;
    }

    private static BigDecimal decimal(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (NumberFormatException exception) {
            invalid("数值约束不是合法数字: " + value);
            return null;
        }
    }

    private static Object parseJson(String text, String label, String errorCode) {
        try {
            return JSON.parse(text);
        } catch (JSONException exception) {
            throw new McpServiceException(errorCode, label + " 不是合法 JSON", exception);
        }
    }

    private static void requireDepth(int depth, String message) {
        if (depth > MAX_VALIDATION_DEPTH) {
            throw new McpServiceException("INVALID_CONFIGURATION", message);
        }
    }

    private static void invalid(String message) {
        throw new McpServiceException("INVALID_CONFIGURATION", message);
    }

    private static final class SchemaViolation extends RuntimeException {
        private SchemaViolation(String message) {
            super(message);
        }
    }
}
