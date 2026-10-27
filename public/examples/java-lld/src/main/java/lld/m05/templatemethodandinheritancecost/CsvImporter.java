package lld.m05.templatemethodandinheritancecost;

/** Concrete step for "key,amount" lines. Stateless. */
public class CsvImporter extends LineImporter {
    @Override
    protected Entry parse(String line) {
        return parseLine(line);
    }

    /** The parsing rule as a plain function, so a strategy-based importer can reuse it. */
    public static Entry parseLine(String line) {
        String[] parts = line.split(",", -1);
        if (parts.length != 2) {
            throw new IllegalArgumentException("expected key,amount but got " + parts.length + " fields");
        }
        try {
            return new Entry(parts[0].strip(), Integer.parseInt(parts[1].strip()));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("amount is not an int: " + parts[1].strip());
        }
    }
}
