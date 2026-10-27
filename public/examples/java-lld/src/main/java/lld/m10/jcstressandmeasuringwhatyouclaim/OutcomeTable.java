package lld.m10.jcstressandmeasuringwhatyouclaim;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * A model of how a jcstress-style result is read; it is NOT jcstress and does not produce
 * samples. jcstress classifies each observed outcome of a litmus test as acceptable, interesting
 * (acceptable but surprising) or forbidden; this class applies the same three-way reading to a
 * count table you supply and states what the table can and cannot support.
 *
 * <p>The central rule encoded here: {@link Verdict#NO_FORBIDDEN_OBSERVED} is never "proved
 * correct". It says only that, on this machine, JVM and run, no forbidden outcome was among the
 * samples. A forbidden outcome observed ({@link Verdict#FORBIDDEN_OBSERVED}) is a real
 * counter-example to the claimed guarantee, provided the expectation table was right.
 *
 * <p>Thread safety: immutable value types and a stateless function.
 */
public final class OutcomeTable {
    private OutcomeTable() {}

    public enum Expectation { ACCEPTABLE, INTERESTING, FORBIDDEN }

    public enum Verdict { FORBIDDEN_OBSERVED, UNEXPECTED_OUTCOME, NO_FORBIDDEN_OBSERVED }

    public record Report(
            Verdict verdict,
            long samples,
            List<String> forbiddenSeen,
            List<String> unexpected,
            List<String> expectedButNeverSeen,
            String interpretation) {}

    public static Report interpret(Map<String, Long> observed, Map<String, Expectation> expectations) {
        long samples = 0;
        List<String> forbiddenSeen = new ArrayList<>();
        List<String> unexpected = new ArrayList<>();
        for (Map.Entry<String, Long> entry : new TreeMap<>(observed).entrySet()) {
            long count = entry.getValue();
            if (count < 0) {
                throw new IllegalArgumentException("negative count for " + entry.getKey());
            }
            samples += count;
            if (count == 0) {
                continue;
            }
            Expectation expectation = expectations.get(entry.getKey());
            if (expectation == null) {
                unexpected.add(entry.getKey());
            } else if (expectation == Expectation.FORBIDDEN) {
                forbiddenSeen.add(entry.getKey());
            }
        }
        List<String> neverSeen = new ArrayList<>();
        for (Map.Entry<String, Expectation> entry : new TreeMap<>(expectations).entrySet()) {
            if (entry.getValue() != Expectation.FORBIDDEN && observed.getOrDefault(entry.getKey(), 0L) == 0) {
                neverSeen.add(entry.getKey());
            }
        }
        Verdict verdict;
        String text;
        if (!forbiddenSeen.isEmpty()) {
            verdict = Verdict.FORBIDDEN_OBSERVED;
            text = "Forbidden outcome observed: the claimed guarantee does not hold on this platform (or the table is wrong).";
        } else if (!unexpected.isEmpty()) {
            verdict = Verdict.UNEXPECTED_OUTCOME;
            text = "An outcome that is not in the table appeared: the model of the test is incomplete; fix the table before reading anything else.";
        } else {
            verdict = Verdict.NO_FORBIDDEN_OBSERVED;
            text = "No forbidden outcome among " + samples + " samples. This is absence of evidence on this run, not a proof; "
                    + "outcomes never seen (" + neverSeen + ") show which schedules this run did not reach.";
        }
        return new Report(verdict, samples, List.copyOf(forbiddenSeen), List.copyOf(unexpected), List.copyOf(neverSeen), text);
    }
}
