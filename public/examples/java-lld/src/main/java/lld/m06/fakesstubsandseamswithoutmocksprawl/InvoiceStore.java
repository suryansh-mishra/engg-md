package lld.m06.fakesstubsandseamswithoutmocksprawl;

import java.time.LocalDate;
import java.util.List;

/** Seam 1: where invoices live. Two methods are the whole need of the reminder feature. */
public interface InvoiceStore {

    /** Unpaid invoices due strictly before {@code today}, ordered by id. */
    List<Invoice> findOverdue(LocalDate today);

    void save(Invoice invoice);
}
