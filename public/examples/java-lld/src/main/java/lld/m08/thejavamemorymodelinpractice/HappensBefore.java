package lld.m08.thejavamemorymodelinpractice;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A teaching model of the happens-before rules in JLS 17.4.4 and 17.4.5, for one recorded trace.
 *
 * <p>The trace is read as a synchronization order: for lock/unlock/volatile actions, an earlier
 * list position means "earlier in the synchronization order". The model derives program-order
 * edges, synchronizes-with edges (unlock to later lock of the same monitor, volatile write to
 * later volatile read of the same variable, start to the first action of the started thread, last
 * action of a thread to a join on it), closes them transitively, and reports conflicting normal
 * accesses that are not ordered.
 *
 * <p>It is NOT the full Java memory model: it has no causality rules, no final-field freeze, no
 * wait/notify, no interrupt edges, and it does not say which value a read may return. Two
 * simplifications are deliberate: a pair of accesses that are both synchronization actions is
 * not reported (the synchronization order is total), and a trace is one execution, so "no race
 * found" means "no race in this trace".
 *
 * <p>Thread safety: immutable after construction.
 */
public final class HappensBefore {
    public enum Kind {
        READ,
        WRITE,
        VOLATILE_READ,
        VOLATILE_WRITE,
        LOCK,
        UNLOCK,
        START,
        JOIN
    }

    /** One action; {@code target} is a variable, a monitor or a thread name depending on kind. */
    public record Action(String thread, Kind kind, String target) {
        public Action {
            Objects.requireNonNull(thread, "thread");
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(target, "target");
        }

        public static Action read(String thread, String variable) {
            return new Action(thread, Kind.READ, variable);
        }

        public static Action write(String thread, String variable) {
            return new Action(thread, Kind.WRITE, variable);
        }

        public static Action volatileRead(String thread, String variable) {
            return new Action(thread, Kind.VOLATILE_READ, variable);
        }

        public static Action volatileWrite(String thread, String variable) {
            return new Action(thread, Kind.VOLATILE_WRITE, variable);
        }

        public static Action lock(String thread, String monitor) {
            return new Action(thread, Kind.LOCK, monitor);
        }

        public static Action unlock(String thread, String monitor) {
            return new Action(thread, Kind.UNLOCK, monitor);
        }

        public static Action start(String thread, String started) {
            return new Action(thread, Kind.START, started);
        }

        public static Action join(String thread, String joined) {
            return new Action(thread, Kind.JOIN, joined);
        }

        boolean isAccess() {
            return kind == Kind.READ || kind == Kind.WRITE || kind == Kind.VOLATILE_READ || kind == Kind.VOLATILE_WRITE;
        }

        boolean isWrite() {
            return kind == Kind.WRITE || kind == Kind.VOLATILE_WRITE;
        }

        boolean isVolatile() {
            return kind == Kind.VOLATILE_READ || kind == Kind.VOLATILE_WRITE;
        }
    }

    /** A direct edge with the rule that created it. */
    public record Edge(int from, int to, String rule) {}

    /** Two conflicting normal accesses, by trace index, with no happens-before order. */
    public record Race(int first, int second) {}

    private final List<Action> trace;
    private final List<Edge> edges = new ArrayList<>();
    private final boolean[][] ordered;

    public HappensBefore(List<Action> trace) {
        this.trace = List.copyOf(trace);
        int n = this.trace.size();
        this.ordered = new boolean[n][n];
        addProgramOrder();
        addSynchronizesWith();
        for (Edge edge : edges) {
            ordered[edge.from()][edge.to()] = true;
        }
        for (int k = 0; k < n; k++) {
            for (int i = 0; i < n; i++) {
                if (!ordered[i][k]) {
                    continue;
                }
                for (int j = 0; j < n; j++) {
                    if (ordered[k][j]) {
                        ordered[i][j] = true;
                    }
                }
            }
        }
    }

    private void addProgramOrder() {
        for (int i = 0; i < trace.size(); i++) {
            for (int j = i + 1; j < trace.size(); j++) {
                if (trace.get(i).thread().equals(trace.get(j).thread())) {
                    edges.add(new Edge(i, j, "program order"));
                }
            }
        }
    }

    private void addSynchronizesWith() {
        for (int i = 0; i < trace.size(); i++) {
            Action a = trace.get(i);
            for (int j = i + 1; j < trace.size(); j++) {
                Action b = trace.get(j);
                boolean sameTarget = a.target().equals(b.target());
                if (a.kind() == Kind.UNLOCK && b.kind() == Kind.LOCK && sameTarget) {
                    edges.add(new Edge(i, j, "unlock " + a.target() + " synchronizes-with later lock"));
                } else if (a.kind() == Kind.VOLATILE_WRITE && b.kind() == Kind.VOLATILE_READ && sameTarget) {
                    edges.add(new Edge(i, j, "volatile write " + a.target() + " synchronizes-with later read"));
                }
            }
            if (a.kind() == Kind.START) {
                int first = indexOfFirst(a.target());
                if (first >= 0) {
                    edges.add(new Edge(i, first, "start synchronizes-with first action of " + a.target()));
                }
            }
            if (a.kind() == Kind.JOIN) {
                int last = indexOfLast(a.target());
                if (last >= 0) {
                    edges.add(new Edge(last, i, "last action of " + a.target() + " synchronizes-with join"));
                }
            }
        }
    }

    private int indexOfFirst(String thread) {
        for (int i = 0; i < trace.size(); i++) {
            if (trace.get(i).thread().equals(thread)) {
                return i;
            }
        }
        return -1;
    }

    private int indexOfLast(String thread) {
        for (int i = trace.size() - 1; i >= 0; i--) {
            if (trace.get(i).thread().equals(thread)) {
                return i;
            }
        }
        return -1;
    }

    public List<Action> trace() {
        return trace;
    }

    public List<Edge> edges() {
        return List.copyOf(edges);
    }

    /** True if action {@code a} happens-before action {@code b} in this trace. */
    public boolean happensBefore(int a, int b) {
        return ordered[a][b];
    }

    /** Conflicting accesses (same variable, different threads, at least one write) with no order. */
    public List<Race> dataRaces() {
        List<Race> races = new ArrayList<>();
        for (int i = 0; i < trace.size(); i++) {
            for (int j = i + 1; j < trace.size(); j++) {
                Action a = trace.get(i);
                Action b = trace.get(j);
                boolean conflicting = a.isAccess()
                        && b.isAccess()
                        && a.target().equals(b.target())
                        && !a.thread().equals(b.thread())
                        && (a.isWrite() || b.isWrite());
                boolean bothSynchronization = a.isVolatile() && b.isVolatile();
                if (conflicting && !bothSynchronization && !ordered[i][j] && !ordered[j][i]) {
                    races.add(new Race(i, j));
                }
            }
        }
        return races;
    }
}
