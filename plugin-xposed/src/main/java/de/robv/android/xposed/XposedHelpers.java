package de.robv.android.xposed;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * 模块最常用的一组反射工具，签名与真实 Xposed 的 {@code XposedHelpers} 一致。
 *
 * <p><b>为什么必须提供 {@code findAndHookMethod} 家族</b>：这是模块最常用的一组入口
 * （几乎每个模块的第一行就是它）。api82 里它的签名是</p>
 * <pre>
 *   public static XC_MethodHook.Unhook findAndHookMethod(
 *           Class&lt;?&gt; clazz, String methodName, Object... parameterTypesAndCallback)
 *   public static XC_MethodHook.Unhook findAndHookMethod(
 *           String className, ClassLoader classLoader, String methodName,
 *           Object... parameterTypesAndCallback)
 *   public static XC_MethodHook.Unhook findAndHookConstructor(
 *           Class&lt;?&gt; clazz, Object... parameterTypesAndCallback)
 *   public static XC_MethodHook.Unhook findAndHookConstructor(
 *           String className, ClassLoader classLoader, Object... parameterTypesAndCallback)
 * </pre>
 * <p>{@code parameterTypesAndCallback} 的约定是「参数类型在前、回调在最后」，
 * 最后一项必须是 {@link XC_MethodHook}（或它的子类）。早期本框架没有这几个方法，
 * 于是绝大多数模块一进 {@code handleLoadPackage} 就 {@code NoSuchMethodError} ——
 * 表现正是「模块能加载但什么都不做」。</p>
 *
 * <p>与 Xposed 的差别：查类失败统一抛 {@link ClassNotFoundError}（继承
 * {@link NoClassDefFoundError}），查方法/字段失败抛 {@link NoSuchMethodError} /
 * {@link NoSuchFieldError} —— 与真实 Xposed 相同，模块里的 catch 逻辑可以沿用。</p>
 */
public final class XposedHelpers {

    public static class ClassNotFoundError extends NoClassDefFoundError {
        private static final long serialVersionUID = 1L;

        private final Throwable detailCause;

        public ClassNotFoundError(String message) {
            this(message, null);
        }

        public ClassNotFoundError(String message, Throwable cause) {
            // NoClassDefFoundError 没有 (String, Throwable) 构造器（JDK/ART 一致），
            // 而且构造器里调 initCause() 会让 this 提前逃逸，所以自己存一份。
            super(message);
            this.detailCause = cause;
        }

        @Override
        public synchronized Throwable getCause() {
            return detailCause != null ? detailCause : super.getCause();
        }
    }

    private XposedHelpers() {
    }

    // ---------------------------------------------------------------------
    // Class
    // ---------------------------------------------------------------------

    // ---------------------------------------------------------------------
    // findAndHook*（api82 核心入口）
    // ---------------------------------------------------------------------

    /**
     * 找方法并 hook（api82 签名）。最后一项必须是 {@link XC_MethodHook}。
     *
     * @param clazz                  目标类
     * @param methodName             方法名
     * @param parameterTypesAndCallback 参数类型在前，回调在最后；无参时只给回调
     * @return 用于取消 hook 的句柄
     * @throws NoSuchMethodError    找不到方法（沿父类链找过）
     * @throws IllegalArgumentException 调用方没给回调，或回调不是最后一个参数
     */
    public static XC_MethodHook.Unhook findAndHookMethod(Class<?> clazz, String methodName,
                                                         Object... parameterTypesAndCallback) {
        Object[] parts = splitCallback(parameterTypesAndCallback);
        Method method = findMethodExact(clazz, methodName, typesWithoutCallback(parts));
        XC_MethodHook callback = callbackOf(parts);
        return XposedBridge.hookMethod(method, callback);
    }

