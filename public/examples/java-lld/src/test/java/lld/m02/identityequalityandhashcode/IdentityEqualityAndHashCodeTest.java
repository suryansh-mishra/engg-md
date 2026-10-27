package lld.m02.identityequalityandhashcode;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class IdentityEqualityAndHashCodeTest {

    @Test
    void equalValuesAreDistinctObjectsThatShareAHashCode() {
        Sku a = new Sku("ab-1");
        Sku b = new Sku(" AB-1 ");

        assertNotSame(a, b);
        assertEquals(a, b);
        assertEquals(a.hashCode(), b.hashCode());
    }

    @Test
    void aSetFindsAnEqualButDistinctInstance() {
        Set<Sku> stock = new HashSet<>();
        stock.add(new Sku("AB-1"));

        assertTrue(stock.contains(new Sku("ab-1")));
        assertFalse(stock.add(new Sku("AB-1")));
        assertEquals(1, stock.size());
    }

    @Test
    void equalsIsSymmetricReflexiveAndFalseForNullAndOtherTypes() {
        Sku a = new Sku("X");
        Sku b = new Sku("X");

        assertTrue(a.equals(a));
        assertTrue(a.equals(b) && b.equals(a));
        assertFalse(a.equals(null));
        assertFalse(a.equals("X"));
    }

    @Test
    void equalsWithoutAMatchingHashCodeLosesTheEntry() {
        Set<BrokenSku> stock = new HashSet<>();
        stock.add(new BrokenSku("AB-1"));

        assertTrue(new BrokenSku("AB-1").equals(new BrokenSku("AB-1")));
        assertFalse(stock.contains(new BrokenSku("AB-1")));
    }

    @Test
    void mutatingAKeyAfterInsertionHidesItFromTheSet() {
        MutableKey key = new MutableKey("before");
        Set<MutableKey> keys = new HashSet<>();
        keys.add(key);

        key.rename("after");

        assertEquals(1, keys.size());
        assertFalse(keys.contains(key)); // looked up under the new hash; stored under the old one
        assertTrue(keys.add(key)); // so it can even be added a second time
        assertEquals(2, keys.size());
    }
}
