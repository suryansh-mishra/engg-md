package lld.m04.sequencestateandpackagediagrams;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Checks a package diagram against the source: which sibling sub-packages does each sub-package
 * import? It reads only {@code import} lines, so a fully qualified name in code, reflection or a
 * string would escape it. That is a stated limit, not a guarantee of no dependency.
 */
public final class PackageRules {

    private PackageRules() {
    }

    /** Sub-package names (directly under {@code basePackage}) that the source imports. */
    public static Set<String> importedSubpackages(String source, String basePackage) {
        Pattern pattern = Pattern.compile("^import\\s+(?:static\\s+)?" + Pattern.quote(basePackage) + "\\.(\\w+)\\.",
                Pattern.MULTILINE);
        Matcher matcher = pattern.matcher(source);
        Set<String> found = new TreeSet<>();
        while (matcher.find()) {
            found.add(matcher.group(1));
        }
        return found;
    }

    /**
     * Scan {@code sourceRoot/<base path>/<sub>/*.java} for every key of {@code allowed}.
     *
     * @param allowed sub-package name to the sub-packages it may import (itself is always allowed)
     * @return one message per forbidden import; empty when the diagram holds
     */
    public static List<String> violations(Path sourceRoot, String basePackage, Map<String, Set<String>> allowed) {
        List<String> problems = new ArrayList<>();
        Path baseDir = sourceRoot.resolve(basePackage.replace('.', '/'));
        for (Map.Entry<String, Set<String>> rule : allowed.entrySet()) {
            Path dir = baseDir.resolve(rule.getKey());
            try (Stream<Path> files = Files.list(dir)) {
                for (Path file : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                    String source = Files.readString(file, StandardCharsets.UTF_8);
                    for (String imported : importedSubpackages(source, basePackage)) {
                        if (!imported.equals(rule.getKey()) && !rule.getValue().contains(imported)) {
                            problems.add(rule.getKey() + " must not depend on " + imported + " (" + file.getFileName() + ")");
                        }
                    }
                }
            } catch (IOException e) {
                throw new UncheckedIOException("cannot scan " + dir, e);
            }
        }
        return problems;
    }
}
