package lld.m05.commandvisitorandthepatternbudget;

/** A visitor with state: it accumulates a count while it walks the tree. Create one per traversal. */
public final class WordCountVisitor implements NodeVisitor<Integer> {
    private int words;

    @Override
    public Integer visitText(Node.Text text) {
        String t = text.value().strip();
        if (!t.isEmpty()) {
            words += t.split("\\s+").length;
        }
        return words;
    }

    @Override
    public Integer visitBold(Node.Bold bold) {
        return bold.child().accept(this);
    }

    @Override
    public Integer visitSeq(Node.Seq seq) {
        for (Node child : seq.children()) {
            child.accept(this);
        }
        return words;
    }
}
