package lld.m14.rubricandscoring;

/** The seven scored dimensions of the LLD rubric. Critical dimensions need a 3 or better to pass. */
public enum Dimension {
    REQUIREMENTS("Requirements and scope", false),
    MODEL("Domain model and invariants", true),
    API("API and contracts", false),
    CODE("Code correctness and Java fluency", true),
    CONCURRENCY("Concurrency and failure", true),
    TESTING("Testing", false),
    TRADEOFFS("Trade-offs and communication", false);

    private final String title;
    private final boolean critical;

    Dimension(String title, boolean critical) {
        this.title = title;
        this.critical = critical;
    }

    public String title() {
        return title;
    }

    public boolean critical() {
        return critical;
    }
}
