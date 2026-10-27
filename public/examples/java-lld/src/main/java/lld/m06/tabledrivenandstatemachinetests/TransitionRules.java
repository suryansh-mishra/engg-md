package lld.m06.tabledrivenandstatemachinetests;

import java.util.Optional;

/** The transition function under test. Empty means "this event is illegal in this state". */
public interface TransitionRules {

    Optional<OrderState> next(OrderState from, OrderEvent event);
}
