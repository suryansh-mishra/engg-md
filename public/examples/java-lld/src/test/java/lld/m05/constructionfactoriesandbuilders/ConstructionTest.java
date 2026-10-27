package lld.m05.constructionfactoriesandbuilders;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.List;
import lld.m05.constructionfactoriesandbuilders.demo.HidingDemo;
import lld.m05.constructionfactoriesandbuilders.demo.TelescopingConfig;
import org.junit.jupiter.api.Test;

class ConstructionTest {
    private static final Endpoint API = Endpoint.of("API.Example.com ", 8443);

    @Test
    void staticFactoriesNormaliseAndValidate() {
        assertEquals("api.example.com:8443", API.toString());
        assertEquals(Endpoint.of("a.io", 443), Endpoint.https("A.io"));
        assertEquals(Endpoint.of("h", 9000), Endpoint.parse("h:9000"));
        assertThrows(IllegalArgumentException.class, () -> Endpoint.of(" ", 80));
        assertThrows(IllegalArgumentException.class, () -> Endpoint.of("h", 70_000));
        assertThrows(IllegalArgumentException.class, () -> Endpoint.parse("nocolon"));
        assertThrows(IllegalArgumentException.class, () -> Endpoint.parse("h:abc"));
    }

    @Test
    void builderAppliesDefaultsAndNamedSetters() {
        ClientConfig c = ClientConfig.builder(API).readTimeout(Duration.ofSeconds(60)).header("X-A", "1").build();
        assertEquals(Duration.ofSeconds(5), c.connectTimeout());
        assertEquals(Duration.ofSeconds(60), c.readTimeout());
        assertEquals(2, c.maxRetries());
        assertTrue(c.tls());
        assertEquals("1", c.headers().get("X-A"));
    }

    @Test
    void buildReportsEveryViolationAtOnce() {
        ClientConfig.Builder b = ClientConfig.builder(Endpoint.https("h"))
                .connectTimeout(Duration.ofSeconds(10))
                .readTimeout(Duration.ofSeconds(2))
                .maxRetries(11)
                .tls(false);
        IllegalStateException e = assertThrows(IllegalStateException.class, b::build);
        assertTrue(e.getMessage().contains("readTimeout must be at least connectTimeout"));
        assertTrue(e.getMessage().contains("maxRetries must be in 0..10 but was 11"));
        assertTrue(e.getMessage().contains("port 443 requires tls"));
    }

    @Test
    void builtConfigIsNotAffectedByLaterBuilderChanges() {
        ClientConfig.Builder b = ClientConfig.builder(API).header("X-A", "1");
        ClientConfig first = b.build();
        b.header("X-B", "2").maxRetries(7);
        ClientConfig second = b.build();
        assertEquals(1, first.headers().size());
        assertEquals(2, first.maxRetries());
        assertEquals(2, second.headers().size());
        assertEquals(7, second.maxRetries());
        assertNotSame(first, second);
    }

    @Test
    void headersViewCannotBeMutated() {
        ClientConfig c = ClientConfig.builder(API).header("X-A", "1").build();
        assertThrows(UnsupportedOperationException.class, () -> c.headers().put("X-B", "2"));
    }

    @Test
    void toBuilderCopiesWithoutChangingTheOriginal() {
        ClientConfig base = ClientConfig.builder(API).header("X-A", "1").maxRetries(4).build();
        ClientConfig changed = base.toBuilder().maxRetries(0).header("X-B", "2").build();
        assertEquals(4, base.maxRetries());
        assertEquals(1, base.headers().size());
        assertEquals(0, changed.maxRetries());
        assertEquals(List.of("X-A", "X-B"), List.copyOf(changed.headers().keySet()));
    }

    @Test
    void positionalConstructorAcceptsSwappedTimeoutsSilently() {
        Duration connect = Duration.ofSeconds(5);
        Duration read = Duration.ofSeconds(30);
        TelescopingConfig swapped = new TelescopingConfig("h", read, connect, 2, true);
        assertEquals(Duration.ofSeconds(30), swapped.connectTimeout());
        assertEquals(Duration.ofSeconds(5), swapped.readTimeout());

        ClientConfig.Builder b = ClientConfig.builder(API).connectTimeout(read).readTimeout(connect);
        assertThrows(IllegalStateException.class, b::build);
    }

    @Test
    void factoryMethodLetsSubclassChooseTheProduct() {
        List<Row> rows = List.of(Row.of("a", "b,c"), Row.of("say \"hi\"", "x"));
        Exporter csv = new CsvExporter();
        Exporter json = new JsonArrayExporter();
        assertEquals("# format=csv\na,\"b,c\"\n\"say \"\"hi\"\"\",x\n", csv.export(rows));
        assertEquals("# format=json-array\n[\"a\",\"b,c\"]\n[\"say \\\"hi\\\"\",\"x\"]\n", json.export(rows));
    }

    @Test
    void clientCodeWorksWithAnyCreatorAndAnAnonymousOneToo() {
        Exporter upper = new Exporter() {
            @Override
            protected RowFormatter createFormatter() {
                return new RowFormatter() {
                    @Override
                    public String format(Row row) {
                        return String.join("|", row.cells()).toUpperCase(java.util.Locale.ROOT);
                    }

                    @Override
                    public String name() {
                        return "upper";
                    }
                };
            }
        };
        assertEquals("# format=upper\nA|B\n", upper.export(List.of(Row.of("a", "b"))));
    }

    @Test
    void staticFactoryIsHiddenNotOverridden() {
        assertEquals("Parent.create", HidingDemo.Parent.create());
        assertEquals("Child.create", HidingDemo.Child.create());
        assertEquals("Parent.create", HidingDemo.staticViaParentVariable());
        assertEquals("Child.createInstance", HidingDemo.instanceViaParentVariable());
        assertNotEquals(HidingDemo.staticViaParentVariable(), HidingDemo.instanceViaParentVariable());
    }
}
