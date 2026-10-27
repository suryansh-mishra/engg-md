package lld.m05.abstractfactoryandprototype;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import lld.m05.abstractfactoryandprototype.demo.ShallowChecklist;
import org.junit.jupiter.api.Test;

class AbstractFactoryPrototypeTest {
    @Test
    void eachKitRendersItsOwnFamilyConsistently() {
        String html = new Page(new HtmlKit()).render("Intro", "docs", "https://example.org/a");
        String markdown = new Page(new MarkdownKit()).render("Intro", "docs", "https://example.org/a");
        assertEquals("<h1>Intro</h1>\n<a href=\"https://example.org/a\">docs</a>", html);
        assertEquals("# Intro\n[docs](https://example.org/a)", markdown);
    }

    @Test
    void productsFromOneKitReportThatKitsFamily() {
        for (MarkupKit kit : List.of(new HtmlKit(), new MarkdownKit())) {
            assertEquals(kit.family(), kit.heading().family());
            assertEquals(kit.family(), kit.link().family());
        }
    }

    @Test
    void htmlKitEscapesMarkupInTextAndAttributes() {
        MarkupKit kit = new HtmlKit();
        assertEquals("<h1>a &lt;b&gt; &amp; c</h1>", kit.heading().render("a <b> & c"));
        assertEquals("<a href=\"x&quot; onclick=&quot;y\">&lt;go&gt;</a>", kit.link().render("<go>", "x\" onclick=\"y"));
    }

    @Test
    void mixingProductsFromDifferentKitsIsOnlyCaughtAtRunTime() {
        Heading html = new HtmlKit().heading();
        Link markdown = new MarkdownKit().link();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> new Page(html, markdown));
        assertEquals("mixed families: html heading with markdown link", e.getMessage());
        assertEquals("# T\n[l](u)", new Page(new MarkdownKit().heading(), markdown).render("T", "l", "u"));
    }

    @Test
    void staticFactorySelectsAKitByNameAndRejectsUnknownNames() {
        assertEquals("html", MarkupKits.named("HTML").family());
        assertEquals("markdown", MarkupKits.named("markdown").family());
        assertThrows(IllegalArgumentException.class, () -> MarkupKits.named("latex"));
        assertThrows(NullPointerException.class, () -> MarkupKits.named(null));
    }

    @Test
    void deepCopyOwnsItsItemsAndLeavesTheOriginalAlone() {
        Checklist original = new Checklist("Release", List.of("tag", "build"));
        Checklist copy = original.copy();
        copy.add("announce");
        copy.retitle("Hotfix");
        assertNotSame(original, copy);
        assertEquals(List.of("tag", "build"), original.items());
        assertEquals("Release", original.title());
        assertEquals(List.of("tag", "build", "announce"), copy.items());
    }

    @Test
    void shallowCopyAliasesTheOriginalsItems() {
        ShallowChecklist original = new ShallowChecklist(List.of("tag", "build"));
        ShallowChecklist copy = original.copy();
        copy.add("announce");
        assertEquals(List.of("tag", "build", "announce"), original.items());
    }

    @Test
    void registryStoresAPrivateCopyAndHandsOutFreshCopies() {
        ChecklistRegistry registry = new ChecklistRegistry();
        Checklist template = new Checklist("Release", List.of("tag"));
        registry.register("release", template);
        template.add("changed after registration");

        Checklist first = registry.create("release");
        first.add("client edit");
        Checklist second = registry.create("release");

        assertEquals(List.of("tag"), second.items());
        assertEquals(List.of("tag", "client edit"), first.items());
        assertThrows(IllegalArgumentException.class, () -> registry.create("missing"));
    }
}
