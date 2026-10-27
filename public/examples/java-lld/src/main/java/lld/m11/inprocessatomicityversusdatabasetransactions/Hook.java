package lld.m11.inprocessatomicityversusdatabasetransactions;

/** Named pause/failure point that tests can use to force an interleaving or a crash at an exact line. */
@FunctionalInterface
public interface Hook {

    Hook NONE = point -> { };

    void at(String point);
}
