package lld.m02.genericsboundsandtypeerasure;

/** Anything stored in a {@link Repository}: it has an identifier of type {@code ID}. */
public interface Entity<ID> {

    ID id();
}
