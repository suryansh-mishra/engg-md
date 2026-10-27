package lld.m04.entitiesvalueobjectsandidentity.demo;

import java.util.Objects;

/** Deliberately wrong: equality over mutable attributes. Shows why an entity must not compare by name. */
public final class FieldEqualityCustomers {

    private FieldEqualityCustomers() {
    }

    public static final class NameKeyedCustomer {
        private String name;

        public NameKeyedCustomer(String name) {
            this.name = name;
        }

        public void rename(String newName) {
            this.name = newName;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof NameKeyedCustomer that && Objects.equals(name, that.name);
        }

        @Override
        public int hashCode() {
            return Objects.hash(name);
        }
    }

    /** A record compares every component, so a renamed copy is a "different" customer. */
    public record RecordCustomer(String id, String name) {
        public RecordCustomer withName(String newName) {
            return new RecordCustomer(id, newName);
        }
    }
}
