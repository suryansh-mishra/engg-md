package lld.m05.adapterandfacadeatboundaries;

public interface Stock {
    boolean reserve(String sku, int quantity);

    void release(String sku, int quantity);
}
