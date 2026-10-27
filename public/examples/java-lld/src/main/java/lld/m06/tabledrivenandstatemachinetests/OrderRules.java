package lld.m06.tabledrivenandstatemachinetests;

import java.util.Optional;

/**
 * Legal moves: NEW -PAY-> PAID, PAID -SHIP-> SHIPPED, SHIPPED -DELIVER-> DELIVERED, and CANCEL from NEW or PAID
 * only (once shipped, cancelling is a return, a different workflow). DELIVERED and CANCELLED are terminal.
 */
public final class OrderRules implements TransitionRules {

    @Override
    public Optional<OrderState> next(OrderState from, OrderEvent event) {
        return switch (from) {
            case NEW -> switch (event) {
                case PAY -> Optional.of(OrderState.PAID);
                case CANCEL -> Optional.of(OrderState.CANCELLED);
                case SHIP, DELIVER -> Optional.empty();
            };
            case PAID -> switch (event) {
                case SHIP -> Optional.of(OrderState.SHIPPED);
                case CANCEL -> Optional.of(OrderState.CANCELLED);
                case PAY, DELIVER -> Optional.empty();
            };
            case SHIPPED -> event == OrderEvent.DELIVER ? Optional.of(OrderState.DELIVERED) : Optional.empty();
            case DELIVERED, CANCELLED -> Optional.empty();
        };
    }
}
