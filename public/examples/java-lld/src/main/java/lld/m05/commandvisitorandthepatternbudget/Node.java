package lld.m05.commandvisitorandthepatternbudget;

import java.util.List;
import java.util.Objects;

/** A small closed document model. Sealed, so a switch over it can be checked for exhaustiveness by the compiler. */
public sealed interface Node permits Node.Text, Node.Bold, Node.Seq {
    <R> R accept(NodeVisitor<R> visitor);

    record Text(String value) implements Node {
        public Text {
            Objects.requireNonNull(value, "value");
        }

        @Override
        public <R> R accept(NodeVisitor<R> visitor) {
            return visitor.visitText(this);
        }
    }

    record Bold(Node child) implements Node {
        public Bold {
            Objects.requireNonNull(child, "child");
        }

        @Override
        public <R> R accept(NodeVisitor<R> visitor) {
            return visitor.visitBold(this);
        }
    }

    record Seq(List<Node> children) implements Node {
        public Seq {
            children = List.copyOf(children);
        }

        @Override
        public <R> R accept(NodeVisitor<R> visitor) {
            return visitor.visitSeq(this);
        }
    }
}
