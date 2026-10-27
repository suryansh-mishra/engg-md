package lld.m04.umlclassdiagramsandrelationships;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

class UmlRelationshipsTest {

    @Test
    void associationMultiplicityOneMeansABookCannotExistWithoutAnAuthor() {
        Author author = new Author("Ada");
        Book book = new Book("Notes", author);
        assertSame(author, book.author());
        assertThrows(NullPointerException.class, () -> new Book("Orphan", null));
    }

    @Test
    void aggregatedPlayersOutliveTheTeamAndCanBeShared() {
        Player asha = new Player("Asha");
        Team red = new Team("red");
        Team blue = new Team("blue");
        red.add(asha);
        blue.add(asha);

        red.disband();

        assertTrue(red.players().isEmpty());
        assertEquals(1, blue.players().size());
        assertEquals("Asha", asha.name());
    }

    @Test
    void composedFilesBelongToExactlyOneFolderAndDieWithIt() {
        Folder docs = new Folder("docs");
        DiskFile notes = docs.createFile("notes.txt");
        notes.write("hello");
        assertSame(docs, notes.folder());
        assertThrows(IllegalArgumentException.class, () -> docs.createFile("notes.txt"));

        docs.dispose();

        assertTrue(notes.isDisposed());
        assertThrows(IllegalStateException.class, notes::read);
        assertThrows(IllegalStateException.class, () -> docs.createFile("again.txt"));
        assertTrue(docs.files().isEmpty());
    }

    @Test
    void lowerBoundOfOneIsAClassInvariant() {
        Hospital hospital = new Hospital("emergency");
        hospital.open("radiology");
        hospital.close("emergency");

        assertEquals(1, hospital.departments().size());
        assertThrows(IllegalStateException.class, () -> hospital.close("radiology"));
        assertThrows(IllegalArgumentException.class, () -> new Hospital(" "));
    }

    @Test
    void subclassKeepsTheSuperclassRules() {
        SavingsAccount savings = new SavingsAccount(new BigDecimal("5"));
        savings.deposit(new BigDecimal("200.00"));
        savings.addInterest();

        assertEquals(new BigDecimal("210.0000"), savings.balance());
        Account asAccount = savings;
        assertThrows(IllegalStateException.class, () -> asAccount.withdraw(new BigDecimal("1000")));
    }

    @Test
    void realizationAndDependencyAreVisibleInSignatures() {
        Account account = new Account();
        account.deposit(new BigDecimal("12.50"));

        String text = new Statement().render(account, new PlainFormatter());

        assertEquals("Statement: balance=12.50", text);
        assertTrue(StructureProbe.directSupertypes(PlainFormatter.class).contains(AccountFormatter.class));
        assertTrue(StructureProbe.parameterTypes(Statement.class).contains(AccountFormatter.class));
        assertFalse(StructureProbe.fieldTypes(Statement.class).contains(AccountFormatter.class),
                "a dependency has no field; an association would");
    }

    @Test
    void codeStructureCannotTellAggregationFromComposition() {
        assertTrue(StructureProbe.fieldTypes(Team.class).contains(Player.class));
        assertTrue(StructureProbe.fieldTypes(Folder.class).contains(DiskFile.class));
        // Both are "a collection of parts". Only the lifetime tests above separate them.
    }
}
