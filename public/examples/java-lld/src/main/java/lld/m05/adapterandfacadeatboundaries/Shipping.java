package lld.m05.adapterandfacadeatboundaries;

public interface Shipping {
    String schedule(String orderId, String sku, int quantity);
}
