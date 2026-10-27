package lld.m05.bridgeandindependentvariation;

/** What a channel produced: the channel name, the text it would put on the wire, and whether it cut content. */
public record Delivery(String channel, String wire, boolean truncated) {}
