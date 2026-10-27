package lld.m05.bridgeandindependentvariation;

/** The implementation side of the bridge: primitive delivery operations that know a transport's rules. */
public interface Channel {
    String name();

    Delivery deliver(Message message);
}
