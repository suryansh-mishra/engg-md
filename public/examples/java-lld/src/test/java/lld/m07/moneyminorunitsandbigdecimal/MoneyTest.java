package lld.m07.moneyminorunitsandbigdecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MoneyTest {

    @Test
    void sameAmountBuiltThreeWaysIsEqualBecauseMoneyHasNoScale() {
        Money a = Money.ofMinor("EUR", 1234);
        Money b = Money.parse("EUR", "12.34");
        Money c = Money.ofMajor("EUR", new BigDecimal("12.3400"), RoundingMode.UNNECESSARY);
        assertEquals(a, b);
        assertEquals(a, c);
        assertEquals(a.hashCode(), c.hashCode());
    }

    @ParameterizedTest(name = "{0} has {1} fraction digits")
    @CsvSource({"EUR,2", "USD,2", "JPY,0", "BHD,3"})
    void fractionDigitsComeFromTheCurrencyNotFromAConstantTwo(String code, int digits) {
        assertEquals(digits, Money.ofMinor(code, 1).fractionDigits());
    }

    @Test
    void displayUsesTheCurrencysOwnDecimalPlaces() {
        assertEquals("12.34 EUR", Money.ofMinor("EUR", 1234).toString());
        assertEquals("500 JPY", Money.ofMinor("JPY", 500).toString());
        assertEquals("1.234 BHD", Money.ofMinor("BHD", 1234).toString());
        assertEquals("-0.05 EUR", Money.ofMinor("EUR", -5).toString());
        assertEquals(new BigDecimal("12.34"), Money.ofMinor("EUR", 1234).toMajor());
    }

    @Test
    void parseNeverRoundsSilently() {
        assertThrows(ArithmeticException.class, () -> Money.parse("EUR", "12.345"));
        assertThrows(ArithmeticException.class, () -> Money.parse("JPY", "12.5"));
        assertEquals(Money.ofMinor("EUR", 1234), Money.parse("EUR", "12.340"), "trailing zero loses nothing");
        assertEquals(Money.ofMinor("JPY", 12), Money.parse("JPY", "12"));
        assertThrows(NumberFormatException.class, () -> Money.parse("EUR", "twelve"));
    }

    @Test
    void currencyWithoutAMinorUnitIsRejectedAtConstruction() {
        assertThrows(IllegalArgumentException.class, () -> Money.ofMinor("XXX", 1));
        assertThrows(IllegalArgumentException.class, () -> Money.ofMinor("EU", 1));
    }

    @Test
    void mixingCurrenciesIsAProgrammerErrorNotAnAnswer() {
        Money eur = Money.ofMinor("EUR", 100);
        Money usd = Money.ofMinor("USD", 100);
        assertThrows(IllegalArgumentException.class, () -> eur.plus(usd));
        assertThrows(IllegalArgumentException.class, () -> eur.minus(usd));
        assertThrows(IllegalArgumentException.class, () -> eur.compareTo(usd));
        assertNotEquals(eur, usd);
    }

    @Test
    void arithmeticIsExactOrThrowsNeverWraps() {
        Money max = Money.ofMinor("EUR", Long.MAX_VALUE);
        Money min = Money.ofMinor("EUR", Long.MIN_VALUE);
        Money one = Money.ofMinor("EUR", 1);
        assertThrows(ArithmeticException.class, () -> max.plus(one));
        assertThrows(ArithmeticException.class, () -> min.minus(one));
        assertThrows(ArithmeticException.class, min::negate);
        assertThrows(ArithmeticException.class, () -> max.times(2));
        assertThrows(ArithmeticException.class, () -> max.times(new BigDecimal("1.5"), RoundingMode.HALF_UP));
        assertEquals(Money.ofMinor("EUR", Long.MAX_VALUE), max.plus(Money.ofMinor("EUR", 0)));
        assertEquals(Money.ofMinor("EUR", -Long.MAX_VALUE), max.negate());
    }

    @Test
    void bigDecimalEqualsConsidersScaleButCompareToDoesNot() {
        BigDecimal twoPointZero = new BigDecimal("2.0");
        BigDecimal twoPointZeroZero = new BigDecimal("2.00");
        assertNotEquals(twoPointZero, twoPointZeroZero);
        assertEquals(0, twoPointZero.compareTo(twoPointZeroZero));
        Set<BigDecimal> hashed = new HashSet<>(Set.of(twoPointZero, twoPointZeroZero));
        Set<BigDecimal> sorted = new TreeSet<>(Set.of(twoPointZero, twoPointZeroZero));
        assertEquals(2, hashed.size(), "HashSet uses equals: two entries for the 'same' amount");
        assertEquals(1, sorted.size(), "TreeSet uses compareTo: one entry");
        assertEquals(new BigDecimal("0.7"), twoPointZero.divide(new BigDecimal(3), RoundingMode.HALF_UP));
        assertEquals(new BigDecimal("0.67"), twoPointZeroZero.divide(new BigDecimal(3), RoundingMode.HALF_UP));
        assertEquals(2, twoPointZero.precision(), "unscaled value 20 has two digits");
        assertEquals(1, twoPointZero.scale());
        assertEquals(3, twoPointZeroZero.precision());
        assertEquals(2, twoPointZeroZero.scale());
    }

    @Test
    void theDoubleConstructorTrapIsDocumentedBehaviourNotSomethingToBuildOn() {
        // Documented JDK behaviour: new BigDecimal(double) is the exact binary value, not the decimal literal.
        BigDecimal fromDouble = new BigDecimal(0.1);
        assertTrue(fromDouble.toPlainString().startsWith("0.1000000000000000055511151231257827021181583404541015625"));
        assertNotEquals(new BigDecimal("0.1"), fromDouble);
    }

    @Test
    void nonTerminatingDivisionDemandsAnExplicitRoundingDecision() {
        assertThrows(ArithmeticException.class, () -> BigDecimal.ONE.divide(new BigDecimal(3)));
        assertEquals(new BigDecimal("0.33"), BigDecimal.ONE.divide(new BigDecimal(3), 2, RoundingMode.HALF_EVEN));
    }

    @ParameterizedTest(name = "{0} minor x 0.5 -> HALF_UP {1}, HALF_EVEN {2}, FLOOR {3}, CEILING {4}")
    @CsvSource({"5,3,2,2,3", "7,4,4,3,4", "-5,-3,-2,-3,-2", "-7,-4,-4,-4,-3", "4,2,2,2,2"})
    void roundingModesDisagreeOnlyOnTheHalfwayCases(long minor, long halfUp, long halfEven, long floor, long ceiling) {
        Money m = Money.ofMinor("EUR", minor);
        BigDecimal half = new BigDecimal("0.5");
        assertEquals(halfUp, m.times(half, RoundingMode.HALF_UP).minorUnits());
        assertEquals(halfEven, m.times(half, RoundingMode.HALF_EVEN).minorUnits());
        assertEquals(floor, m.times(half, RoundingMode.FLOOR).minorUnits());
        assertEquals(ceiling, m.times(half, RoundingMode.CEILING).minorUnits());
        if (minor % 2 != 0) {
            assertThrows(ArithmeticException.class, () -> m.times(half, RoundingMode.UNNECESSARY));
        }
    }

    @Test
    void roundingEachLineVersusRoundingTheTotalIsAPolicyDecision() {
        BigDecimal tax = new BigDecimal("0.05");
        Money line = Money.ofMinor("EUR", 10);
        Money perLine = line.times(tax, RoundingMode.HALF_UP).times(3);
        Money onTotal = line.times(3).times(tax, RoundingMode.HALF_UP);
        assertEquals(Money.ofMinor("EUR", 3), perLine);
        assertEquals(Money.ofMinor("EUR", 2), onTotal);
    }

    @Test
    void orderingWithinOneCurrencyIsNumeric() {
        assertTrue(Money.ofMinor("EUR", -1).compareTo(Money.ofMinor("EUR", 0)) < 0);
        assertFalse(Money.ofMinor("EUR", 0).signum() != 0);
        assertTrue(Money.ofMinor("EUR", 0).isZero());
    }
}
