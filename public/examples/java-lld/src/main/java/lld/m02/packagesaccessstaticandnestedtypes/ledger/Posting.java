package lld.m02.packagesaccessstaticandnestedtypes.ledger;

/**
 * A posting is an implementation detail of the ledger package: the class has no modifier, so
 * it is package-private and invisible to code in other packages.
 */
record Posting(String account, long cents) {

    String describe() {
        return account + ":" + cents;
    }
}
