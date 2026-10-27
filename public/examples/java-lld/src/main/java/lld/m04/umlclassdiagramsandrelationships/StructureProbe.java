package lld.m04.umlclassdiagramsandrelationships;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * What a tool that "generates UML from code" can actually see: field types, method parameter types
 * and direct supertypes. It cannot see lifetimes, ownership or multiplicity lower bounds, which is
 * why aggregation versus composition has to be decided by a person and verified by tests.
 */
public final class StructureProbe {

    private StructureProbe() {
    }

    /** Types held in fields, looking one level into generic arguments such as {@code List<Player>}. */
    public static Set<Class<?>> fieldTypes(Class<?> type) {
        Set<Class<?>> found = new LinkedHashSet<>();
        for (Field field : type.getDeclaredFields()) {
            found.add(field.getType());
            if (field.getGenericType() instanceof ParameterizedType parameterized) {
                for (Type argument : parameterized.getActualTypeArguments()) {
                    if (argument instanceof Class<?> element) {
                        found.add(element);
                    }
                }
            }
        }
        return found;
    }

    public static Set<Class<?>> parameterTypes(Class<?> type) {
        Set<Class<?>> found = new LinkedHashSet<>();
        for (Method method : type.getDeclaredMethods()) {
            found.addAll(java.util.List.of(method.getParameterTypes()));
        }
        return found;
    }

    public static Set<Class<?>> directSupertypes(Class<?> type) {
        Set<Class<?>> found = new LinkedHashSet<>();
        if (type.getSuperclass() != null && type.getSuperclass() != Object.class) {
            found.add(type.getSuperclass());
        }
        found.addAll(java.util.List.of(type.getInterfaces()));
        return found;
    }
}
