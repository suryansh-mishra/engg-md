package lld.m04.umlclassdiagramsandrelationships;

import java.util.Objects;

/**
 * Dependency: Statement (client) uses AccountFormatter (supplier) only as a method parameter. There
 * is no field, so there is no association; change the supplier's signature and this class breaks,
 * which is exactly what a dashed dependency arrow says.
 */
public final class Statement {

    public String render(Account account, AccountFormatter formatter) {
        Objects.requireNonNull(formatter, "formatter");
        return "Statement: " + formatter.format(account);
    }
}
