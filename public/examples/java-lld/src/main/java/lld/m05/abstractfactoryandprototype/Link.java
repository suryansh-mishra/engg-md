package lld.m05.abstractfactoryandprototype;

/** Product B of the markup family. Implementations are immutable and thread safe. */
public interface Link {
    String family();

    String render(String label, String url);
}
