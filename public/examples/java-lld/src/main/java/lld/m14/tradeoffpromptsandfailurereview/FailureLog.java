package lld.m14.tradeoffpromptsandfailurereview;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lld.m14.rubricandscoring.Dimension;

/** A failure log across mocks: which modes appeared in which attempts, and which keep recurring. */
public final class FailureLog {

    private final Map<String, Set<FailureMode>> byMock = new LinkedHashMap<>();

    public FailureLog record(String mockId, FailureMode... modes) {
        Set<FailureMode> set = byMock.computeIfAbsent(mockId, k -> EnumSet.noneOf(FailureMode.class));
        set.addAll(List.of(modes));
        return this;
    }

    public int mocks() {
        return byMock.size();
    }

    /** Modes seen in at least {@code minMocks} different mocks, most frequent first, ties in catalogue order. */
    public List<FailureMode> recurring(int minMocks) {
        Map<FailureMode, Integer> counts = new EnumMap<>(FailureMode.class);
        for (Set<FailureMode> modes : byMock.values()) {
            for (FailureMode mode : modes) {
                counts.merge(mode, 1, Integer::sum);
            }
        }
        List<FailureMode> result = new ArrayList<>();
        for (Map.Entry<FailureMode, Integer> e : counts.entrySet()) {
            if (e.getValue() >= minMocks) {
                result.add(e.getKey());
            }
        }
        result.sort(Comparator.comparing((FailureMode m) -> -counts.get(m)));
        return result; // sort is stable, so equal counts keep catalogue order
    }

    /** The dimension with the most recurring failure modes: where to practise next. */
    public Dimension practiseNext(int minMocks) {
        Map<Dimension, Integer> perDimension = new EnumMap<>(Dimension.class);
        for (FailureMode mode : recurring(minMocks)) {
            perDimension.merge(mode.dimension(), 1, Integer::sum);
        }
        return perDimension.entrySet().stream()
                .max(Map.Entry.<Dimension, Integer>comparingByValue())
                .map(Map.Entry::getKey)
                .orElseThrow(() -> new IllegalStateException("no mode recurs in " + minMocks + " mocks"));
    }
}
