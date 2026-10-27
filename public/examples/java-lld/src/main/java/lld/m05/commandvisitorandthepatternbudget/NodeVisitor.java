package lld.m05.commandvisitorandthepatternbudget;

/** One method per element class. Adding a Node type forces a change here and in every implementation. */
public interface NodeVisitor<R> {
    R visitText(Node.Text text);

    R visitBold(Node.Bold bold);

    R visitSeq(Node.Seq seq);
}
