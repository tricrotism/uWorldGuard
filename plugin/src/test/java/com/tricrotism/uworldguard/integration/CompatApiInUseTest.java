package com.tricrotism.uworldguard.integration;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.lang.invoke.MethodType;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Every class, method and field of WorldGuard that a known plugin uses is there with the same
 * signature. A missing one throws inside that plugin's own check, which then does not refuse anybody.
 */
class CompatApiInUseTest {

    private static final String LIST = "/worldguard-api-in-use.txt";

    @Test
    void everythingKnownPluginsUseIsThere() throws IOException {
        final List<String> missing = new ArrayList<>();
        int checked = 0;
        for (final String line : list()) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            checked++;
            if (!isThere(line)) {
                missing.add(line);
            }
        }
        assertTrue(checked > 400, "read only " + checked + " lines of " + LIST);
        assertEquals(List.of(), missing);
    }

    @Test
    void aMissingOrChangedMemberIsNoticed() {
        final String flag = "com/sk89q/worldguard/protection/flags/StateFlag";
        assertTrue(isThere("method static " + flag + " test ([L" + flag + "$State;)Z"));
        assertFalse(isThere("method " + flag + " test ([L" + flag + "$State;)Z"), "static");
        assertFalse(isThere("method static " + flag + " test ([L" + flag + "$State;)V"), "return type");
        assertFalse(isThere("method static " + flag + " tests ([L" + flag + "$State;)Z"), "name");
        assertFalse(isThere("class " + flag + "s"));
    }

    private static List<String> list() throws IOException {
        try (InputStream in = CompatApiInUseTest.class.getResourceAsStream(LIST)) {
            assertNotNull(in, LIST);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }

    private static boolean isThere(final String line) {
        final List<String> parts = new ArrayList<>(Arrays.asList(line.split(" ")));
        final String kind = parts.removeFirst();
        final boolean wantsStatic = parts.getFirst().equals("static");
        if (wantsStatic) {
            parts.removeFirst();
        }
        final Class<?> owner;
        try {
            owner = Class.forName(parts.getFirst().replace('/', '.'), false, CompatApiInUseTest.class.getClassLoader());
        } catch (final ClassNotFoundException e) {
            return false;
        }
        if (kind.equals("class")) {
            return true;
        }
        final Member member = kind.equals("field")
            ? field(owner, parts.get(1), parts.get(2))
            : method(owner, parts.get(1), parts.get(2));
        return member != null && Modifier.isStatic(member.getModifiers()) == wantsStatic
            && (Modifier.isPublic(member.getModifiers()) || Modifier.isProtected(member.getModifiers()));
    }

    private static Member field(final Class<?> owner, final String name, final String descriptor) {
        for (final Class<?> type : withSupertypes(owner)) {
            for (final Field field : type.getDeclaredFields()) {
                if (field.getName().equals(name) && field.getType().descriptorString().equals(descriptor)) {
                    return field;
                }
            }
        }
        return null;
    }

    private static Member method(final Class<?> owner, final String name, final String descriptor) {
        if (name.equals("<init>")) {
            for (final Constructor<?> constructor : owner.getDeclaredConstructors()) {
                if (MethodType.methodType(void.class, constructor.getParameterTypes()).descriptorString().equals(descriptor)) {
                    return constructor;
                }
            }
            return null;
        }
        for (final Class<?> type : withSupertypes(owner)) {
            for (final Method method : type.getDeclaredMethods()) {
                if (method.getName().equals(name) && MethodType.methodType(method.getReturnType(),
                    method.getParameterTypes()).descriptorString().equals(descriptor)) {
                    return method;
                }
            }
        }
        return null;
    }

    private static List<Class<?>> withSupertypes(final Class<?> owner) {
        final List<Class<?>> types = new ArrayList<>();
        types.add(owner);
        for (int i = 0; i < types.size(); i++) {
            final Class<?> type = types.get(i);
            if (type.getSuperclass() != null) {
                types.add(type.getSuperclass());
            }
            types.addAll(Arrays.asList(type.getInterfaces()));
        }
        types.add(Object.class);
        return types;
    }
}
