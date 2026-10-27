package lld.m05.templatemethodandinheritancecost.demo;

import java.util.List;

/**
 * Anti-example: a non-final template that calls another overridable method. Which methods call which is an
 * undocumented implementation detail, and a subclass that overrides both double counts.
 */
public class Batch {
    public void runAll(List<String> items) {
        for (String item : items) {
            run(item);
        }
    }

    public void run(String item) {}

    public static final class Counting extends Batch {
        private int count;

        @Override
        public void runAll(List<String> items) {
            count += items.size();
            super.runAll(items);
        }

        @Override
        public void run(String item) {
            count++;
            super.run(item);
        }

        public int count() {
            return count;
        }
    }
}
