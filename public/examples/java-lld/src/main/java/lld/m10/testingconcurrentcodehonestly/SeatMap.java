package lld.m10.testingconcurrentcodehonestly;

/**
 * A seat map where each seat can be taken by at most one customer.
 *
 * <p>Contract: {@code book(seat, who)} returns {@code true} for exactly one caller per seat, ever;
 * {@code ownerOf(seat)} is the caller whose {@code book} returned {@code true}, or {@code null}.
 */
public interface SeatMap {
    boolean book(int seat, String customer);

    String ownerOf(int seat);
}
