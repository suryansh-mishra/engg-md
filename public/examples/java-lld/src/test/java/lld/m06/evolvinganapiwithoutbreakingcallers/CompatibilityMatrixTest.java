package lld.m06.evolvinganapiwithoutbreakingcallers;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import lld.m06.evolvinganapiwithoutbreakingcallers.InMemoryCompiler.BytesClassLoader;
import lld.m06.evolvinganapiwithoutbreakingcallers.InMemoryCompiler.Result;
import org.junit.jupiter.api.Test;

/**
 * Each test compiles library v1 and a caller, then answers two separate questions about library v2:
 * does the OLD caller bytecode still run against it (binary compatibility), and does the caller SOURCE still
 * compile against it (source compatibility)? Everything happens in memory on the JDK 21 compiler.
 */
class CompatibilityMatrixTest {

    private static Map<String, String> sources(String... pairs) {
        Map<String, String> map = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            map.put(pairs[i], pairs[i + 1]);
        }
        return map;
    }

    private static Result compileOk(Map<String, String> sources, String... options) {
        Result r = InMemoryCompiler.compile(sources, options);
        assertTrue(r.success(), () -> "expected compilation to succeed: " + r.errors());
        return r;
    }

    private static Map<String, byte[]> only(Result r, String... classNames) {
        Map<String, byte[]> picked = new HashMap<>();
        r.classes().forEach((name, bytes) -> {
            for (String wanted : classNames) {
                if (name.equals(wanted) || name.startsWith(wanted + "$")) {
                    picked.put(name, bytes);
                }
            }
        });
        return picked;
    }

    /** Old caller bytes + new library bytes in one loader. */
    private static BytesClassLoader mixed(Result oldCaller, String callerClass, Result newLibrary) {
        Map<String, byte[]> bytes = new HashMap<>(newLibrary.classes());
        bytes.putAll(only(oldCaller, callerClass));
        return new BytesClassLoader(bytes);
    }

    private static Object invoke(ClassLoader loader, String className, String method) throws Throwable {
        try {
            return loader.loadClass(className).getMethod(method).invoke(null);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    private static final String CALLER_INT = """
            package compat;
            public final class Caller { public static int run() { return Lib.price(3); } }
            """;

    @Test
    void addingAMethodOrOverloadIsBinaryAndSourceCompatible() throws Throwable {
        String v1 = "package compat; public final class Lib { public static int price(int q) { return q * 2; } }";
        String v2 = "package compat; public final class Lib { public static int price(int q) { return q * 2; }"
                + " public static int price(int q, int discount) { return q * 2 - discount; } }";
        Result lib1 = compileOk(sources("compat.Lib", v1, "compat.Caller", CALLER_INT));
        Result lib2 = compileOk(sources("compat.Lib", v2));
        assertEquals(6, invoke(mixed(lib1, "compat.Caller", lib2), "compat.Caller", "run"));
        compileOk(sources("compat.Lib", v2, "compat.Caller", CALLER_INT));
    }

    @Test
    void changingAReturnTypeBreaksBinariesAtLinkTimeAndAlsoBreaksSource() {
        String v1 = "package compat; public final class Lib { public static int price(int q) { return q * 2; } }";
        String v2 = "package compat; public final class Lib { public static long price(int q) { return q * 2L; } }";
        Result lib1 = compileOk(sources("compat.Lib", v1, "compat.Caller", CALLER_INT));
        Result lib2 = compileOk(sources("compat.Lib", v2));
        BytesClassLoader loader = mixed(lib1, "compat.Caller", lib2);
        assertThrows(NoSuchMethodError.class, () -> invoke(loader, "compat.Caller", "run"),
                "descriptor (I)I no longer exists; the JVM links on the full descriptor");
        Result recompiled = InMemoryCompiler.compile(sources("compat.Lib", v2, "compat.Caller", CALLER_INT));
        assertTrue(!recompiled.success() && recompiled.errors().toString().contains("possible lossy conversion"),
                recompiled.errors()::toString);
    }

    private static final String DISCOUNT_V1 = """
            package compat;
            public interface Discount { int apply(int price); }
            """;
    private static final String TENTH = """
            package compat;
            public final class Tenth implements Discount { public int apply(int p) { return p - p / 10; } }
            """;
    private static final String DESCRIBE = """
            package compat;
            public final class Describe { public static String of(Discount d) { return d.name(); } }
            """;

    @Test
    void addingAnAbstractMethodToAnInterfaceKeepsTheClassLoadableButFailsOldImplementersAtTheCall() throws Throwable {
        String v2 = """
                package compat;
                public interface Discount { int apply(int price); String name(); }
                """;
        Result implementer1 = compileOk(sources("compat.Discount", DISCOUNT_V1, "compat.Tenth", TENTH));
        Result lib2 = compileOk(sources("compat.Discount", v2, "compat.Describe", DESCRIBE));
        Map<String, byte[]> bytes = new HashMap<>(lib2.classes());
        bytes.putAll(only(implementer1, "compat.Tenth"));
        BytesClassLoader loader = new BytesClassLoader(bytes);
        Object tenth = loader.loadClass("compat.Tenth").getConstructor().newInstance();
        Class<?> describe = loader.loadClass("compat.Describe");
        InvocationTargetException e = assertThrows(InvocationTargetException.class,
                () -> describe.getMethod("of", loader.loadClass("compat.Discount")).invoke(null, tenth));
        assertInstanceOf(AbstractMethodError.class, e.getCause());
        Result source = InMemoryCompiler.compile(sources("compat.Discount", v2, "compat.Tenth", TENTH));
        assertTrue(!source.success() && source.errors().toString().contains("does not override abstract method"),
                source.errors()::toString);
    }

    @Test
    void addingADefaultMethodKeepsOldImplementersWorkingInBinaryAndSource() throws Throwable {
        String v2 = """
                package compat;
                public interface Discount { int apply(int price); default String name() { return "discount"; } }
                """;
        Result implementer1 = compileOk(sources("compat.Discount", DISCOUNT_V1, "compat.Tenth", TENTH));
        Result lib2 = compileOk(sources("compat.Discount", v2, "compat.Describe", DESCRIBE));
        Map<String, byte[]> bytes = new HashMap<>(lib2.classes());
        bytes.putAll(only(implementer1, "compat.Tenth"));
        BytesClassLoader loader = new BytesClassLoader(bytes);
        Object tenth = loader.loadClass("compat.Tenth").getConstructor().newInstance();
        Object name = loader.loadClass("compat.Describe")
                .getMethod("of", loader.loadClass("compat.Discount")).invoke(null, tenth);
        assertEquals("discount", name);
        compileOk(sources("compat.Discount", v2, "compat.Tenth", TENTH));
    }

    @Test
    void addingAPermittedSubtypeIsBinaryCompatibleButSwitchesOverTheOldHierarchyFailAtRunTime() throws Throwable {
        String shapeV1 = """
                package compat;
                public sealed interface Shape permits Circle, Square {}
                """;
        String circle = "package compat; public record Circle(int r) implements Shape {}";
        String square = "package compat; public record Square(int s) implements Shape {}";
        String caller = """
                package compat;
                public final class Caller {
                    public static int area(Shape s) {
                        return switch (s) {
                            case Circle c -> 3 * c.r() * c.r();
                            case Square q -> q.s() * q.s();
                        };
                    }
                }
                """;
        String shapeV2 = """
                package compat;
                public sealed interface Shape permits Circle, Square, Triangle {}
                """;
        String triangleSrc = "package compat; public record Triangle(int b, int h) implements Shape {}";
        Result v1 = compileOk(sources("compat.Shape", shapeV1, "compat.Circle", circle, "compat.Square", square,
                "compat.Caller", caller));
        Result v2 = compileOk(sources("compat.Shape", shapeV2, "compat.Circle", circle, "compat.Square", square,
                "compat.Triangle", triangleSrc));
        BytesClassLoader loader = mixed(v1, "compat.Caller", v2);
        Class<?> shape = loader.loadClass("compat.Shape");
        Object square4 = loader.loadClass("compat.Square").getConstructor(int.class).newInstance(4);
        Object triangle = loader.loadClass("compat.Triangle").getConstructor(int.class, int.class).newInstance(2, 3);
        var area = loader.loadClass("compat.Caller").getMethod("area", shape);
        assertEquals(16, area.invoke(null, square4), "old subtypes keep working");
        InvocationTargetException e = assertThrows(InvocationTargetException.class, () -> area.invoke(null, triangle));
        assertInstanceOf(MatchException.class, e.getCause(), "JLS 13.4.2.1: migration incompatible");
        Result source = InMemoryCompiler.compile(sources("compat.Shape", shapeV2, "compat.Circle", circle,
                "compat.Square", square, "compat.Triangle", triangleSrc, "compat.Caller", caller));
        assertTrue(!source.success() && source.errors().toString().contains("does not cover all possible input values"),
                source.errors()::toString);
    }

    @Test
    void deprecationIsAWarningNotABreakAndForRemovalIsLoudInSourceOnly() throws Throwable {
        String v1 = "package compat; public final class Lib { public static int price(int q) { return q * 2; } }";
        String v2 = "package compat; public final class Lib {"
                + " @Deprecated(since = \"2.0\", forRemoval = true) public static int price(int q) { return q * 2; } }";
        Result lib1 = compileOk(sources("compat.Lib", v1, "compat.Caller", CALLER_INT));
        Result lib2 = compileOk(sources("compat.Lib", v2));
        assertEquals(6, invoke(mixed(lib1, "compat.Caller", lib2), "compat.Caller", "run"), "binary: unchanged");
        Result source = compileOk(sources("compat.Lib", v2, "compat.Caller", CALLER_INT));
        List<String> warnings = source.warnings();
        assertTrue(warnings.stream().anyMatch(w -> w.contains("marked for removal")), warnings::toString);
    }
}
