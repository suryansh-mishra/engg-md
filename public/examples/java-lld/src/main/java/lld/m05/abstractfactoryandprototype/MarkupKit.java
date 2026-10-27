package lld.m05.abstractfactoryandprototype;

/**
 * The abstract factory: one object that creates every product of one family. A client that only receives
 * products from a single kit cannot combine an HTML heading with a Markdown link by accident.
 */
public interface MarkupKit {
    String family();

    Heading heading();

    Link link();
}
