package lld.m04.entitiesvalueobjectsandidentity;

import java.util.Objects;

/**
 * Entity: identity is the {@link CustomerId}; name and address may change over time without
 * making it a different customer. The id is assigned by the caller at creation, so equality never
 * depends on a database-generated value that might be absent.
 *
 * <p>Thread safety: not thread-safe; the mutable attributes are plain fields.
 */
public final class Customer {

    private final CustomerId id;
    private String name;
    private Address address;

    public Customer(CustomerId id, String name, Address address) {
        this.id = Objects.requireNonNull(id, "id");
        this.name = requireName(name);
        this.address = Objects.requireNonNull(address, "address");
    }

    public CustomerId id() {
        return id;
    }

    public String name() {
        return name;
    }

    public Address address() {
        return address;
    }

    public void rename(String newName) {
        this.name = requireName(newName);
    }

    public void moveTo(Address newAddress) {
        this.address = Objects.requireNonNull(newAddress, "newAddress");
    }

    private static String requireName(String name) {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        return name.strip();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Customer that && id.equals(that.id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return "Customer[" + id.value() + "]";
    }
}
