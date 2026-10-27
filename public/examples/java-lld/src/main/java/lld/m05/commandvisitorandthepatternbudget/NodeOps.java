package lld.m05.commandvisitorandthepatternbudget;

/** The same two operations as plain functions over the sealed type; the compiler checks each switch is exhaustive. */
public final class NodeOps {
    private NodeOps() {
    }

    public static String html(Node node) {
        return switch (node) {
            case Node.Text t -> t.value().replace("&", "&amp;").replace("<", "&lt;");
            case Node.Bold b -> "<b>" + html(b.child()) + "</b>";
            case Node.Seq s -> {
                StringBuilder sb = new StringBuilder();
                for (Node child : s.children()) {
                    sb.append(html(child));
                }
                yield sb.toString();
            }
        };
    }

    public static int wordCount(Node node) {
        return switch (node) {
            case Node.Text t -> t.value().isBlank() ? 0 : t.value().strip().split("\\s+").length;
            case Node.Bold b -> wordCount(b.child());
            case Node.Seq s -> s.children().stream().mapToInt(NodeOps::wordCount).sum();
        };
    }
}
