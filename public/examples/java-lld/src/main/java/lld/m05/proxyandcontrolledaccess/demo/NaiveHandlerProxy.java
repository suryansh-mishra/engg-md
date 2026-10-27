package lld.m05.proxyandcontrolledaccess.demo;

import java.lang.reflect.Proxy;

/** Anti-example: forwards with Method.invoke and never unwraps InvocationTargetException. */
public final class NaiveHandlerProxy {
    private NaiveHandlerProxy() {}

    public static <T> T wrap(Class<T> type, T target) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> method.invoke(target, args)));
    }
}
