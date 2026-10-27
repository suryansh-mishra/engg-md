package lld.m05.constructionfactoriesandbuilders;

/** The product of the factory method: one way to turn a row into a line of text. */
public interface RowFormatter {
    String format(Row row);

    String name();
}
