package lld.m06.failureatomicityandexceptionguarantees;

import java.util.Map;

/** Money moves between named accounts. Balances are whole minor units; the total must never change. */
public interface Bank {

    /** Moves {@code amount} from one account to another. Implementations document their failure guarantee. */
    void transfer(String from, String to, long amount);

    long balance(String account);

    long total();

    Map<String, Long> snapshot();
}
