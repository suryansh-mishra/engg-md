package lld.m06.evolvinganapiwithoutbreakingcallers;

import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.FileObject;
import javax.tools.ForwardingJavaFileManager;
import javax.tools.JavaCompiler;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.StandardJavaFileManager;
import javax.tools.ToolProvider;

/**
 * Compiles small source strings entirely in memory (no files written) with the JDK's own compiler. The lesson
 * uses it to compile a "library v1" and a "caller", then swap in "library v2" bytes and run the old caller,
 * which is the definition of binary compatibility. Bounded: only the sources handed in are compiled.
 */
public final class InMemoryCompiler {

    /** Outcome of one compilation: success flag, class bytes by binary name, and rendered diagnostics. */
    public record Result(boolean success, Map<String, byte[]> classes, List<String> errors, List<String> warnings) {
    }

    private InMemoryCompiler() {
    }

    /** @param sources fully qualified class name to source text; @param extraOptions e.g. {@code -Xlint:deprecation} */
    public static Result compile(Map<String, String> sources, String... extraOptions) {
        Objects.requireNonNull(sources, "sources");
        JavaCompiler compiler = ToolProvider.getSystemJavaCompiler();
        if (compiler == null) {
            throw new IllegalStateException("no system Java compiler: run on a JDK, not a JRE");
        }
        DiagnosticCollector<JavaFileObject> diagnostics = new DiagnosticCollector<>();
        StandardJavaFileManager standard = compiler.getStandardFileManager(diagnostics, null, null);
        MemoryFileManager manager = new MemoryFileManager(standard);
        List<JavaFileObject> units = new ArrayList<>();
        sources.forEach((name, text) -> units.add(new SourceText(name, text)));
        List<String> options = new ArrayList<>(List.of("--release", "21", "-proc:none"));
        options.addAll(List.of(extraOptions));
        boolean ok;
        try {
            ok = compiler.getTask(null, manager, diagnostics, options, null, units).call();
        } finally {
            try {
                standard.close();
            } catch (java.io.IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
        }
        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        for (Diagnostic<? extends JavaFileObject> d : diagnostics.getDiagnostics()) {
            String line = d.getKind() + ": " + d.getMessage(null);
            if (d.getKind() == Diagnostic.Kind.ERROR) {
                errors.add(line);
            } else if (d.getKind() == Diagnostic.Kind.WARNING || d.getKind() == Diagnostic.Kind.MANDATORY_WARNING) {
                warnings.add(line);
            }
        }
        return new Result(ok, manager.classes(), errors, warnings);
    }

    /** Loads classes from byte arrays. Several loaders can hold different versions of the same class name. */
    public static final class BytesClassLoader extends ClassLoader {
        private final Map<String, byte[]> classes;

        public BytesClassLoader(Map<String, byte[]> classes) {
            super(ClassLoader.getPlatformClassLoader());
            this.classes = Map.copyOf(classes);
        }

        @Override
        protected Class<?> findClass(String name) throws ClassNotFoundException {
            byte[] bytes = classes.get(name);
            if (bytes == null) {
                throw new ClassNotFoundException(name);
            }
            return defineClass(name, bytes, 0, bytes.length);
        }
    }

    private static final class SourceText extends SimpleJavaFileObject {
        private final String text;

        SourceText(String className, String text) {
            super(URI.create("string:///" + className.replace('.', '/') + Kind.SOURCE.extension), Kind.SOURCE);
            this.text = text;
        }

        @Override
        public CharSequence getCharContent(boolean ignoreEncodingErrors) {
            return text;
        }
    }

    private static final class ClassBytes extends SimpleJavaFileObject {
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();

        ClassBytes(String className) {
            super(URI.create("mem:///" + className.replace('.', '/') + Kind.CLASS.extension), Kind.CLASS);
        }

        @Override
        public OutputStream openOutputStream() {
            return out;
        }

        byte[] bytes() {
            return out.toByteArray();
        }
    }

    private static final class MemoryFileManager extends ForwardingJavaFileManager<StandardJavaFileManager> {
        private final Map<String, ClassBytes> outputs = new HashMap<>();

        MemoryFileManager(StandardJavaFileManager delegate) {
            super(delegate);
        }

        @Override
        public JavaFileObject getJavaFileForOutput(Location location, String className, JavaFileObject.Kind kind,
                                                   FileObject sibling) {
            ClassBytes object = new ClassBytes(className);
            outputs.put(className, object);
            return object;
        }

        Map<String, byte[]> classes() {
            Map<String, byte[]> result = new HashMap<>();
            outputs.forEach((name, object) -> result.put(name, object.bytes()));
            return result;
        }
    }
}
