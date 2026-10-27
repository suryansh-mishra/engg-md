package lld.m05.constructionfactoriesandbuilders;

import java.util.stream.Collectors;

public final class CsvExporter extends Exporter {
    @Override
    protected RowFormatter createFormatter() {
        return new CsvFormatter();
    }

    static final class CsvFormatter implements RowFormatter {
        @Override
        public String format(Row row) {
            return row.cells().stream().map(CsvFormatter::quote).collect(Collectors.joining(","));
        }

        @Override
        public String name() {
            return "csv";
        }

        private static String quote(String cell) {
            boolean needs = cell.indexOf(',') >= 0 || cell.indexOf('"') >= 0 || cell.indexOf('\n') >= 0;
            return needs ? '"' + cell.replace("\"", "\"\"") + '"' : cell;
        }
    }
}
