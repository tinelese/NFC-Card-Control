package io.github.tinelese.nfccardcontrol.hook;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.List;
import java.util.Arrays;
import java.util.Map;
import java.util.LinkedHashMap;

final class Reflect {
    private record Signature(String name, List<Class<?>> parameters) {}
    // ClassValue requires API 34. Keep a bounded cache owned by this module generation
    // instead; neither these entries nor cached members contain receiver instances.
    private static final Map<Class<?>, Members> MEMBERS = bounded(128);
    private static final class Members {
        final Map<Signature,Method> methods = bounded(64);
        final Map<String,Field> fields = bounded(64);
    }
    private static <K,V> Map<K,V> bounded(int limit) {
        return new LinkedHashMap<>(16, .75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<K,V> entry) { return size() > limit; }
        };
    }
    static void clear() { synchronized (MEMBERS) { MEMBERS.clear(); } }
    private static final Class<?>[] NO_TYPES = new Class<?>[0];
    private Reflect() {}
    static Object call(Object receiver, String name, Class<?>[] types, Object... args) throws Exception {
        Class<?> cls = receiver instanceof Class<?> c ? c : receiver.getClass();
        Signature signature = new Signature(name, List.copyOf(Arrays.asList(types)));
        Method m;
        synchronized (MEMBERS) {
            var methods = MEMBERS.computeIfAbsent(cls, type -> new Members()).methods;
            m = methods.get(signature);
            if (m == null) {
                m = cls.getMethod(name, types); m.setAccessible(true); methods.put(signature, m);
            }
        }
        try { return m.invoke(receiver instanceof Class<?> ? null : receiver, args); }
        catch (InvocationTargetException e) {
            if (e.getCause() instanceof Exception x) throw x;
            throw e;
        }
    }
    static Object call(Object receiver, String name) throws Exception {
        return call(receiver, name, NO_TYPES);
    }
    static Object fieldByType(Object receiver, String type) throws Exception {
        Field match;
        synchronized (MEMBERS) {
            var fields = MEMBERS.computeIfAbsent(receiver.getClass(), cls -> new Members()).fields;
            match = fields.get(type);
            if (match == null) {
                for (Class<?> cls = receiver.getClass(); cls != null; cls = cls.getSuperclass()) {
                    for (Field f : cls.getDeclaredFields()) if (f.getType().getName().equals(type)) {
                        if (match != null) throw new IllegalStateException("字段签名不唯一：" + type);
                        match = f;
                    }
                }
                if (match == null) throw new NoSuchFieldException(type);
                match.setAccessible(true); fields.put(type, match);
            }
        }
        return match.get(receiver);
    }
}
