package lld.m05.liskovispandbehavioralcontracts;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import lld.m05.liskovispandbehavioralcontracts.demo.FatStore;
import lld.m05.liskovispandbehavioralcontracts.demo.LossyFifo;
import lld.m05.liskovispandbehavioralcontracts.demo.ReadOnlyFatStore;
import lld.m05.liskovispandbehavioralcontracts.demo.SingleUseFifo;
import lld.m05.liskovispandbehavioralcontracts.demo.StackFifo;
import org.junit.jupiter.api.Test;

/** The contract suite must be able to fail: each violator breaks a named, specific rule. */
class ViolatorsAndRolesTest {

    @Test
    void lossyBufferBreaksThePostconditionOfOfferOnAFullBuffer() {
        assertEquals(List.of("offerToAFullBufferReturnsFalseAndChangesNothing"), FifoContract.failures(LossyFifo::new));
    }

    @Test
    void stackBreaksOrderingEvenThoughEverySignatureMatches() {
        List<String> failed = FifoContract.failures(StackFifo::new);
        assertTrue(failed.contains("acceptedElementsComeBackOldestFirst"), failed.toString());
        assertFalse(failed.contains("nullIsRejectedWithoutChangingState"), failed.toString());
    }

    @Test
    void singleUseBufferStrengthensThePreconditionOnOffer() {
        List<String> failed = FifoContract.failures(SingleUseFifo::new);
        assertEquals(List.of("offersAreValidAfterPollsAndOrderSurvivesWrapAround"), failed);
    }

    @Test
    void validImplementationsFailNothing() {
        assertEquals(List.of(), FifoContract.failures(ArrayRingFifo::new));
        assertEquals(List.of(), FifoContract.failures(LinkedFifo::new));
    }

    @Test
    void readerClientAcceptsBothMutableAndFrozenImplementations() {
        MapRegistry<String, String> live = new MapRegistry<>();
        live.register("u1", "Asha");
        FrozenLookup<String, String> frozen = new FrozenLookup<>(Map.of("u1", "Asha"));

        assertEquals("u1 is Asha", new NameDirectory(live).describe("u1"));
        assertEquals("u1 is Asha", new NameDirectory(frozen).describe("u1"));
        assertEquals("u2 is unknown", new NameDirectory(frozen).describe("u2"));
    }

    @Test
    void frozenLookupHasNoWriteRoleToFake() {
        assertFalse(Registry.class.isAssignableFrom(FrozenLookup.class));
        assertThrows(IllegalStateException.class, () -> {
            MapRegistry<String, String> live = new MapRegistry<>();
            live.register("k", "v");
            live.register("k", "other");
        });
    }

    @Test
    void fatInterfaceMovesTheFailureFromCompileTimeToRunTime() {
        FatStore<String, String> store = new ReadOnlyFatStore<>(Map.of("u1", "Asha"));

        assertEquals("Asha", store.find("u1").orElseThrow());
        assertThrows(UnsupportedOperationException.class, () -> store.register("u2", "Ben"));
    }
}
