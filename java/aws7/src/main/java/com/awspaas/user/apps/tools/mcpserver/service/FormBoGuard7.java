package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Designer-plus saves the main BO together with the form. Never infer a column deletion. */
final class FormBoGuard7 {
    private FormBoGuard7() {}

    static Set<String> names(Object rows, String key) {
        Set<String> result = new LinkedHashSet<>();
        if (!(rows instanceof Collection<?> fields))
            throw new McpServiceException("FORM_BO_FIELDS_UNKNOWN", "不能确定主表字段集合");
        for (Object row : fields) {
            if (!(row instanceof Map<?,?> field) || !(field.get(key) instanceof String name) || name.isBlank())
                throw new McpServiceException("FORM_BO_FIELDS_UNKNOWN", "无法识别主表字段名");
            String normalized = name.trim().toUpperCase(Locale.ROOT);
            if (!FormDefineBuilder.SYSTEM_FIELDS.contains(normalized)) result.add(normalized);
        }
        return result;
    }

    static Set<String> snapshot(Object content) {
        return names(((JSONObject) JSON.toJSON(content)).get("items"), "name");
    }

    static void protect(Collection<String> existing, Set<String> candidate) {
        Set<String> missing = new LinkedHashSet<>();
        for (String column : existing) {
            String name = column.toUpperCase(Locale.ROOT);
            if (!FormDefineBuilder.SYSTEM_FIELDS.contains(name) && !candidate.contains(name)) missing.add(name);
        }
        if (!missing.isEmpty()) throw new McpServiceException("FORM_BO_FIELD_LOSS",
                "表单保存会遗漏主 BO 字段，请保留并按需设 isDisplay=false: " + missing.stream().limit(10).toList());
    }

    static boolean verify(Set<String> expected, Object content, List<String> errors) {
        Set<String> observed = snapshot(content);
        if (observed.containsAll(expected)) return true;
        errors.add("RELATED_MODEL_MISMATCH: 主 BO 缺失字段 " + expected.stream()
                .filter(name -> !observed.contains(name)).limit(10).toList());
        return false;
    }
}
