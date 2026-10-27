package lld.m11.repositoriesaggregatesandpersistenceports;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** One suite, run unchanged against every implementation by the two concrete subclasses below. */
abstract class CartRepositoryContract {

    abstract CartRepository newRepository();

    private static Cart cart(String id, CartLine... lines) {
        return new Cart(id, List.of(lines));
    }

    @Test
    void unknownIdIsAbsentNotAnException() {
        assertTrue(newRepository().findById("nope").isEmpty());
    }

    @Test
    void savedAggregateComesBackEqualIncludingLineOrder() {
        CartRepository repo = newRepository();
        Cart original = cart("c1", new CartLine("b", 2), new CartLine("a", 1), new CartLine("z", 9));
        repo.save(original);
        assertEquals(original, repo.findById("c1").orElseThrow());
    }

    @Test
    void emptyCartIsStillACart() {
        CartRepository repo = newRepository();
        repo.save(Cart.empty("c1"));
        assertEquals(Cart.empty("c1"), repo.findById("c1").orElseThrow());
    }

    @Test
    void saveReplacesTheWholeAggregateSoDroppedLinesDisappear() {
        CartRepository repo = newRepository();
        repo.save(cart("c1", new CartLine("a", 1), new CartLine("b", 1), new CartLine("c", 1)));
        repo.save(cart("c1", new CartLine("b", 5)));
        assertEquals(cart("c1", new CartLine("b", 5)), repo.findById("c1").orElseThrow());
    }

    @Test
    void aggregatesAreIsolatedFromEachOther() {
        CartRepository repo = newRepository();
        repo.save(cart("c1", new CartLine("a", 1)));
        repo.save(cart("c2", new CartLine("a", 7)));
        repo.save(cart("c1"));
        assertEquals(cart("c2", new CartLine("a", 7)), repo.findById("c2").orElseThrow());
        assertEquals(Cart.empty("c1"), repo.findById("c1").orElseThrow());
    }

    @Test
    void deleteReportsWhetherSomethingWasRemoved() {
        CartRepository repo = newRepository();
        repo.save(cart("c1", new CartLine("a", 1)));
        assertTrue(repo.delete("c1"));
        assertFalse(repo.delete("c1"));
        assertTrue(repo.findById("c1").isEmpty());
        repo.save(cart("c1", new CartLine("q", 3)));
        assertEquals(cart("c1", new CartLine("q", 3)), repo.findById("c1").orElseThrow(), "no leftovers from before delete");
    }

    @Test
    void loadedAggregateCannotBeUsedToMutateStoredState() {
        CartRepository repo = newRepository();
        repo.save(cart("c1", new CartLine("a", 1)));
        Cart loaded = repo.findById("c1").orElseThrow();
        assertThrows(UnsupportedOperationException.class, () -> loaded.lines().add(new CartLine("x", 1)));
        loaded.withItem("x", 1);
        assertEquals(1, repo.findById("c1").orElseThrow().lines().size(), "changing a value does not save it");
    }

    @Test
    void nullsAreRejected() {
        CartRepository repo = newRepository();
        assertThrows(NullPointerException.class, () -> repo.findById(null));
        assertThrows(NullPointerException.class, () -> repo.save(null));
        assertThrows(NullPointerException.class, () -> repo.delete(null));
    }

    @Test
    void serviceBuiltOnThePortBehavesTheSameOnEveryImplementation() {
        CartService service = new CartService(newRepository());
        service.addItem("c1", "a", 1);
        service.addItem("c1", "a", 2);
        service.addItem("c1", "b", 1);
        Cart afterRemove = service.removeItem("c1", "a");
        assertEquals(cart("c1", new CartLine("b", 1)), afterRemove);
        assertThrows(IllegalArgumentException.class, () -> service.removeItem("ghost", "a"));
    }
}
