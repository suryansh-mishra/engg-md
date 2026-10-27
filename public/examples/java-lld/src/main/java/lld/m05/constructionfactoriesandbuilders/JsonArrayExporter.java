package lld.m05.constructionfactoriesandbuilders;

import java.util.stream.Collectors;

public final class JsonArrayExporter extends Exporter {
    @Override
    protected RowFormatter createFormatter() {
        return new JsonFormatter();
    }

    static final class JsonFormatter implements RowFormatter {
        @Override
        public String format(Row row) {
            return row.cells().stream().map(JsonFormatter::quote).collect(Collectors.joining(",", "[", "]"));
        }

        @Override
        public String name() {
            return "json-array";
        }

        private static String quote(String cell) {
            StringBuilder sb = new StringBuilder("\"");
            for (char c : cell.toCharArray()) {
                switch (c) {
                    case '"' -> sb.append("\\\"");
                    case '\\' -> sb.append("\\\\");
                    case '\n' -> sb.append("\\n");
                    default -> sb.append(c);
                }
            }
            return sb.append('"').toString();
        }
    }
}
