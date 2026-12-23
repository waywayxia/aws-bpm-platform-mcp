package com.awspaas.user.apps.tools.mcpserver.util;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * JDK 8 兼容的不可变集合工厂。
 *
 * <p>对应原 6.4/7.x 源码中使用的 JDK 9+ API：{@code List.of} / {@code Map.of} /
 * {@code Set.of} / {@code List.copyOf} / {@code Set.copyOf} / {@code Map.copyOf}。
 * 6.3GA 平台运行在 JDK 1.8，这些方法均不存在，统一收敛到本类。</p>
 */
public final class Compat {

    private Compat() {
    }

    public static <T> List<T> listOf() {
        return Collections.emptyList();
    }

    public static <T> List<T> listOf(T first) {
        return Collections.singletonList(first);
    }

    @SafeVarargs
    public static <T> List<T> listOf(T... items) {
        if (items == null || items.length == 0) {
            return Collections.emptyList();
        }
        List<T> copy = new ArrayList<T>(items.length);
        Collections.addAll(copy, items);
        return Collections.unmodifiableList(copy);
    }

    public static <T> List<T> copyOfList(Collection<? extends T> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<T>(values));
    }

    public static <T> Set<T> setOf() {
        return Collections.emptySet();
    }

    @SafeVarargs
    public static <T> Set<T> setOf(T... items) {
        if (items == null || items.length == 0) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(new LinkedHashSet<T>(Arrays.asList(items)));
    }

    public static <T> Set<T> copyOfSet(Collection<? extends T> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(new LinkedHashSet<T>(values));
    }

    public static <K, V> Map<K, V> mapOf() {
        return Collections.emptyMap();
    }

    public static <K, V> Map<K, V> mapOf(K k1, V v1) {
        Map<K, V> map = new LinkedHashMap<K, V>(4);
        map.put(k1, v1);
        return Collections.unmodifiableMap(map);
    }

    public static <K, V> Map<K, V> mapOf(K k1, V v1, K k2, V v2) {
        Map<K, V> map = new LinkedHashMap<K, V>(8);
        map.put(k1, v1);
        map.put(k2, v2);
        return Collections.unmodifiableMap(map);
    }

    public static <K, V> Map<K, V> mapOf(K k1, V v1, K k2, V v2, K k3, V v3) {
        Map<K, V> map = new LinkedHashMap<K, V>(8);
        map.put(k1, v1);
        map.put(k2, v2);
        map.put(k3, v3);
        return Collections.unmodifiableMap(map);
    }

    public static <K, V> Map<K, V> copyOfMap(Map<? extends K, ? extends V> values) {
        if (values == null || values.isEmpty()) {
            return Collections.emptyMap();
        }
        return Collections.unmodifiableMap(new LinkedHashMap<K, V>(values));
    }

    /** 对应 JDK 11+ 的 {@code String#isBlank()}。 */
    public static boolean isBlank(String value) {
        return value == null || value.trim().isEmpty();
    }

    /** 对应 JDK 11+ 的 {@code String#strip()}。 */
    public static String strip(String value) {
        return value == null ? null : value.trim();
    }
}
