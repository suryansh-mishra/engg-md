package lld.cases.library;

/** One physical copy: the title it belongs to plus a 1-based copy number. */
public record CopyId(TitleId title, int number) {
    public CopyId {
        if (title == null) {
            throw new IllegalArgumentException("title must not be null");
        }
        if (number <= 0) {
            throw new IllegalArgumentException("copy number must be positive: " + number);
        }
    }
}
