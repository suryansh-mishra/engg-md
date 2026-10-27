package lld.m02.primitivesstringsboxingandoverflow;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PrimitivesStringsBoxingAndOverflowTest {

    @Test
    void intAdditionWrapsAroundSilentlyButExactAdditionFails() {
        assertEquals(Integer.MIN_VALUE, NumericFacts.wrappingAdd(Integer.MAX_VALUE, 1));
        assertThrows(ArithmeticException.class, () -> NumericFacts.exactAdd(Integer.MAX_VALUE, 1));
        assertThrows(ArithmeticException.class, () -> NumericFacts.addCents(Long.MAX_VALUE, 1));
        assertEquals(1_500L, NumericFacts.addCents(1_000L, 500L));
    }

    @ParameterizedTest(name = "{0} / {1} = {2} remainder {3}")
    @CsvSource({"7, 2, 3, 1", "-7, 2, -3, -1", "7, -2, -3, 1", "-7, -2, 3, -1"})
    void divisionTruncatesTowardZeroAndRemainderFollowsTheDividend(int dividend, int divisor, int quotient, int remainder) {
        assertArrayEquals(new int[] {quotient, remainder}, NumericFacts.divideAndRemainder(dividend, divisor));
    }

    @Test
    void floorModKeepsIndexesNonNegativeWhereRemainderDoesNot() {
        assertEquals(-1, -1 % 5);
        assertEquals(4, NumericFacts.wrapIndex(-1, 5));
        assertEquals(2, NumericFacts.wrapIndex(7, 5));
    }

    @Test
    void narrowingKeepsLowBitsAndTheExactVersionFails() {
        assertEquals(0, NumericFacts.narrow(1L << 32));
        assertEquals(-1, NumericFacts.narrow(0xFFFF_FFFFL));
        assertThrows(ArithmeticException.class, () -> NumericFacts.narrowExact(1L << 32));
        assertEquals(42, NumericFacts.narrowExact(42L));
    }

    @Test
    void absoluteValueOfMinValueIsStillNegativeAndSubtractionComparisonOverflows() {
        assertEquals(Integer.MIN_VALUE, NumericFacts.absoluteValue(Integer.MIN_VALUE));
        // MAX_VALUE is greater than -1, but the subtraction wraps to a negative number.
        assertTrue(NumericFacts.brokenCompare(Integer.MAX_VALUE, -1) < 0);
        assertTrue(Integer.compare(Integer.MAX_VALUE, -1) > 0);
    }

    @Test
    void binaryFloatingPointCannotRepresentTenthsExactly() {
        assertFalse(NumericFacts.pointOnePlusPointTwoEqualsPointThree());
    }

    @Test
    void integerCacheCoversMinus128To127SoIdentityComparisonIsUnreliable() {
        // The API guarantees caching for -128..127; outside that range it is unspecified, so
        // only the guaranteed side is asserted as true and the equals() side always holds.
        assertTrue(BoxingAndStrings.sameBoxedObject(127));
        assertTrue(BoxingAndStrings.sameBoxedObject(-128));
        assertTrue(BoxingAndStrings.equalBoxedValues(1000));
    }

    @Test
    void unboxingNullThrowsNullPointerException() {
        assertEquals(5, BoxingAndStrings.unbox(5));
        assertThrows(NullPointerException.class, () -> BoxingAndStrings.unbox(null));
    }

    @Test
    void stringIdentityDiffersFromStringEqualityAndStringsAreImmutable() {
        assertFalse(BoxingAndStrings.literalIsSameObjectAsNewString());
        assertTrue(BoxingAndStrings.literalEqualsNewString());
        assertArrayEquals(new String[] {"ok", "ok!"}, BoxingAndStrings.appendDoesNotModify("ok"));
    }

    @Test
    void lengthCountsUtf16CodeUnitsNotCharactersAndCharIsArithmetic() {
        String grinning = "\uD83D\uDE00"; // U+1F600, one code point, two UTF-16 code units
        assertEquals(2, BoxingAndStrings.codeUnits(grinning));
        assertEquals(1, BoxingAndStrings.codePoints(grinning));
        assertEquals('c', BoxingAndStrings.nextLetter('b'));
    }
}
