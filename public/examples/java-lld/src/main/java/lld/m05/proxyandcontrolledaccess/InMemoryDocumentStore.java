package lld.m05.proxyandcontrolledaccess;

import java.util.HashMap;
import java.util.Map;

/** The real subject. Counts reads so tests can see how many calls actually reached it. */
public final class InMemoryDocumentStore implements DocumentStore {
    private final Map<String, String> documents = new HashMap<>();
    private int reads;

    @Override
    public synchronized String read(String id) throws MissingDocumentException {
        reads++;
        String text = documents.get(id);
        if (text == null) {
            throw new MissingDocumentException(id);
        }
        return text;
    }

    @Override
    public synchronized void write(String id, String text) {
        documents.put(id, text);
    }

    public synchronized int reads() {
        return reads;
    }
}