    /** 见 {@link #findAndHookMethod(Class, String, Object...)}（api82 的按类名重载）。 */
    public static XC_MethodHook.Unhook findAndHookMethod(String className, ClassLoader classLoader,
                                                         String methodName,
                                                         Object... parameterTypesAndCallback) {
        return findAndHookMethod(findClass(className, classLoader), methodName,
                parameterTypesAndCallback);
    }

    /**
     * 找构造方法并 hook（api82 签名）。最后一项必须是 {@link XC_MethodHook}。
     */
    public static XC_MethodHook.Unhook findAndHookConstructor(Class<?> clazz,
                                                             Object... parameterTypesAndCallback) {
        Object[] parts = splitCallback(parameterTypesAndCallback);
        Constructor<?> constructor = findConstructorExact(clazz, typesWithoutCallback(parts));
        XC_MethodHook callback = callbackOf(parts);
        return XposedBridge.hookMethod(constructor, callback);
    }

    /** 见 {@link #findAndHookConstructor(Class, Object...)}（api82 的按类名重载）。 */
    public static XC_MethodHook.Unhook findAndHookConstructor(String className,
                                                             ClassLoader classLoader,
                                                             Object... parameterTypesAndCallback) {
        return findAndHookConstructor(findClass(className, classLoader), parameterTypesAndCallback);
    }

    /**
     * 按参数类型找构造方法。
     *
     * @throws NoSuchMethodError 找不到
     */
    public static Constructor<?> findConstructorExact(Class<?> clazz, Object... parameterTypes) {
        Class<?>[] types = toClassArray(parameterTypes);
        try {
            Constructor<?> constructor = clazz.getDeclaredConstructor(types);
            constructor.setAccessible(true);
            return constructor;
        } catch (NoSuchMethodException e) {
            throw new NoSuchMethodError(clazz.getName() + ".<init>" + describe(types));
        }
    }

    /**
     * 把 {@code parameterTypesAndCallback} 拆成「纯参数类型」：去掉最后一项回调。
     *
     * <p>api82 的约定是最后一项为回调；这里只校验「至少有一项且最后一项是
     * XC_MethodHook」，其余的按原样当参数类型。返回的数组<b>仍包含回调</b>，
     * 由 {@link #callbackOf(Object[])} 取。</p>
     */
    private static Object[] splitCallback(Object[] parameterTypesAndCallback) {
        if (parameterTypesAndCallback == null || parameterTypesAndCallback.length == 0) {
            throw new IllegalArgumentException(
                    "parameterTypesAndCallback must end with a XC_MethodHook");
        }
        Object last = parameterTypesAndCallback[parameterTypesAndCallback.length - 1];
        if (!(last instanceof XC_MethodHook)) {
            throw new IllegalArgumentException("last argument must be a XC_MethodHook, but was "
                    + (last == null ? "null" : last.getClass().getName()));
        }
        return parameterTypesAndCallback;
    }

    /** 从拆分结果里取回调（最后一项）。 */
    private static XC_MethodHook callbackOf(Object[] parameterTypesAndCallback) {
        return (XC_MethodHook) parameterTypesAndCallback[parameterTypesAndCallback.length - 1];
    }

    /**
     * 去掉最后一项（回调）后的参数类型数组。
     *
     * <p>直接复用 {@link #toClassArray(Object[])} 会把回调本身也当参数类型，
     * 所以这里单独切一刀。</p>
     */
    static Object[] typesWithoutCallback(Object[] parameterTypesAndCallback) {
        Object[] parts = splitCallback(parameterTypesAndCallback);
        Object[] types = new Object[parts.length - 1];
        System.arraycopy(parts, 0, types, 0, types.length);
        return types;
    }

    public static Class<?> findClass(String className, ClassLoader classLoader) {
        if (classLoader == null) {
            classLoader = ClassLoader.getSystemClassLoader();
        }
        try {
            return Class.forName(className, false, classLoader);
        } catch (ClassNotFoundException e) {
            throw new ClassNotFoundError("Class not found: " + className, e);
        }
    }

