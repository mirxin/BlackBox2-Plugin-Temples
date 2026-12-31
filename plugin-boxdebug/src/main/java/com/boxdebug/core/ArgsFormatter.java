package com.boxdebug.core;

import java.lang.reflect.Array;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.Map;

/**
 * Hook 参数显示规则：尽量把参数的真实内容完整打出来。
 *
 * <p>以前这里对任何非基本类型的参数都返回 {@code Object?}，String 也只留 80 个字符，
 * 于是 Hook 到的 {@code Bundle}、{@code Intent}、自定义 bean 全都看不见值。现在改成：</p>
 * <ul>
 *   <li>String / CharSequence 完整输出，只在一个非常大的上限上截断（防止个别方法刷爆内存）；</li>
 *   <li>数组、Collection、Map 逐个元素展开，展开深度有上限；</li>
 *   <li>其他对象调用 {@code toString()}，同样是完整输出；调用失败退化成
 *       {@code 类名@hash}，而不是把整条参数吃掉。</li>
 * </ul>
 *
 * <p>这些工作都在 Hook 回调里同步执行，所以每个参数都有硬上限，并且用
 * {@link IdentityHashMap} 挡住自引用导致的无限递归。</p>
 */
public final class ArgsFormatter {

    /** 单个参数的字符上限。够长，能把常见 bean / json 完整看完。 */
    private static final int MAX_ARG_LENGTH = 4000;
    /** 一条完整参数列表的字符上限。 */
    private static final int MAX_TOTAL_LENGTH = 12000;
    /** 容器展开深度。 */
    private static final int MAX_DEPTH = 3;
    /** 容器最多展开多少个元素，剩下的用 ... 略过。 */
    private static final int MAX_ELEMENTS = 64;

    private ArgsFormatter() {
    }

