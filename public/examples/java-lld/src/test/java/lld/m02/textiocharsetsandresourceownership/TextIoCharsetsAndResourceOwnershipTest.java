package lld.m02.textiocharsetsandresourceownership;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.MalformedInputException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TextIoCharsetsAndResourceOwnershipTest {

    @TempDir
    Path directory;

    private static BufferedReader reader(String text) {
        return new BufferedReader(new StringReader(text));
    }

    @Test
    void readsLinesWithAnyLineSeparatorAndDropsNoFinalEmptyLine() throws IOException {
        assertEquals(List.of("a", "b", "c", "d"), TextIo.readBounded(reader("a\nb\r\nc\rd"), 10, 10));
        assertEquals(List.of("a", ""), TextIo.readBounded(reader("a\n\n"), 10, 10));
        assertEquals(List.of(), TextIo.readBounded(reader(""), 10, 10));
    }

    @Test
    void boundsAreEnforcedBeforeMemoryIsExhausted() {
        assertThrows(TextLimitException.class, () -> TextIo.readBounded(reader("a\nb\nc"), 2, 10));
        assertThrows(TextLimitException.class, () -> TextIo.readBounded(reader("abcdef"), 10, 5));
        assertThrows(IllegalArgumentException.class, () -> TextIo.readBounded(reader("a"), 0, 10));
    }

    @Test
    void callerOwnsTheReaderPassedIn() throws IOException {
        CloseCountingReader owned = new CloseCountingReader(reader("x\ny"));

        try (owned) {
            TextIo.readBounded(new BufferedReader(owned), 10, 10);
            assertEquals(0, owned.closeCalls()); // the reading method did not close it
        }

        assertEquals(1, owned.closeCalls()); // the owner did, exactly once
    }

    @Test
    void utf8RoundTripPreservesNonAsciiText() throws IOException {
        Path file = directory.resolve("names.txt");

        TextIo.writeLines(file, List.of("café", "naïve", "日本"));

        assertEquals(List.of("café", "naïve", "日本"), TextIo.readLinesStrict(file, 10, 100));
    }

    @Test
    void strictReadFailsOnMalformedUtf8WhileLenientDecodingHidesTheDamage() throws IOException {
        byte[] malformed = {'o', 'k', (byte) 0xC3, (byte) 0x28, '\n'}; // 0xC3 must be followed by 0x80-0xBF
        Path file = directory.resolve("bad.txt");
        Files.write(file, malformed);

        assertThrows(MalformedInputException.class, () -> TextIo.readLinesStrict(file, 10, 100));
        assertEquals("ok\uFFFD(\n", TextIo.decodeLenient(malformed));
    }

    @Test
    void decodingWithTheWrongCharsetProducesDifferentText() {
        byte[] utf8Bytes = "é".getBytes(StandardCharsets.UTF_8);

        assertEquals(2, utf8Bytes.length);
        assertEquals("Ã©", TextIo.decodeAsLatin1(utf8Bytes));
    }
}
