package lld.m05.abstractfactoryandprototype;

/** Product A of the markup family. Implementations are immutable and thread safe. */
public interface Heading {
    String family();

    String render(String text);
}
