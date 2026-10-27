package lld.m11.conditionalupdatesversioningandlocks;

/** A value with the version it was read at. Version 0 never exists; the first stored version is 1. */
public record Versioned<V>(V value, long version) {
}
