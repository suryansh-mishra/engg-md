package lld.m05.commandvisitorandthepatternbudget.demo;

import lld.m05.commandvisitorandthepatternbudget.Node;

/** Failure demo: overloads are chosen from the declared type at compile time, so they are not double dispatch. */
public final class OverloadPrinter {
    public String print(Node node) {
        return "generic node";
    }

    public String print(Node.Text text) {
        return "text node";
    }

    public String printAll(Iterable<Node> nodes) {
        StringBuilder sb = new StringBuilder();
        for (Node n : nodes) {
            sb.append(print(n)).append(';');
        }
        return sb.toString();
    }
}