    public static Class<?> findClassIfExists(String className, ClassLoader classLoader) {
        try {
            return findClass(className, classLoader);
        } catch (ClassNotFoundError e) {
            return null;
        }
    }

    // ---------------------------------------------------------------------
    // Object / field
    // ---------------------------------------------------------------------

    public static Object getObjectField(Object obj, String fieldName) {
        return getFieldValue(obj, findFieldRecursive(obj.getClass(), fieldName));
    }

    public static boolean getBooleanField(Object obj, String fieldName) {
        return (Boolean) getObjectField(obj, fieldName);
    }

    public static int getIntField(Object obj, String fieldName) {
        return (Integer) getObjectField(obj, fieldName);
    }

    public static long getLongField(Object obj, String fieldName) {
        return (Long) getObjectField(obj, fieldName);
    }

    public static void setObjectField(Object obj, String fieldName, Object value) {
        setFieldValue(obj, findFieldRecursive(obj.getClass(), fieldName), value);
    }

    public static void setBooleanField(Object obj, String fieldName, boolean value) {
        setObjectField(obj, fieldName, value);
    }

    public static void setIntField(Object obj, String fieldName, int value) {
        setObjectField(obj, fieldName, value);
    }

    public static void setLongField(Object obj, String fieldName, long value) {
        setObjectField(obj, fieldName, value);
    }

    public static Object getStaticObjectField(Class<?> clazz, String fieldName) {
        return getFieldValue(null, findFieldRecursive(clazz, fieldName));
    }

    public static void setStaticObjectField(Class<?> clazz, String fieldName, Object value) {
        setFieldValue(null, findFieldRecursive(clazz, fieldName), value);
    }

