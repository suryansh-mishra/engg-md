package lld.m05.abstractfactoryandprototype;

import java.util.Objects;

/** The client. It asks one kit for its products, so the family is consistent by construction. */
public final class Page {
    private final Heading heading;
    private final Link link;

    public Page(MarkupKit kit) {
        Objects.requireNonNull(kit, "kit");
        this.heading = kit.heading();
        this.link = kit.link();
    }

    /**
     * Assembles a page from loose parts. The compiler cannot check that the parts belong together, so the
     * check has to happen here at run time.
     */
    public Page(Heading heading, Link link) {
        this.heading = Objects.requireNonNull(heading, "heading");
        this.link = Objects.requireNonNull(link, "link");
        if (!heading.family().equals(link.family())) {
            throw new IllegalArgumentException(
                    "mixed families: " + heading.family() + " heading with " + link.family() + " link");
        }
    }

    public String render(String title, String label, String url) {
        return heading.render(title) + "\n" + link.render(label, url);
    }
}
