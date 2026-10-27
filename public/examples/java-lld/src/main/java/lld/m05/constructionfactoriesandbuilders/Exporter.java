package lld.m05.constructionfactoriesandbuilders;

import java.util.List;
import java.util.Objects;

/**
 * Creator in the Factory Method pattern. {@link #export} holds the workflow (header, row order, line endings) and
 * calls the overridable {@link #createFormatter()} to get the product. Subclasses decide the product class.
 */
public abstract class Exporter {
    public final String export(List<Row> rows) {
        Objects.requireNonNull(rows, "rows");
        RowFormatter formatter = createFormatter();
        StringBuilder out = new StringBuilder("# format=").append(formatter.name()).append('\n');
        for (Row row : rows) {
            out.append(formatter.format(row)).append('\n');
        }
        return out.toString();
    }

    /** The factory method. It is an instance method, so a subclass can override it. */
    protected abstract RowFormatter createFormatter();
}
