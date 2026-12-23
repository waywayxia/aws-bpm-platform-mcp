package com.awspaas.user.apps.tools.mcpserver.service;

import com.awspaas.user.apps.tools.mcpserver.model.ModelChange;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 计算两个模型内容之间的结构化差异。
 *
 * <p>列表默认按索引比较，但当元素是带稳定标识（{@code name}、{@code id}、
 * {@code actionCode}、{@code toolName}）的对象时，改为按标识匹配。BO 字段、
 * 表单控件都属于后一种，按标识匹配才能避免插入一行导致后面全部报差异。
 */
public final class ModelDiffService {

    private static final String[] STABLE_KEYS = {"name", "id", "actionCode", "toolName"};

    public List<ModelChange> diff(Object base, Object desired) {
        List<ModelChange> changes = new ArrayList<>();
        diffValue("", base, desired, changes);
        return changes;
    }

    private void diffValue(String path, Object base, Object desired, List<ModelChange> out) {
        if (base == null && desired == null) {
            return;
        }
        if (base == null) {
            out.add(new ModelChange(path, ModelChange.OP_ADD, null, desired, null));
            return;
        }
        if (desired == null) {
            out.add(new ModelChange(path, ModelChange.OP_REMOVE, base, null, null));
            return;
        }
        if (base instanceof Map<?, ?> && desired instanceof Map<?, ?>) {
            diffMap(path, (Map<?, ?>) base, (Map<?, ?>) desired, out);
            return;
        }
        if (base instanceof List<?> && desired instanceof List<?>) {
            diffList(path, (List<?>) base, (List<?>) desired, out);
            return;
        }
        if (!Objects.equals(normalize(base), normalize(desired))) {
            out.add(new ModelChange(path, ModelChange.OP_REPLACE, base, desired, null));
        }
    }

    private void diffMap(String path, Map<?, ?> base, Map<?, ?> desired, List<ModelChange> out) {
        Set<String> keys = new LinkedHashSet<>();
        for (Object key : base.keySet()) {
            keys.add(String.valueOf(key));
        }
        for (Object key : desired.keySet()) {
            keys.add(String.valueOf(key));
        }
        List<String> ordered = new ArrayList<>(keys);
        Collections.sort(ordered);
        for (String key : ordered) {
            String childPath = path.isEmpty() ? key : path + "." + key;
            diffValue(childPath, base.get(key), desired.get(key), out);
        }
    }

    private void diffList(String path, List<?> base, List<?> desired, List<ModelChange> out) {
        Map<String, Object> baseKeyed = keyed(base);
        Map<String, Object> desiredKeyed = keyed(desired);
        if (baseKeyed != null && desiredKeyed != null) {
            diffKeyed(path, baseKeyed, desiredKeyed, out);
            return;
        }
        int max = Math.max(base.size(), desired.size());
        for (int i = 0; i < max; i++) {
            String childPath = path + "[" + i + "]";
            Object left = i < base.size() ? base.get(i) : null;
            Object right = i < desired.size() ? desired.get(i) : null;
            diffValue(childPath, left, right, out);
        }
    }

    private void diffKeyed(
            String path, Map<String, Object> base, Map<String, Object> desired, List<ModelChange> out) {
        for (Map.Entry<String, Object> entry : base.entrySet()) {
            String childPath = path + "[" + entry.getKey() + "]";
            if (!desired.containsKey(entry.getKey())) {
                out.add(new ModelChange(childPath, ModelChange.OP_REMOVE, entry.getValue(), null, null));
                continue;
            }
            diffValue(childPath, entry.getValue(), desired.get(entry.getKey()), out);
        }
        for (Map.Entry<String, Object> entry : desired.entrySet()) {
            if (!base.containsKey(entry.getKey())) {
                String childPath = path + "[" + entry.getKey() + "]";
                out.add(new ModelChange(childPath, ModelChange.OP_ADD, null, entry.getValue(), null));
            }
        }
        List<String> baseOrder = new ArrayList<>(base.keySet());
        List<String> desiredOrder = new ArrayList<>(desired.keySet());
        if (!baseOrder.equals(desiredOrder)) {
            out.add(new ModelChange(
                    path,
                    ModelChange.OP_REPLACE,
                    baseOrder,
                    desiredOrder,
                    "元素顺序发生变化"));
        }
    }

    /** 元素全部带稳定标识且标识不重复时，返回按标识索引的视图；否则返回 null。 */
    private Map<String, Object> keyed(List<?> list) {
        if (list.isEmpty()) {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>();
        for (Object element : list) {
            String key = stableKey(element);
            if (key == null || result.containsKey(key)) {
                return null;
            }
            result.put(key, element);
        }
        return result;
    }

    private String stableKey(Object element) {
        if (!(element instanceof Map<?, ?>)) {
            return null;
        }
        Map<?, ?> map = (Map<?, ?>) element;
        for (String candidate : STABLE_KEYS) {
            Object value = map.get(candidate);
            if (value != null && !String.valueOf(value).trim().isEmpty()) {
                return candidate + "=" + value;
            }
        }
        return null;
    }

    private Object normalize(Object value) {
        if ((value) instanceof Number) {
            Number number = (Number) (value);
            double asDouble = number.doubleValue();
            if (asDouble == Math.rint(asDouble) && !Double.isInfinite(asDouble)) {
                return Long.valueOf(number.longValue());
            }
            return asDouble;
        }
        return value;
    }
}
