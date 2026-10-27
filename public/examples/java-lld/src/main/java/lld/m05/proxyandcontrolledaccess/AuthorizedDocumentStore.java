package lld.m05.proxyandcontrolledaccess;

import java.util.Objects;
import java.util.Set;

/**
 * Protection proxy. The interface carries no caller identity, so the proxy is built per caller with that
 * caller's roles; a denied call never reaches the real subject.
 */
public final class AuthorizedDocumentStore implements DocumentStore {
    private final DocumentStore delegate;
    private final Set<String> roles;

    public AuthorizedDocumentStore(DocumentStore delegate, Set<String> roles) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.roles = Set.copyOf(roles);
    }

    @Override
    public String read(String id) throws MissingDocumentException {
        require("reader", "read " + id);
        return delegate.read(id);
    }

    @Override
    public void write(String id, String text) {
        require("writer", "write " + id);
        delegate.write(id, text);
    }

    private void require(String role, String action) {
        if (!roles.contains(role)) {
            throw new AccessDeniedException("role " + role + " required to " + action);
        }
    }
}
