package lld.m04.umlclassdiagramsandrelationships;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * Multiplicity 1..*: a hospital always has at least one department. The lower bound is a class
 * invariant, enforced at construction and when a department is closed. Names stand in for the
 * parts; this example is about the cardinality, not about ownership.
 *
 * <p>Thread safety: not thread-safe.
 */
public final class Hospital {

    private final Set<String> departments = new LinkedHashSet<>();

    public Hospital(String firstDepartment) {
        departments.add(requireName(firstDepartment));
    }

    public void open(String department) {
        departments.add(requireName(department));
    }

    public void close(String department) {
        if (!departments.contains(department)) {
            throw new IllegalArgumentException("no such department: " + department);
        }
        if (departments.size() == 1) {
            throw new IllegalStateException("a hospital needs at least one department (multiplicity 1..*)");
        }
        departments.remove(department);
    }

    public Set<String> departments() {
        return Collections.unmodifiableSet(departments);
    }

    private static String requireName(String name) {
        Objects.requireNonNull(name, "department");
        if (name.isBlank()) {
            throw new IllegalArgumentException("department must not be blank");
        }
        return name;
    }
}