    /**
     * 沿继承链找字段（先本类，再父类）。真实 Xposed 只查本类，
     * 这里放宽了 —— 模块 hook 系统类时父类字段才是常见需求。
     */
    public static Field findFieldRecursive(Class<?> clazz, String fieldName) {
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                Field field = c.getDeclaredField(fieldName);
                field.setAccessible(true);
                return field;
            } catch (NoSuchFieldException ignored) {
                // 继续往父类找
            }
        }
        throw new NoSuchFieldError("No field " + fieldName + " in class " + clazz.getName());
    }

    public static Object getFieldValue(Object obj, Field field) {
        try {
            return field.get(obj);
        } catch (IllegalAccessException e) {
            // setAccessible(true) 之后不该发生；真发生了就退化成抛运行时异常
            throw new IllegalAccessError(e.getMessage());
        }
    }

    public static void setFieldValue(Object obj, Field field, Object value) {
        try {
            field.set(obj, value);
        } catch (IllegalAccessException e) {
            throw new IllegalAccessError(e.getMessage());
        }
    }

    // ---------------------------------------------------------------------
    // Method
    // ---------------------------------------------------------------------

    /**
     * 按名字 + 参数类型找方法；{@code parameterTypes} 为 null 或空数组时按「无参」找。
     *
     * <p>找不到时先在父类里找同名同参方法，仍找不到抛 {@link NoSuchMethodError}。</p>
     */
    public static Method findMethodExact(Class<?> clazz, String methodName, Object... parameterTypes)
            throws NoSuchMethodError {
        Class<?>[] types = toClassArray(parameterTypes);
        for (Class<?> type : types) {
            if (type == null) {
                // argTypes(null) 会给出 null；无法据此定位重载，交给调用方退化处理
                throw new NoSuchMethodError(clazz.getName() + "#" + methodName
                        + " cannot be resolved from null arguments, use findMethodExact with Class args");
            }
        }
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            try {
                Method method = c.getDeclaredMethod(methodName, types);
                method.setAccessible(true);
                return method;
            } catch (NoSuchMethodException ignored) {
                // 继续往父类找
            }
        }
        throw new NoSuchMethodError(clazz.getName() + "#" + methodName + describe(types));
    }

    /**
     * 在指定类及其父类里找「最匹配」的方法（api82 语义）。
     *
     * <p>匹配顺序：</p>
     * <ol>
     *   <li>先按 {@code parameterTypes} 精确找（含父类链）；</li>
     *   <li>找不到就按<b>参数可赋值性</b>逐个筛选同名同参数个数的方法，
     *       选第一个可用的（先本类、再父类）。</li>
     * </ol>
     *
     * <p><b>绝不能在有重载时直接抛 "ambiguous"</b>：{@code Method#setAccessible}
     * 这类方法在不同 API 级别上重载数量不同，模块只传参数值（{@code callMethod(obj,
     * "setAccessible", true)}）时拿不到精确签名，按名字硬判重载会误报 ——
     * 真机上就是这样把整个模块的 hook 全部挡掉的。</p>
     */
    public static Method findMethodBestMatch(Class<?> clazz, String methodName, Object... parameterTypes) {
        try {
            return findMethodExact(clazz, methodName, parameterTypes);
        } catch (NoSuchMethodError ignored) {
            // 退化成「按参数可赋值性挑重载」
        }
        Method method = findMethodByAssignability(clazz, methodName, parameterTypes);
        if (method != null) {
            return method;
        }
        throw new NoSuchMethodError("No method " + clazz.getName() + '#' + methodName
                + " matching " + describe(toClassArray(parameterTypes)));
    }

    /**
     * 按「传入值能否赋给形参」挑选重载。用于 {@code callMethod(obj, name, args...)}。
     *
     * @param clazz      起始类（含父类链）
     * @param methodName 方法名
     * @param args       实际参数值
     */
    public static Method findMethodBestMatch(Class<?> clazz, String methodName,
                                             Object[] args, Class<?>... parameterTypes) {
        try {
            return findMethodExact(clazz, methodName, (Object[]) parameterTypes);
        } catch (NoSuchMethodError ignored) {
            // 继续按值匹配
        }
        Method method = findMethodByAssignability(clazz, methodName, args);
        if (method != null) {
            return method;
        }
        throw new NoSuchMethodError("No method " + clazz.getName() + '#' + methodName
                + " for args " + java.util.Arrays.toString(args));
    }

    /**
     * 沿继承链找同名、参数个数相同、且每个实参都能赋给对应形参的方法。
     *
     * <p>返回第一个命中的（本类优先）。找不到返回 null。</p>
     */
    private static Method findMethodByAssignability(Class<?> clazz, String methodName, Object[] args) {
        Object[] values = args == null ? new Object[0] : args;
        for (Class<?> c = clazz; c != null; c = c.getSuperclass()) {
            for (Method candidate : c.getDeclaredMethods()) {
                if (!candidate.getName().equals(methodName)) {
                    continue;
                }
                if (!accepts(candidate.getParameterTypes(), values)) {
                    continue;
                }
                candidate.setAccessible(true);
                return candidate;
            }
        }
        return null;
    }

    /** 形参列表能否接收这组实参（含基本类型的装箱匹配）。 */
    private static boolean accepts(Class<?>[] types, Object[] values) {
        if (types.length != values.length) {
            return false;
        }
        for (int i = 0; i < types.length; i++) {
            Class<?> type = types[i];
            Object value = values[i];
            if (value == null) {
                if (type.isPrimitive()) {
                    return false;
                }
                continue;
            }
            if (type.isAssignableFrom(value.getClass())) {
                continue;
            }
            if (!isPrimitiveMatch(type, value)) {
                return false;
            }
        }
        return true;
    }

    public static Object callMethod(Object obj, String methodName, Object... args) {
        Object[] methodArgs = args == null ? new Object[0] : args;
        // 按「实参值」匹配重载：只传 Class 列表无法区分 setAccessible(boolean) 这类
        // 基本类型形参（Boolean.class != boolean.class），会误判成找不到。
        Method method = findMethodByAssignability(obj.getClass(), methodName, methodArgs);
        if (method == null) {
            throw new NoSuchMethodError("No method " + obj.getClass().getName() + '#'
                    + methodName + " for args " + java.util.Arrays.toString(methodArgs));
        }
        return invoke(method, obj, methodArgs);
    }

    public static Object callMethod(Object obj, Method method, Object... args) {
        return invoke(method, obj, args);
    }

    /** 非 varargs 的真实调用点：避免转调时出现 varargs 警告。 */
    private static Object invoke(Method method, Object obj, Object[] args) {
        try {
            return method.invoke(obj, args);
        } catch (java.lang.reflect.InvocationTargetException e) {
            Throwable cause = e.getTargetException();
            if (cause instanceof RuntimeException) {
                throw (RuntimeException) cause;
            }
            if (cause instanceof Error) {
                throw (Error) cause;
            }
            throw new RuntimeException(cause);
        } catch (IllegalAccessException e) {
            throw new IllegalAccessError(e.getMessage());
        }
    }

    public static Object callStaticMethod(Class<?> clazz, String methodName, Object... args) {
        Object[] methodArgs = args == null ? new Object[0] : args;
        Method method = findMethodByAssignability(clazz, methodName, methodArgs);
        if (method == null) {
            throw new NoSuchMethodError("No method " + clazz.getName() + '#'
                    + methodName + " for args " + java.util.Arrays.toString(methodArgs));
        }
        return invoke(method, null, methodArgs);
    }

    public static Object callStaticMethod(Class<?> clazz, Method method, Object... args) {
        return callMethod(null, method, args);
    }

    public static Object newInstance(Class<?> clazz, Object... args) {
        for (java.lang.reflect.Constructor<?> constructor : clazz.getDeclaredConstructors()) {
            if (!isAssignable(constructor.getParameterTypes(), args)) {
                continue;
            }
            constructor.setAccessible(true);
            try {
                return constructor.newInstance(args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                Throwable cause = e.getTargetException();
                if (cause instanceof RuntimeException) {
                    throw (RuntimeException) cause;
                }
                if (cause instanceof Error) {
                    throw (Error) cause;
                }
                throw new RuntimeException(cause);
            } catch (Exception e) {
                throw new RuntimeException("Unable to instantiate " + clazz.getName(), e);
            }
        }
        throw new NoSuchMethodError("No matching constructor in " + clazz.getName());
    }

    private static boolean isAssignable(Class<?>[] types, Object[] args) {
        if (types.length != args.length) {
            return false;
        }
        for (int i = 0; i < types.length; i++) {
            Class<?> type = types[i];
            Object arg = args[i];
            if (arg == null) {
                if (type.isPrimitive()) {
                    return false;
                }
                continue;
            }
            if (!type.isAssignableFrom(arg.getClass()) && !isPrimitiveMatch(type, arg)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPrimitiveMatch(Class<?> type, Object arg) {
        if (!type.isPrimitive()) {
            return false;
        }
        return (type == boolean.class && arg instanceof Boolean)
                || (type == byte.class && arg instanceof Byte)
                || (type == char.class && arg instanceof Character)
                || (type == short.class && arg instanceof Short)
                || (type == int.class && arg instanceof Integer)
                || (type == long.class && arg instanceof Long)
                || (type == float.class && arg instanceof Float)
                || (type == double.class && arg instanceof Double);
    }

    private static Class<?>[] toClassArray(Object[] parameterTypes) {
        if (parameterTypes == null) {
            return new Class<?>[0];
        }
        Class<?>[] types = new Class<?>[parameterTypes.length];
        for (int i = 0; i < parameterTypes.length; i++) {
            Object value = parameterTypes[i];
            types[i] = value instanceof Class ? (Class<?>) value : value.getClass();
        }
        return types;
    }

    private static String describe(Class<?>[] types) {
        StringBuilder builder = new StringBuilder("(");
        for (int i = 0; i < types.length; i++) {
            if (i > 0) {
                builder.append(", ");
            }
            builder.append(types[i] == null ? "null" : types[i].getName());
        }
        return builder.append(')').toString();
    }
}
