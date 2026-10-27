package lld.m05.abstractfactoryandprototype;

/** Concrete factory for the HTML family. Stateless, so one instance may be shared by any thread. */
public final class HtmlKit implements MarkupKit {
    private static final String FAMILY = "html";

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
                return "<h1>" + escape(text) + "</h1>";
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
                return "<a href=\"" + escape(url) + "\">" + escape(label) + "</a>";
            }
        };
    }

    private static String escape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
