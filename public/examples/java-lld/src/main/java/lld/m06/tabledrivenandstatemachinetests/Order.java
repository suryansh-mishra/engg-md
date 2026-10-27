package lld.m06.tabledrivenandstatemachinetests;

import java.util.Objects;

/** A thin aggregate over {@link TransitionRules}: illegal events throw and leave the state unchanged. */
public final class Order {

    private final TransitionRules rules;
    private OrderState state = OrderState.NEW;

    public Order(TransitionRules rules) {
        this.rules = Objects.requireNonNull(rules, "rules");
    }

    public OrderState state() {
        return state;
    }

    public void apply(OrderEvent event) {
        Objects.requireNonNull(event, "event");
        state = rules.next(state, event).orElseThrow(
                () -> new IllegalStateException(event + " is not allowed in " + state));
    }
}
