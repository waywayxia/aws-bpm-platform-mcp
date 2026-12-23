package com.awspaas.user.apps.tools.mcpserver.service;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Compares the persisted process settings through the 6.3 designer's read representation. */
final class ProcessReadback {
    private static final Pattern JS_UNICODE = Pattern.compile("%u([0-9a-fA-F]{4})");
    private static final String[] PROCESS_PROPERTIES = {
            "categoryName", "processGroupName", "versionId", "defaultInstanceTitle",
            "trackDiagramType", "cancelProcessExclusiveRule", "timeDurationText", "wariningTimeDurationText",
            "dataTrigger", "notifyConfig", "description", "executionListeners", "processVars"
    };
    private static final String[] NODE_PROPERTIES = {
            "name", "processElemenetType", "defaultSequenceFlow", "gatewayDirection",
            "branchGatewayType", "incomingGatewayType", "routeType", "routeClazzName", "routeRef",
            "routeTxt", "routeJSONObject", "roleIds", "performerOwner", "humanPerformerName",
            "potentialOwnerName", "humanPerformer", "potentialOwnerModel", "sequential",
            "dynamicBehaviorType", "isClaimTask", "isDelegateTask", "isAddUser", "isRemoveUser", "addressConfig",
            "loopCardinality", "completionCondition", "buttons", "executionListeners", "operatingAuthorization"
    };
    private static final String[] FORM_PROPERTIES = {"formId", "orderIndex", "historyConfig", "copyConfig", "boPropertys"};
    private static final String[] COMMENT_PROPERTIES = {
            "actionName", "actionType", "default", "isDefault", "defaultMsg", "isValidateForm", "validateForm",
            "targetDefId", "compensateSQL", "remindType", "remindClazz", "orderIndex", "msgRequired"
    };

    private ProcessReadback() {
    }

    static boolean verify(JSONObject expected, JSONObject actual, boolean creating, List<String> errors) {
        ReadbackReport report = new ReadbackReport("PROCESS", errors);
        JSONObject actualProperties = propertyObject(actual.get("processProperties"));
        JSONObject actualElements = actual.getJSONObject("elements");
        if (actualElements == null || actualElements.isEmpty()) {
            report.mismatch("elements");
            return report.verified();
        }
        String groupId = text(actualProperties.get("processGroupId"));
        if (groupId.isEmpty()) {
            report.mismatch("processProperties.processGroupId");
        }
        if (creating) {
            report.check("processProperties.versionStatus", "0", scalar(actualProperties.get("versionStatus")));
        }
        try {
            report.compare(project(expected, creating), project(actual, creating));
        } catch (ClassCastException | com.alibaba.fastjson.JSONException e) {
            throw new McpServiceException("PROCESS_READBACK_FORMAT_INVALID", "流程元素或业务属性结构无法核对", e);
        }
        return report.verified();
    }

    static JSONObject project(JSONObject define, boolean creating) {
        JSONObject result = pick(define, "processName", "processDocument");
        JSONObject props = propertyObject(define.get("processProperties"));
        JSONObject process = pick(props, PROCESS_PROPERTIES);
        if (!creating) {
            process.put("processGroupId", text(props.get("processGroupId")));
            process.put("versionStatus", scalar(props.get("versionStatus")));
        }
        JSONArray signals=props.getJSONArray("signals");
        if (signals!=null && !signals.isEmpty()) {
            List<String> names=new ArrayList<>();
            for (int i=0;i<signals.size();i++) names.add(signals.getJSONObject(i).getString("name"));
            Collections.sort(names);process.put("signals",names);
        }
        result.put("processProperties", process);

        JSONObject elements = define.getJSONObject("elements");
        JSONObject projected = new JSONObject(true);
        for (Map.Entry<String, Object> item : elements.entrySet()) {
            JSONObject element = (JSONObject) item.getValue();
            JSONObject selected = pick(element, "id", "type", "name", "bpmnName", "title", "from", "to", "defaultLine");
            JSONObject aws = propertiesOf(element);
            if (aws != null || "Node".equals(element.getString("type")) || "Linker".equals(element.getString("type"))) {
                selected.put("AWSProperties", aws == null ? null : elementProperties(element, aws));
            }
            projected.put(item.getKey(), selected);
        }
        result.put("elements", projected);
        return result;
    }

    private static JSONObject elementProperties(JSONObject element, JSONObject aws) {
        if ("Linker".equals(element.getString("type"))) {
            return pick(aws, "name", "conditionItem", "compensateSQL", "orderIndex");
        }
        JSONObject result = pick(aws, NODE_PROPERTIES);
        // Older definitions omit the false flag. A true value must still survive the round trip.
        if (!aws.getBooleanValue("isClaimTask")) result.remove("isClaimTask");
        if (SignalWait63.SHAPE.equals(element.getString("name"))) {
            JSONArray defs=aws.getJSONArray("eventDefinitions");
            if (defs!=null) result.put("eventDefinitions",projectedArray(defs,new String[]{"extension"},false));
        }
        result.put("incoming", references(aws.getJSONArray("incoming")));
        result.put("outgoing", references(aws.getJSONArray("outgoing")));
        result.put("formSets", projectedArray(aws.getJSONArray("formSets"), FORM_PROPERTIES, false));
        result.put("commentModels", projectedArray(aws.getJSONArray("commentModels"), COMMENT_PROPERTIES, true));
        return result;
    }

