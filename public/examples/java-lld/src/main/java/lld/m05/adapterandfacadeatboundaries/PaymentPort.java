package lld.m05.adapterandfacadeatboundaries;

/** The interface our code wants: domain types in, domain result out, no vendor exceptions. */
public interface PaymentPort {
    Outcome charge(Charge charge);
}
