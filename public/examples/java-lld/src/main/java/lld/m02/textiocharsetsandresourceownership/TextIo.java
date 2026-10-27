package lld.m02.textiocharsetsandresourceownership;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Text input and output with an explicit charset, explicit bounds and explicit ownership.
 * Stateless; every method works only on its arguments. No object deserialization is used or
 * recommended anywhere in this course.
 */
public final class TextIo {

    private TextIo() {}

    /**
     * Reads a file as UTF-8 and <em>fails</em> on malformed bytes. This method owns the reader
     * it opens, so it closes it with try-with-resources.
     */
    public static List<String> readLinesStrict(Path file, int maxLines, int maxLineChars) throws IOException {
        try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return readBounded(reader, maxLines, maxLineChars);
        }
    }

    /**
     * Reads lines from a reader that the <em>caller</em> owns and must close. Reads at most
     * {@code maxLines} lines of at most {@code maxLineChars} characters each, so hostile or
     * accidental huge input cannot exhaust memory. Recognizes {@code \n}, {@code \r\n} and
     * {@code \r}.
     *
     * @throws TextLimitException if either limit is exceeded
     */
    public static List<String> readBounded(Reader reader, int maxLines, int maxLineChars) throws IOException {
        if (maxLines <= 0 || maxLineChars <= 0) {
            throw new IllegalArgumentException("limits must be positive");
        }
        List<String> lines = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        boolean pendingLine = false;
        int c;
        while ((c = reader.read()) != -1) {
            if (c == '\n' || c == '\r') {
                if (c == '\r') {
                    skipFollowingLineFeed(reader);
                }
                addLine(lines, current, maxLines);
                pendingLine = false;
            } else {
                if (current.length() == maxLineChars) {
                    throw new TextLimitException("line longer than " + maxLineChars + " characters");
                }
                current.append((char) c);
                pendingLine = true;
            }
        }
        if (pendingLine) {
            addLine(lines, current, maxLines);
        }
        return lines;
    }

    private static void skipFollowingLineFeed(Reader reader) throws IOException {
        if (!reader.markSupported()) {
            throw new IllegalArgumentException("reader must support mark(); wrap it in a BufferedReader");
        }
        reader.mark(1);
        int next = reader.read();
        if (next != '\n') {
            reader.reset();
        }
    }

    private static void addLine(List<String> lines, StringBuilder current, int maxLines) throws TextLimitException {
        if (lines.size() == maxLines) {
            throw new TextLimitException("more than " + maxLines + " lines");
        }
        lines.add(current.toString());
        current.setLength(0);
    }

    /** Writes UTF-8 lines. Closing the writer flushes it; the file is complete after the block. */
    public static void writeLines(Path file, List<String> lines) throws IOException {
        try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            for (String line : lines) {
                writer.write(line);
                writer.newLine();
            }
        }
    }

    /** Replaces malformed input with U+FFFD and never reports a problem. Use deliberately. */
    public static String decodeLenient(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }

    /** The classic bug: decoding with the wrong charset turns bytes into the wrong characters. */
    public static String decodeAsLatin1(byte[] bytes) {
        return new String(bytes, StandardCharsets.ISO_8859_1);
    }
}
