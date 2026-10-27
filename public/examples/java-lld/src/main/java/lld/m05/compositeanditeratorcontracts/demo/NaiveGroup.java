package lld.m05.compositeanditeratorcontracts.demo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

/** Anti-example: no parent tracking, so a shared child is counted twice and a cycle never ends. */
public final class NaiveGroup {
    private final long ownSize;
    private final List<NaiveGroup> children = new ArrayList<>();

    public NaiveGroup(long ownSize) {
        this.ownSize = ownSize;
    }

    public void add(NaiveGroup child) {
        children.add(child);
    }

    /** Sums sizes along every path, stopping after {@code cap} visits so a cycle cannot run forever. */
    public long boundedTotal(int cap) {
        long total = 0;
        int visits = 0;
        Deque<NaiveGroup> stack = new ArrayDeque<>();
        stack.push(this);
        while (!stack.isEmpty() && visits < cap) {
            NaiveGroup g = stack.pop();
            visits++;
            total += g.ownSize;
            g.children.forEach(stack::push);
        }
        return total;
    }

    public int boundedVisits(int cap) {
        int visits = 0;
        Deque<NaiveGroup> stack = new ArrayDeque<>();
        stack.push(this);
        while (!stack.isEmpty() && visits < cap) {
            NaiveGroup g = stack.pop();
            visits++;
            g.children.forEach(stack::push);
        }
        return visits;
    }
}
