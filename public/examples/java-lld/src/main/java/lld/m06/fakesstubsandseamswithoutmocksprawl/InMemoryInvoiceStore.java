package lld.m06.fakesstubsandseamswithoutmocksprawl;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** A fake: a working, simplified implementation with real behaviour (queries, upserts). Not thread-safe. */
public final class InMemoryInvoiceStore implements InvoiceStore {

    private final Map<String, Invoice> byId = new TreeMap<>();

    public InMemoryInvoiceStore(List<Invoice> initial) {
        initial.forEach(this::save);
    }

    @Override
    public List<Invoice> findOverdue(LocalDate today) {
        Objects.requireNonNull(today, "today");
        List<Invoice> result = new ArrayList<>();
        for (Invoice i : byId.values()) {
            if (!i.paid() && i.dueDate().isBefore(today)) {
                result.add(i);
            }
        }
        return result;
    }

    @Override
    public void save(Invoice invoice) {
        byId.put(Objects.requireNonNull(invoice, "invoice").id(), invoice);
    }

    public Invoice get(String id) {
        return byId.get(id);
    }
}
