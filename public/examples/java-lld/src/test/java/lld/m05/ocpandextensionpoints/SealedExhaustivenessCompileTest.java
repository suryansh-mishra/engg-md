package lld.m05.ocpandextensionpoints;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

/**
 * Compiles two tiny sources entirely in memory (no files are written) to show what "sealed means
 * the compiler finds every switch to update" looks like in practice.
 */
class SealedExhaustivenessCompileTest {

    private static final String HEADER = """
            sealed interface Shape permits A, B {}
            record A() implements Shape {}
            record B() implements Shape {}
            """;

    private static final String COMPLETE = HEADER + """
            class Use { static int f(Shape s) { return switch (s) { case A a -> 1; case B b -> 2; }; } }
            """;

    private static final String MISSING_CASE = HEADER + """
            class Use { static int f(Shape s) { return switch (s) { case A a -> 1; }; } }
            """;

    @Test
    void completeSwitchCompiles() {
        assertEquals(List.of(), errorCodes(COMPLETE));
    }

    @Test
    void switchMissingACaseIsACompileError() {
        List<String> codes = errorCodes(MISSING_CASE);

        assertTrue(codes.contains("compiler.err.not.exhaustive"), "diagnostics were " + codes);
    }

    private static List<String> errorCodes(String source) {
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "tests must run on a JDK, not a JRE");
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        StandardJavaFileManager standard = compiler.getStandardFileManager(diagnostics, null, null);
        try (var manager = new DiscardingFileManager(standard)) {
            JavaFileObject unit = new SimpleJavaFileObject(URI.create("string:///Use.java"), JavaFileObject.Kind.SOURCE) {
                @Override
                public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                    return source;
                }
            };
            compiler.getTask(null, manager, diagnostics, List.of("-proc:none", "--release", "21"), null, List.of(unit)).call();
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
        List<String> codes = new ArrayList<>();
        for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
            if (d.getKind() == Diagnostic.Kind.ERROR) {
                codes.add(d.getCode());
            }
        }
        return codes;
    }

    private static final class DiscardingFileManager extends ForwardingJavaFileManager<StandardJavaFileManager> {
        DiscardingFileManager(StandardJavaFileManager delegate) {
            super(delegate);
        }

        @Override
        public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind,
                                                   javax.tools.FileObject sibling) {
            return new SimpleJavaFileObject(URI.create("mem:///" + className.replace('.', '/') + kind.extension), kind) {
                @Override
                public OutputStream openOutputStream() {
                    return new ByteArrayOutputStream();
                }
            };
        }
    }
}