    public static String format(Object[] args) {
        if (args == null || args.length == 0) {
            return "(无参数)";
        }
        StringBuilder builder = new StringBuilder();
        IdentityHashMap<Object, Boolean> visiting = new IdentityHashMap<>();
        for (int i = 0; i < args.length; i++) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append('[').append(i).append("] ");
            append(builder, args[i], visiting, 0);
            if (builder.length() > MAX_TOTAL_LENGTH) {
                builder.setLength(MAX_TOTAL_LENGTH);
                builder.append(" ...(参数过多，已截断)");
                break;
            }
        }
        return builder.toString();
    }

    /** 单个值的展示形式，供详情页复用。 */
    public static String describe(Object value) {
        StringBuilder builder = new StringBuilder();
        append(builder, value, new IdentityHashMap<>(), 0);
        return builder.toString();
    }

    private static void append(StringBuilder builder, Object value,
                               IdentityHashMap<Object, Boolean> visiting, int depth) {
        int start = builder.length();
        try {
            appendValue(builder, value, visiting, depth);
        } catch (Throwable error) {
            builder.setLength(start);
            builder.append(fallback(value, error));
        }
    }

    private static void appendValue(StringBuilder builder, Object value,
                                    IdentityHashMap<Object, Boolean> visiting, int depth) {
        if (value == null) {
            builder.append("null");
            return;
        }
        if (value instanceof CharSequence) {
            appendText(builder, value.toString());
            return;
        }
        if (value instanceof Character) {
            builder.append('\'').append(value).append('\'');
            return;
        }
        if (value instanceof Boolean || value instanceof Number || value instanceof Enum) {
            builder.append(clip(String.valueOf(value), MAX_ARG_LENGTH));
            return;
        }
        if (depth >= MAX_DEPTH) {
            builder.append(clip(String.valueOf(value), MAX_ARG_LENGTH));
            return;
        }
        if (visiting.containsKey(value)) {
            builder.append("<循环引用 ").append(value.getClass().getName()).append('>');
            return;
        }

        Class<?> type = value.getClass();
        if (type.isArray()) {
            appendArray(builder, value, visiting, depth);
            return;
        }
        if (value instanceof Map) {
            appendMap(builder, (Map<?, ?>) value, visiting, depth);
            return;
        }
        if (value instanceof Collection) {
            appendCollection(builder, (Collection<?>) value, visiting, depth);
            return;
        }

        visiting.put(value, Boolean.TRUE);
        try {
            // 大多数 Android / 业务对象都实现了有意义的 toString()（Bundle、Intent、HashMap
            // 之类），这就是用户想要看到的「完整参数」。
            String text = value.toString();
            if (text == null || text.isEmpty()) {
                builder.append(type.getName()).append('@')
                        .append(Integer.toHexString(System.identityHashCode(value)));
            } else {
                builder.append(clip(text, MAX_ARG_LENGTH));
            }
        } finally {
            visiting.remove(value);
        }
    }

    private static void appendArray(StringBuilder builder, Object array,
                                    IdentityHashMap<Object, Boolean> visiting, int depth) {
        int length = Array.getLength(array);
        builder.append(clip(componentName(array.getClass()), 120))
                .append('[').append(length).append("] {");
        visiting.put(array, Boolean.TRUE);
        try {
            int limit = Math.min(length, MAX_ELEMENTS);
            for (int i = 0; i < limit; i++) {
                if (i > 0) {
                    builder.append(", ");
                }
                append(builder, Array.get(array, i), visiting, depth + 1);
            }
            if (length > limit) {
                builder.append(", ... 共 ").append(length).append(" 项");
            }
        } finally {
            visiting.remove(array);
        }
        builder.append('}');
    }

    private static void appendCollection(StringBuilder builder, Collection<?> collection,
                                         IdentityHashMap<Object, Boolean> visiting, int depth) {
        builder.append(simpleName(collection.getClass())).append('[')
                .append(collection.size()).append("] {");
        visiting.put(collection, Boolean.TRUE);
        try {
            int index = 0;
            for (Object element : collection) {
                if (index > 0) {
                    builder.append(", ");
                }
                if (index >= MAX_ELEMENTS) {
                    builder.append("... 共 ").append(collection.size()).append(" 项");
                    break;
                }
                append(builder, element, visiting, depth + 1);
                index++;
            }
        } finally {
            visiting.remove(collection);
        }
        builder.append('}');
    }

    private static void appendMap(StringBuilder builder, Map<?, ?> map,
                                  IdentityHashMap<Object, Boolean> visiting, int depth) {
        builder.append(simpleName(map.getClass())).append('{')
                .append(map.size()).append("} {");
        visiting.put(map, Boolean.TRUE);
        try {
            int index = 0;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (index > 0) {
                    builder.append(", ");
                }
                if (index >= MAX_ELEMENTS) {
                    builder.append("... 共 ").append(map.size()).append(" 项");
                    break;
                }
                append(builder, entry.getKey(), visiting, depth + 1);
                builder.append('=');
                append(builder, entry.getValue(), visiting, depth + 1);
                index++;
            }
        } finally {
            visiting.remove(map);
        }
        builder.append('}');
    }

    private static void appendText(StringBuilder builder, String text) {
        builder.append('"').append(clip(text, MAX_ARG_LENGTH)).append('"');
    }

    private static String clip(String text, int limit) {
        if (text == null) {
            return "null";
        }
        if (text.length() <= limit) {
            return text;
        }
        return text.substring(0, limit) + " ...(共 " + text.length() + " 字符)";
    }

    private static String fallback(Object value, Throwable error) {
        if (value == null) {
            return "null";
        }
        return value.getClass().getName() + "@"
                + Integer.toHexString(System.identityHashCode(value))
                + "(toString 失败: " + error.getClass().getSimpleName() + ")";
    }

    private static String componentName(Class<?> arrayType) {
        Class<?> component = arrayType.getComponentType();
        if (component == null) {
            return "array";
        }
        return simpleName(component) + "[]";
    }

    private static String simpleName(Class<?> type) {
        if (type == null) {
            return "?";
        }
        String name = type.getName();
        int dot = name.lastIndexOf('.');
        return dot < 0 ? name : name.substring(dot + 1);
    }
}
