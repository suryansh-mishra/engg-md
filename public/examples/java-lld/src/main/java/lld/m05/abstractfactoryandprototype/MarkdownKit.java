package lld.m05.abstractfactoryandprototype;

/** Concrete factory for the Markdown family. Stateless, so one instance may be shared by any thread. */
public final class MarkdownKit implements MarkupKit {
    private static final String FAMILY = "markdown";

    @Override
    public String family() {
        return FAMILY;
    }

    @Override
    public Heading heading() {
        return new Heading() {
            @Override
            public String family() {
                return FAMILY;
            }

            @Override
            public String render(String text) {
                return "# " + text;
            }
        };
    }

    @Override
    public Link link() {
        return new Link() {
            @Override
            public String family() {
                return FAMILY;
            }

            @Override
            public String render(String label, String url) {
                return "[" + label + "](" + url + ")";
            }
        };
    }
}
