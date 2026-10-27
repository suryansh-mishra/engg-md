package lld.m05.proxyandcontrolledaccess;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Objects;

/** JDK dynamic proxy that records the outcome of every interface call and lets the original exception through. */
public final class AuditedProxy {
    private AuditedProxy() {}

    public static <T> T wrap(Class<T> type, T target, AuditLog log) {
        Objects.requireNonNull(target, "target");
        Objects.requireNonNull(log, "log");
        if (!type.isInterface()) {
            throw new IllegalArgumentException(type.getName() + " is not an interface");
        }
        InvocationHandler handler = (proxy, method, args) -> {
            if (method.getDeclaringClass() == Object.class) {
                return objectMethod(proxy, target, method, args);
            }
            try {
                Object result = invoke(target, method, args);
                log.record(method.getName() + " ok");
                return result;
            } catch (Throwable t) {
                log.record(method.getName() + " threw " + t.getClass().getSimpleName());
                throw t;
            }
        };
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static Object objectMethod(Object proxy, Object target, Method method, Object[] args) {
        return switch (method.getName()) {
            case "equals" -> proxy == args[0];
            case "hashCode" -> System.identityHashCode(proxy);
            default -> "Audited[" + target + "]";
        };
    }
}
