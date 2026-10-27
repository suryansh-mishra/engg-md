package lld.m02.lambdasfunctionalinterfacesandstreams;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Executable facts about streams. Every method works on a caller-supplied list and uses a
 * sequential stream unless it says otherwise. Not shared-state safe: the trace lists are plain
 * {@code ArrayList}s, which is why they are only ever used from one thread.
 */
public final class StreamFacts {

    private StreamFacts() {}

    /** Intermediate operations do nothing until a terminal operation runs. */
    public static List<String> traceWithoutTerminalOperation(List<Integer> numbers) {
        List<String> trace = new ArrayList<>();
        @SuppressWarnings("unused")
        Stream<Integer> unused = numbers.stream()
                .filter(n -> {
                    trace.add("filter " + n);
                    return n % 2 == 0;
                })
                .map(n -> {
                    trace.add("map " + n);
                    return n * 10;
                });
        // no terminal operation: the pipeline is built but never run
        return trace;
    }

    /** With a terminal operation, elements flow one at a time through the whole pipeline. */
    public static List<String> traceWithTerminalOperation(List<Integer> numbers) {
        List<String> trace = new ArrayList<>();
        numbers.stream()
                .filter(n -> {
                    trace.add("filter " + n);
                    return n % 2 == 0;
                })
                .map(n -> {
                    trace.add("map " + n);
                    return n * 10;
                })
                .toList();
        return trace;
    }

    /** A short-circuiting terminal operation stops pulling elements once it has an answer. */
    public static int elementsExaminedByFindFirst(List<Integer> numbers, int threshold) {
        int[] examined = {0}; // an array cell is the usual way to count inside a lambda
        numbers.stream()
                .filter(n -> {
                    examined[0]++;
                    return n > threshold;
                })
                .findFirst();
        return examined[0];
    }

    /** A stream is single-use: the second terminal operation throws IllegalStateException. */
    public static void consumeTwice(List<Integer> numbers) {
        Stream<Integer> stream = numbers.stream();
        stream.toList();
        stream.toList();
    }

    /** The preferred shape: build the result with a terminal operation, mutate nothing outside. */
    public static List<Integer> evensTimesTen(List<Integer> numbers) {
        return numbers.stream().filter(n -> n % 2 == 0).map(n -> n * 10).toList();
    }

    /** Unchecked exceptions thrown inside a lambda surface from the terminal operation. */
    public static List<Integer> parseAll(List<String> texts) {
        return texts.stream().map(Integer::parseInt).toList();
    }

    /**
     * A checked exception cannot cross {@link Function}, whose method declares none. The usual
     * move is to wrap it in an unchecked exception at the lambda boundary.
     */
    public static List<String> loadAll(List<String> names, IoLoader loader) {
        return names.stream()
                .map(name -> {
                    try {
                        return loader.load(name);
                    } catch (IOException e) {
                        throw new UncheckedIOException("could not load " + name, e);
                    }
                })
                .toList();
    }

    /** A functional interface whose method declares a checked exception. */
    @FunctionalInterface
    public interface IoLoader {
        String load(String name) throws IOException;
    }

    /**
     * Parallel streams give the sequential answer only when the operation is associative and
     * stateless. Integer addition is both, so this returns the same value as a loop.
     */
    public static long parallelSum(List<Integer> numbers) {
        return numbers.parallelStream().mapToLong(Integer::longValue).sum();
    }
}
