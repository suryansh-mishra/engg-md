package lld.cases.library;

import java.util.List;

/** Immutable snapshot of one title. {@code holdQueue} lists members in FIFO order. */
public record TitleStatus(int available, int onLoan, int reserved, List<MemberId> holdQueue) {
    public TitleStatus {
        holdQueue = List.copyOf(holdQueue);
    }
}
