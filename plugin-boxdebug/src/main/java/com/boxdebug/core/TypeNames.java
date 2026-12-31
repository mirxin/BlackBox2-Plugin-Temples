package com.boxdebug.core;

import java.util.List;

/** 类型名的短显示工具，只影响界面，不影响反射 / Hook。 */
public final class TypeNames {

    private TypeNames() {
    }

    public static String simple(String name) {
        if (name == null || name.isEmpty()) {
            return "";
        }
        if (name.endsWith("[]")) {
            return simple(name.substring(0, name.length() - 2)) + "[]";
        }
        int dot = name.lastIndexOf('.');
        return dot >= 0 ? name.substring(dot + 1) : name;
    }

    public static String joinSimple(List<String> names) {
        if (names == null || names.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append(simple(names.get(i)));
        }
        return builder.toString();
    }
}
