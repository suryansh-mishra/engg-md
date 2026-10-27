package lld.m05.commandvisitorandthepatternbudget;

public final class HtmlVisitor implements NodeVisitor<String> {
    @Override
    public String visitText(Node.Text text) {
        return text.value().replace("&", "&amp;").replace("<", "&lt;");
    }

    @Override
    public String visitBold(Node.Bold bold) {
        return "<b>" + bold.child().accept(this) + "</b>";
    }

    @Override
    public String visitSeq(Node.Seq seq) {
        StringBuilder sb = new StringBuilder();
        for (Node child : seq.children()) {
            sb.append(child.accept(this));
        }
        return sb.toString();
    }
}
