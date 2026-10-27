package lld.m05.proxyandcontrolledaccess;

/** The subject interface that the real store and every proxy implement. */
public interface DocumentStore {
    String read(String id) throws MissingDocumentException;

    void write(String id, String text);

    final class MissingDocumentException extends Exception {
        public MissingDocumentException(String id) {
            super("no document " + id);
        }
    }
}
