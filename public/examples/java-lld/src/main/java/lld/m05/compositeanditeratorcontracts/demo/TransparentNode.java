package lld.m05.compositeanditeratorcontracts.demo;

import java.util.ArrayList;
import java.util.List;

/**
 * Transparent composite: add lives on the component interface, so a leaf must refuse it at run time.
 * Every caller can treat nodes uniformly, and every mistake is found only when it executes.
 */
public interface TransparentNode {
    long size();

    void add(TransparentNode child);

    final class Leaf implements TransparentNode {
        private final long size;

        public Leaf(long size) {
            this.size = size;
        }

        @Override
        public long size() {
            return size;
        }

        @Override
        public void add(TransparentNode child) {
            throw new UnsupportedOperationException("a leaf has no children");
        }
    }

    final class Group implements TransparentNode {
        private final List<TransparentNode> children = new ArrayList<>();

        @Override
        public long size() {
            long total = 0;
            for (TransparentNode c : children) {
                total += c.size();
            }
            return total;
        }

        @Override
        public void add(TransparentNode child) {
            children.add(child);
        }
    }
}
