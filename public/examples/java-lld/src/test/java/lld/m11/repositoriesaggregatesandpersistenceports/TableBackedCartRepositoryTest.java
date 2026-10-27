package lld.m11.repositoriesaggregatesandpersistenceports;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

class TableBackedCartRepositoryTest extends CartRepositoryContract {

    @Override
    CartRepository newRepository() {
        return new TableBackedCartRepository();
    }

    @Test
    void noOrphanLineRowsSurviveReplaceOrDelete() {
        TableBackedCartRepository repo = new TableBackedCartRepository();
        repo.save(new Cart("c1", List.of(new CartLine("a", 1), new CartLine("b", 1))));
        repo.save(new Cart("c1", List.of(new CartLine("a", 1))));
        assertEquals(1, repo.lineRowCount());
        repo.delete("c1");
        assertEquals(0, repo.lineRowCount());
    }
}
