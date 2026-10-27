package lld.m02.exceptionsandtrywithresources;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ExceptionsAndTryWithResourcesTest {

    @Test
    void resourcesCloseInReverseOrderOfOpening() {
        List<String> events = new ArrayList<>();

        ExceptionScenarios.useTwoResources(events, false, false);

        assertEquals(List.of(
                "open first", "open second", "use first", "use second", "close second", "close first"),
                events);
    }

    @Test
    void bodyFailureIsPrimaryAndCloseFailureIsSuppressed() {
        List<String> events = new ArrayList<>();

        IllegalStateException primary =
                assertThrows(IllegalStateException.class, () -> ExceptionScenarios.useTwoResources(events, true, true));

        assertEquals("use failed: second", primary.getMessage());
        assertEquals(1, primary.getSuppressed().length);
        assertEquals("close failed: first", primary.getSuppressed()[0].getMessage());
        assertEquals(List.of(
                "open first", "open second", "use first", "use second", "close second", "close first"),
                events); // every resource was still closed
    }

    @Test
    void closeFailureBecomesPrimaryWhenTheBodySucceeds() {
        IllegalStateException failure = assertThrows(
                IllegalStateException.class, () -> ExceptionScenarios.useTwoResources(new ArrayList<>(), false, true));

        assertEquals("close failed: first", failure.getMessage());
        assertEquals(0, failure.getSuppressed().length);
    }

    @Test
    void checkedExceptionCarriesDataAndUncheckedSignalsMisuse() throws InsufficientFundsException {
        assertEquals(700, ExceptionScenarios.withdraw(1000, 300));

        InsufficientFundsException overdraft =
                assertThrows(InsufficientFundsException.class, () -> ExceptionScenarios.withdraw(100, 250));
        assertEquals(150, overdraft.shortfallCents());
        assertThrows(IllegalArgumentException.class, () -> ExceptionScenarios.withdraw(100, 0));
    }

    @Test
    void returnInsideFinallyHidesTheException() {
        assertEquals("looks fine", ExceptionScenarios.returnFromFinallySwallows());
    }

    @Test
    void translatedExceptionKeepsTheOriginalCauseAndFinallyStillRuns() {
        List<String> events = new ArrayList<>();

        IllegalStateException failure =
                assertThrows(IllegalStateException.class, () -> ExceptionScenarios.translate(events));

        assertEquals(NumberFormatException.class, failure.getCause().getClass());
        assertEquals(List.of("translating not a number", "finally ran"), events);
    }
}
