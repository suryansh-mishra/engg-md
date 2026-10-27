package lld.m06.fakesstubsandseamswithoutmocksprawl;

/** Seam 2: the outside world. Throws {@link MailFailure} when delivery fails. */
public interface Mailer {

    void send(String to, String subject, String body);

    final class MailFailure extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public MailFailure(String message) {
            super(message);
        }
    }
}
