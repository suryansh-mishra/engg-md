package lld.m02.interfacesinheritanceanddynamicdispatch;

import java.util.Collection;

/** Minimal bag contract used to compare inheritance and delegation. */
public interface Bag {

    void add(String item);

    void addAll(Collection<String> items);

    int size();
}