    private static List<String> references(JSONArray values) {
        List<String> ids = new ArrayList<>();
        if (values != null) {
            for (Object value : values) {
                ids.add(value instanceof JSONObject ? ((JSONObject) value).getString("id") : text(value));
            }
        }
        Collections.sort(ids);
        return ids;
    }

    private static List<JSONObject> projectedArray(JSONArray values, String[] keys, boolean comments) {
        List<JSONObject> result = new ArrayList<>();
        if (values == null) {
            return result;
        }
        for (int i = 0; i < values.size(); i++) {
            JSONObject selected = pick(values.getJSONObject(i), keys);
            // 6.3 drops the generated -1 message-required default from its read representation.
            if (comments && "-1".equals(selected.getString("msgRequired"))) {
                selected.remove("msgRequired");
            }
            result.add(selected);
        }
        return result;
    }

    static JSONObject propertiesOf(JSONObject element) {
        JSONArray attributes = element.getJSONArray("dataAttributes");
        if (attributes != null) {
            for (int i = 0; i < attributes.size(); i++) {
                JSONObject attribute = attributes.getJSONObject(i);
                if ("AWSProperties".equals(attribute.getString("name"))) {
                    // Decode native %uXXXX once, before %XX. A literal %25uXXXX must remain distinguishable.
                    Object value=attribute.get("value");
                    if (value instanceof String && ((String)value).startsWith("%"))
                        value=JS_UNICODE.matcher((String)value).replaceAll("%5Cu$1");
                    return propertyObject(value);
                }
            }
        }
        return null;
    }

    private static JSONObject propertyObject(Object value) {
        if (value instanceof JSONObject) {
            return (JSONObject) value;
        }
        String encoded = text(value);
        String decoded = encoded.startsWith("{") ? encoded : ProcessDefineBuilder.urlDecode(encoded);
        try {
            JSONObject result = JSON.parseObject(decoded);
            if (result != null) {
                return result;
            }
        } catch (RuntimeException e) {
            throw new McpServiceException("PROCESS_READBACK_FORMAT_INVALID", "无法解析流程业务属性", e);
        }
        throw new McpServiceException("PROCESS_READBACK_FORMAT_INVALID", "流程业务属性为空");
    }

    private static JSONObject pick(JSONObject source, String... keys) {
        JSONObject selected = new JSONObject(true);
        for (String key : keys) {
            Object value = normalize(source.get(key), key);
            if (value != null && !"".equals(value) && !Collections.emptyList().equals(value)
                    && !Collections.emptyMap().equals(value)) {
                selected.put(key, value);
            }
        }
        return selected;
    }

    private static Object normalize(Object value, String key) {
        if (value instanceof Map<?, ?>) {
            Map<String, Object> result = new LinkedHashMap<>();
            ((Map<?, ?>) value).forEach((name, child) -> result.put(name.toString(), normalize(child, name.toString())));
            return result;
        }
        if (value instanceof List<?>) {
            List<Object> result = new ArrayList<>();
            for (Object child : (List<?>) value) {
                result.add(normalize(child, key));
            }
            // 6.3 returns event groups in platform order. Stable sort preserves same-event order.
            if ("executionListeners".equals(key) && result.stream().allMatch(v -> v instanceof Map)) {
                result.sort(java.util.Comparator.comparing(v -> text(((Map<?,?>) v).get("event"))));
            }
            return result;
        }
        if (value == null) {
            return null;
        }
        // The designer re-emits numeric 1 as 1.0 after a JavaScript JSON round trip.
        if ("completionCondition".equals(key) && value instanceof Number) {
            return new java.math.BigDecimal(value.toString()).stripTrailingZeros().toPlainString();
        }
        // Engine menu lookup matches the actual action label. Double-escaped text is a different label.
        String decoded = "actionName".equals(key) ? text(value) : scalar(value);
        if (("True".equals(decoded) || "False".equals(decoded))
                && (key.startsWith("is") || "modify".equals(key) || "display".equals(key)
                    || "default".equals(key) || "validateForm".equals(key) || "aCSetting".equals(key))) {
            return decoded.toLowerCase(java.util.Locale.ROOT);
        }
        if (isEmbeddedJson(key) && (decoded.startsWith("{") || decoded.startsWith("["))) {
            try {
                Object json = JSON.parse(decoded);
                if (json instanceof Map<?, ?> || json instanceof List<?>) {
                    return normalize(json, key);
                }
            } catch (RuntimeException ignored) {
                // A display label or expression may start with a bracket.
            }
        }
        return decoded;
    }

    private static boolean isEmbeddedJson(String key) {
        switch (key) {
            case "operatingAuthorization":
            case "dataTrigger":
            case "notifyConfig":
            case "routeTxt":
            case "routeJSONObject":
            case "historyConfig":
            case "copyConfig":
            case "executionListeners":
            case "processVars":
                return true;
            default:
                return false;
        }
    }

    static String scalar(Object value) {
        String text = ProcessDefineBuilder.unescapeUnicode(text(value));
        Matcher matcher = JS_UNICODE.matcher(text);
        StringBuffer decoded = new StringBuffer(text.length());
        while (matcher.find()) {
            String replacement = String.valueOf((char) Integer.parseInt(matcher.group(1), 16));
            matcher.appendReplacement(decoded, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(decoded);
        return decoded.toString();
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }
}
