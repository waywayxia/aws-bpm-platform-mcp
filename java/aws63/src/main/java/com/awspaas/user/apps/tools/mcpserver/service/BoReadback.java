package com.awspaas.user.apps.tools.mcpserver.service;

import com.actionsoft.bpms.commons.database.ResultSetExtractor;
import com.actionsoft.bpms.util.DBSql;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.sql.ResultSetMetaData;
import java.sql.Types;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Checks both the cached BO model and the columns visible to the application's database. */
final class BoReadback {
    private static final String[] MODEL_KEYS = {
            "name", "title", "columnType", "length", "nullable", "defaultValue", "componentId", "display", "encrypt"
    };
    private static final String[] SAVE_KEYS = {
            "FIELD_NAME", "FIELD_TITLE", "FIELD_TYPE", "FIELD_LENGTH", "FIELD_NULLABLE", "FIELD_DEFAULT",
            "DISPLAY_TYPE", "ISDISPLAY", "ISENCRYPT"
    };

    private BoReadback() {
    }

    static JSONArray merge(JSONArray existing, JSONArray requested) {
        if (requested == null || requested.isEmpty()) {
            throw new McpServiceException("INVALID_ARGUMENT", "BO 最小入参至少需要一个字段");
        }
        Map<String, JSONObject> fields = fieldIndex(existing, "FIELD_NAME");
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < requested.size(); i++) {
            JSONObject field = requested.getJSONObject(i);
            String name = identifier(upper(field.getString("name")));
            if (!seen.add(name)) {
                throw new McpServiceException("INVALID_ARGUMENT", "BO 字段重复: " + name);
            }
            fields.put(name, BoItemBuilder.build(field, fields.get(name)));
        }
        JSONArray merged = new JSONArray();
        merged.addAll(fields.values());
        return merged;
    }

    static boolean verifyFields(JSONArray expected, JSONArray actual, List<String> errors) {
        ReadbackReport report = new ReadbackReport("BO", errors);
        JSONObject expectedFields = items(expected, SAVE_KEYS);
        JSONObject actualFields = items(actual, MODEL_KEYS);
        JSONObject target = new JSONObject(true);
        target.put("fields", expectedFields);
        JSONObject observed = new JSONObject(true);
        observed.put("fields", actualFields);
        report.compare(target, observed);
        return report.verified();
    }

    private static JSONObject items(JSONArray rows, String[] keys) {
        JSONObject items = new JSONObject(true);
        for (Map.Entry<String, JSONObject> entry : fieldIndex(rows, keys[0]).entrySet()) {
            JSONObject field = new JSONObject(true);
            for (int i = 1; i < keys.length; i++) {
                Object value = entry.getValue().get(keys[i]);
                String key = MODEL_KEYS[i];
                if ("display".equals(key) || "nullable".equals(key) || "encrypt".equals(key)) {
                    value = Boolean.TRUE.equals(value) || "true".equalsIgnoreCase(text(value)) || "1".equals(text(value));
                } else if ("defaultValue".equals(key)) {
                    value = value == null ? "" : value.toString();
                } else {
                    value = text(value);
                }
                field.put(key, value);
            }
            if ("DATE".equals(field.getString("columnType")) && field.getString("length").isEmpty()) {
                field.put("length", "0");
            }
            items.put(entry.getKey(), field);
        }
        return items;
    }

    static void guardData(JSONArray existing, JSONArray expected, long rows) {
        if (rows == 0) {
            return;
        }
        JSONObject oldFields = items(existing, SAVE_KEYS);
        JSONObject newFields = items(expected, SAVE_KEYS);
        for (String name : newFields.keySet()) {
            JSONObject before = oldFields.getJSONObject(name);
            JSONObject after = newFields.getJSONObject(name);
            if (before == null) {
                if (after.getBooleanValue("nullable")) {
                    continue;
                }
            } else if (safeChange(before, after)) {
                continue;
            }
            throw new McpServiceException("BO_DATA_MIGRATION_REQUIRED", "BO 已有数据，字段 " + name + " 需要先安排数据迁移");
        }
    }

    private static boolean safeChange(JSONObject before, JSONObject after) {
        String type = before.getString("columnType");
        if (!type.equals(after.getString("columnType"))
                || (before.getBooleanValue("nullable") && !after.getBooleanValue("nullable"))) {
            return false;
        }
        String beforeLength = before.getString("length");
        String afterLength = after.getString("length");
        if (beforeLength.equals(afterLength)) {
            return true;
        }
        if ("TEXT".equals(type) && beforeLength.matches("[0-9]{1,9}") && afterLength.matches("[0-9]{1,9}")) {
            return Integer.parseInt(afterLength) >= Integer.parseInt(beforeLength);
        }
        return false;
    }

    static long countRows(String table) {
        try {
            return DBSql.query("SELECT COUNT(*) FROM " + identifier(table),
                    (ResultSetExtractor<Long>) result -> {
                        if (!result.next()) {
                            throw new McpServiceException("BO_DATA_NOT_VERIFIED", "物理表行数查询无结果");
                        }
                        return result.getLong(1);
                    });
        } catch (RuntimeException e) {
            throw new McpServiceException("BO_DATA_NOT_VERIFIED", "无法核对 BO 物理表行数: " + table, e);
        }
    }

    static boolean verifyPhysical(String table, JSONArray rows, Long beforeRows, List<String> errors) {
        ReadbackReport report = new ReadbackReport("BO", errors);
        JSONObject fields = items(rows, SAVE_KEYS);
        try {
            // Use actual column metadata even on an empty table. Identifiers come from the model and are validated.
            String sql = "SELECT * FROM " + identifier(table) + " WHERE 1=0";
            DBSql.query(sql, (ResultSetExtractor<Void>) result -> {
                ResultSetMetaData metadata = result.getMetaData();
                Map<String, Integer> columns = new LinkedHashMap<>();
                for (int i = 1; i <= metadata.getColumnCount(); i++) {
                    columns.put(upper(metadata.getColumnName(i)), i);
                }
                for (String name : fields.keySet()) {
                    Integer index = columns.get(name);
                    String path = "physicalColumns." + name;
                    if (index == null) {
                        report.mismatch(path);
                        continue;
                    }
                    JSONObject field = fields.getJSONObject(name);
                    String type = field.getString("columnType");
                    if (!physicalTypeMatches(type, metadata.getColumnType(index))) {
                        report.mismatch(path + ".type");
                    }
                    String length = field.getString("length");
                    if ("TEXT".equals(type) && length.matches("[0-9]{1,9}")
                            && metadata.getPrecision(index) < Integer.parseInt(length)) {
                        report.mismatch(path + ".length");
                    }
                }
                return null;
            });
            if (beforeRows != null) {
                report.check("physicalRows.count", beforeRows, countRows(table));
            }
        } catch (RuntimeException e) {
            errors.add("BO_DATA_NOT_VERIFIED: 无法核对 BO 物理表 " + table);
            return false;
        }
        return report.verified();
    }

    private static boolean physicalTypeMatches(String type, int jdbcType) {
        switch (type) {
            case "TEXT":
            case "TEXTAREA":
            case "BIGTEXT":
                return jdbcType == Types.CHAR || jdbcType == Types.VARCHAR || jdbcType == Types.LONGVARCHAR
                        || jdbcType == Types.NCHAR || jdbcType == Types.NVARCHAR || jdbcType == Types.LONGNVARCHAR
                        || jdbcType == Types.CLOB || jdbcType == Types.NCLOB;
            case "NUMBER":
            case "MONEY":
                return jdbcType == Types.DECIMAL || jdbcType == Types.NUMERIC || jdbcType == Types.INTEGER
                        || jdbcType == Types.BIGINT || jdbcType == Types.SMALLINT || jdbcType == Types.TINYINT
                        || jdbcType == Types.FLOAT || jdbcType == Types.REAL || jdbcType == Types.DOUBLE;
            case "DATE":
                return jdbcType == Types.DATE || jdbcType == Types.TIMESTAMP || jdbcType == Types.TIMESTAMP_WITH_TIMEZONE;
            default:
                // Legacy BOs can contain platform-specific types. Their model type is compared above.
                return true;
        }
    }

    private static Map<String, JSONObject> fieldIndex(JSONArray rows, String nameKey) {
        Map<String, JSONObject> fields = new LinkedHashMap<>();
        for (int i = 0; i < rows.size(); i++) {
            JSONObject row = rows.getJSONObject(i);
            String name = upper(row.getString(nameKey));
            if (name.isEmpty() || fields.putIfAbsent(name, row) != null) {
                throw new McpServiceException("BO_FIELD_FORMAT_INVALID", "BO 字段标识缺失或重复: " + name);
            }
        }
        return fields;
    }

    private static String identifier(String name) {
        if (!name.matches("[A-Za-z_][A-Za-z0-9_]*")) {
            throw new McpServiceException("INVALID_ARGUMENT", "无法用于 BO 写入或物理表核对的标识: " + name);
        }
        return name;
    }

    private static String upper(String name) {
        return text(name).toUpperCase(Locale.ROOT);
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
