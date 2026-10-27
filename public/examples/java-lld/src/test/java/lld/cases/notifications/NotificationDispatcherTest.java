package lld.cases.notifications;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import lld.cases.notifications.FakeProvider.Step;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

@Timeout(60)
class NotificationDispatcherTest {
    private static final RetryPolicy RETRY = new RetryPolicy(4, 100, 150);

    private final List<Long> pauses = Collections.synchronizedList(new ArrayList<>());
    private final BlockingQueue<ChannelOutcome> outcomes = new LinkedBlockingQueue<>();
    private final Map<String, Recipient> recipients = Map.of(
            "both", new Recipient("both", Map.of(Channel.EMAIL, "b@example.test", Channel.SMS, "+100"),
                    Set.of(Channel.EMAIL, Channel.SMS), Set.of("marketing")),
            "mail", new Recipient("mail", Map.of(Channel.EMAIL, "m@example.test", Channel.SMS, "+200"),
                    Set.of(Channel.EMAIL), Set.of()),
            "nobody", new Recipient("nobody", Map.of(), Set.of(), Set.of()));
    private final List<NotificationDispatcher> created = new ArrayList<>();

    private NotificationDispatcher dispatcher(Map<Channel, ChannelSender> senders, DispatcherConfig config) {
        NotificationDispatcher dispatcher = new NotificationDispatcher(id -> Optional.ofNullable(recipients.get(id)),
                senders, config, pauses::add, (id, outcome) -> outcomes.add(outcome));
        created.add(dispatcher);
        return dispatcher;
    }

    private NotificationDispatcher dispatcher(FakeProvider email, FakeProvider sms) {
        Map<Channel, ChannelSender> senders = new EnumMap<>(Channel.class);
        senders.put(Channel.EMAIL, email);
        senders.put(Channel.SMS, sms);
        return dispatcher(senders, new DispatcherConfig(2, 4, 100, RETRY));
    }

    @AfterEach
    void closeAll() {
        created.forEach(NotificationDispatcher::close);
    }

    private static NotificationRequest request(String id, String recipient) {
        return new NotificationRequest(id, recipient, "alerts", "Hello {name}", Map.of("name", "Sam"));
    }

    private void awaitOutcomes(int count) throws InterruptedException {
        for (int i = 0; i < count; i++) {
            if (outcomes.poll(10, TimeUnit.SECONDS) == null) {
                throw new AssertionError("only " + i + " of " + count + " outcomes arrived");
            }
        }
    }

    @Test
    void fansOutToEnabledChannelsWithRenderedBodyAndStableIdempotencyKeys() {
        FakeProvider email = new FakeProvider(true);
        FakeProvider sms = new FakeProvider(true);
        NotificationDispatcher dispatcher = dispatcher(email, sms);

        assertEquals(Admission.ACCEPTED, dispatcher.submit(request("n1", "both")));
        dispatcher.close();

        NotificationStatus status = dispatcher.status("n1").orElseThrow();
        assertEquals(AggregateStatus.ALL_ACCEPTED, status.aggregate());
        assertEquals(ChannelStatus.PROVIDER_ACCEPTED, status.outcomes().get(Channel.EMAIL).status());
        assertEquals(ChannelStatus.SKIPPED, status.outcomes().get(Channel.PUSH).status());
        Message sent = email.attempts().get(0);
        assertEquals("Hello Sam", sent.body());
        assertEquals("b@example.test", sent.address());
        assertEquals("n1:email", sent.idempotencyKey());
        assertEquals("n1:sms", sms.attempts().get(0).idempotencyKey());
    }

    @Test
    void preferencesSuppressMutedCategoriesAndDisabledChannels() {
        FakeProvider email = new FakeProvider(true);
        FakeProvider sms = new FakeProvider(true);
        NotificationDispatcher dispatcher = dispatcher(email, sms);

        NotificationRequest marketing = new NotificationRequest("m1", "both", "marketing", "Sale", Map.of());
        assertEquals(Admission.SUPPRESSED, dispatcher.submit(marketing));
        assertEquals(Admission.SUPPRESSED, dispatcher.submit(request("n2", "nobody")));
        assertEquals(Admission.ACCEPTED, dispatcher.submit(request("n3", "mail")));
        assertEquals(Admission.UNKNOWN_RECIPIENT, dispatcher.submit(request("n4", "ghost")));
        dispatcher.close();

        assertEquals(AggregateStatus.NOTHING_SENT, dispatcher.status("m1").orElseThrow().aggregate());
        assertEquals(1, email.attemptCount(), "only n3 on email; sms is disabled for 'mail'");
        assertEquals(0, sms.attemptCount());
        assertTrue(dispatcher.status("n4").isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"Hi {name}, name=Sam, Hi Sam", "{a}{b}, a=1;b=2, 12", "plain, x=1, plain", "{a} and {a}, a=z, z and z"})
    void templateSubstitutesPlaceholders(String template, String params, String expected) {
        Map<String, String> map = new java.util.HashMap<>();
        for (String pair : params.split(";")) {
            String[] kv = pair.trim().split("=");
            map.put(kv[0], kv[1]);
        }
        assertEquals(expected, Template.render(template, map));
    }

    @Test
    void badTemplatesFailBeforeAnyStateChange() {
        FakeProvider email = new FakeProvider(true);
        NotificationDispatcher dispatcher = dispatcher(email, new FakeProvider(true));
        NotificationRequest broken = new NotificationRequest("n1", "both", "alerts", "Hi {missing}", Map.of());

        assertThrows(IllegalArgumentException.class, () -> dispatcher.submit(broken));
        assertThrows(IllegalArgumentException.class, () -> Template.render("oops {name", Map.of("name", "x")));

        assertTrue(dispatcher.status("n1").isEmpty());
        assertEquals(Admission.ACCEPTED, dispatcher.submit(request("n1", "both")), "the id was not burned");
    }

    @Test
    void aRepeatedIdIsADuplicateAndSendsNothingAgain() {
        FakeProvider email = new FakeProvider(true);
        NotificationDispatcher dispatcher = dispatcher(email, new FakeProvider(true));

        assertEquals(Admission.ACCEPTED, dispatcher.submit(request("n1", "both")));
        assertEquals(Admission.DUPLICATE, dispatcher.submit(request("n1", "mail")), "same id, different content");
        dispatcher.close();

        assertEquals(1, email.attemptCount());
    }

    @RepeatedTest(50)
    void concurrentSubmissionsOfOneIdAdmitExactlyOnce() throws Exception {
        FakeProvider email = new FakeProvider(true);
        FakeProvider sms = new FakeProvider(true);
        NotificationDispatcher dispatcher = dispatcher(email, sms);
        int threads = 8;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<Admission>> results = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                results.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return dispatcher.submit(request("same", "both"));
                }));
            }
            int accepted = 0;
            int duplicates = 0;
            for (Future<Admission> result : results) {
                switch (result.get(10, TimeUnit.SECONDS)) {
                    case ACCEPTED -> accepted++;
                    case DUPLICATE -> duplicates++;
                    default -> throw new AssertionError("unexpected admission");
                }
            }
            assertEquals(1, accepted);
            assertEquals(threads - 1, duplicates);
            dispatcher.close();
            assertEquals(1, email.attemptCount());
            assertEquals(1, sms.attemptCount());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void retryableFailuresBackOffExponentiallyUpToTheCapThenSucceed() {
        FakeProvider email = new FakeProvider(true).script(Step.RETRYABLE_FAILURE, Step.RETRYABLE_FAILURE,
                Step.RETRYABLE_FAILURE);
        NotificationDispatcher dispatcher = dispatcher(email, new FakeProvider(true));

        dispatcher.submit(request("n1", "mail"));
        dispatcher.close();

        ChannelOutcome outcome = dispatcher.status("n1").orElseThrow().outcomes().get(Channel.EMAIL);
        assertEquals(ChannelStatus.PROVIDER_ACCEPTED, outcome.status());
        assertEquals(4, outcome.attempts());
        assertEquals(List.of(100L, 150L, 150L), pauses, "100, then doubling capped at 150");
    }

    @Test
    void exhaustedAndPermanentFailuresAreVisibleNotSwallowed() {
        FakeProvider email = new FakeProvider(true).script(Step.RETRYABLE_FAILURE, Step.RETRYABLE_FAILURE,
                Step.RETRYABLE_FAILURE, Step.RETRYABLE_FAILURE, Step.PERMANENT_FAILURE);
        Map<Channel, ChannelSender> senders = new EnumMap<>(Channel.class);
        senders.put(Channel.EMAIL, email);
        NotificationDispatcher dispatcher = dispatcher(senders, new DispatcherConfig(1, 4, 100, RETRY));

        dispatcher.submit(request("exhausted", "mail"));
        dispatcher.submit(request("permanent", "mail"));
        dispatcher.close();

        ChannelOutcome exhausted = dispatcher.status("exhausted").orElseThrow().outcomes().get(Channel.EMAIL);
        assertEquals(ChannelStatus.FAILED, exhausted.status());
        assertEquals(4, exhausted.attempts());
        assertTrue(exhausted.error().contains("gave up after 4 attempts"), exhausted.error());
        ChannelOutcome permanent = dispatcher.status("permanent").orElseThrow().outcomes().get(Channel.EMAIL);
        assertEquals(1, permanent.attempts(), "a permanent failure is not retried");
        assertTrue(permanent.error().contains("invalid address"));
        assertEquals(AggregateStatus.FAILED, dispatcher.status("permanent").orElseThrow().aggregate());
        assertEquals(2, outcomes.size(), "the listener saw one outcome per notification");
    }

    @Test
    void anInterruptDuringBackoffStopsRetryingAndRestoresTheFlag() {
        FakeProvider provider = new FakeProvider(true).script(Step.RETRYABLE_FAILURE);
        Deliverer deliverer = new Deliverer(provider, RETRY, nanos -> {
            throw new InterruptedException("stop");
        });

        ChannelOutcome outcome = deliverer.deliver(new Message("n", Channel.EMAIL, "a", "b", "n:email"));

        assertEquals(ChannelStatus.FAILED, outcome.status());
        assertEquals("interrupted during backoff", outcome.error());
        assertTrue(Thread.interrupted(), "interrupt flag was restored (and is cleared here for the next test)");
        assertEquals(1, provider.attemptCount());
    }

    @Test
    void aRuntimeExceptionFromAProviderBecomesAFailureAndTheLaneSurvives() {
        FakeProvider email = new FakeProvider(true).script(Step.RUNTIME_FAILURE);
        NotificationDispatcher dispatcher = dispatcher(email, new FakeProvider(true));

        dispatcher.submit(request("bad", "mail"));
        dispatcher.submit(request("good", "mail"));
        dispatcher.close();

        ChannelOutcome bad = dispatcher.status("bad").orElseThrow().outcomes().get(Channel.EMAIL);
        assertEquals(ChannelStatus.FAILED, bad.status());
        assertTrue(bad.error().contains("provider client bug"));
        assertEquals(AggregateStatus.ALL_ACCEPTED, dispatcher.status("good").orElseThrow().aggregate());
    }

    @Test
    void aSlowChannelDoesNotDelayTheOthersAndTheStatusShowsPartialProgress() throws Exception {
        FakeProvider email = new FakeProvider(true);
        FakeProvider sms = new FakeProvider(true).script(Step.BLOCK);
        NotificationDispatcher dispatcher = dispatcher(email, sms);

        dispatcher.submit(request("n1", "both"));
        sms.awaitBlocked();
        awaitOutcomes(1);

        NotificationStatus midway = dispatcher.status("n1").orElseThrow();
        assertEquals(AggregateStatus.IN_PROGRESS, midway.aggregate());
        assertEquals(ChannelStatus.PROVIDER_ACCEPTED, midway.outcomes().get(Channel.EMAIL).status());
        assertEquals(ChannelStatus.PENDING, midway.outcomes().get(Channel.SMS).status());

        sms.release();
        awaitOutcomes(1);
        assertEquals(AggregateStatus.ALL_ACCEPTED, dispatcher.status("n1").orElseThrow().aggregate());
    }

    @Test
    void oneFailedChannelMakesTheAggregatePartial() {
        FakeProvider sms = new FakeProvider(true).script(Step.PERMANENT_FAILURE);
        NotificationDispatcher dispatcher = dispatcher(new FakeProvider(true), sms);

        dispatcher.submit(request("n1", "both"));
        dispatcher.close();

        assertEquals(AggregateStatus.PARTIAL, dispatcher.status("n1").orElseThrow().aggregate());
    }

    @Test
    void aFullLaneRejectsTheWholeRequestAndLeavesNoPartialWork() throws Exception {
        FakeProvider email = new FakeProvider(true);
        FakeProvider sms = new FakeProvider(true).script(Step.BLOCK);
        Map<Channel, ChannelSender> senders = new EnumMap<>(Channel.class);
        senders.put(Channel.EMAIL, email);
        senders.put(Channel.SMS, sms);
        NotificationDispatcher dispatcher = dispatcher(senders, new DispatcherConfig(1, 1, 100, RETRY));

        assertEquals(Admission.ACCEPTED, dispatcher.submit(request("n1", "both")));
        sms.awaitBlocked();
        assertEquals(Admission.ACCEPTED, dispatcher.submit(request("n2", "both")), "second sms waits in the queue");
        awaitOutcomes(2);

        assertEquals(Admission.REJECTED_BUSY, dispatcher.submit(request("n3", "both")));
        assertTrue(dispatcher.status("n3").isEmpty(), "a rejected request is not recorded, so it can be retried");
        assertEquals(Admission.ACCEPTED, dispatcher.submit(request("n4", "mail")), "email lane was left untouched");

        sms.release();
        dispatcher.close();
        assertTrue(email.attempts().stream().noneMatch(m -> m.notificationId().equals("n3")),
                "no half-admitted email for the rejected request");
    }

    @Test
    void anAcceptedThenLostReplyIsRetriedAndDuplicatesUnlessTheProviderHonorsTheKey() {
        FakeProvider naive = new FakeProvider(false).script(Step.ACCEPT_THEN_RETRYABLE_FAILURE);
        FakeProvider honoring = new FakeProvider(true).script(Step.ACCEPT_THEN_RETRYABLE_FAILURE);
        NotificationDispatcher naiveDispatcher = dispatcher(naive, new FakeProvider(true));
        NotificationDispatcher honoringDispatcher = dispatcher(honoring, new FakeProvider(true));

        naiveDispatcher.submit(request("n1", "mail"));
        honoringDispatcher.submit(request("n1", "mail"));
        naiveDispatcher.close();
        honoringDispatcher.close();

        assertEquals(2, naive.attemptCount());
        assertEquals(2, naive.userDeliveries(), "at-least-once: the person received it twice");
        assertEquals(2, honoring.attemptCount());
        assertEquals(1, honoring.userDeliveries(), "same two sends, one delivery, thanks to the idempotency key");
        assertEquals(ChannelStatus.PROVIDER_ACCEPTED,
                naiveDispatcher.status("n1").orElseThrow().outcomes().get(Channel.EMAIL).status());
    }

    @Test
    void theDedupeTableIsBoundedAndAnEvictedIdCanBeSentAgain() throws Exception {
        FakeProvider email = new FakeProvider(false);
        Map<Channel, ChannelSender> senders = new EnumMap<>(Channel.class);
        senders.put(Channel.EMAIL, email);
        NotificationDispatcher dispatcher = dispatcher(senders, new DispatcherConfig(1, 4, 2, RETRY));

        for (String id : List.of("a", "b", "c")) {
            assertEquals(Admission.ACCEPTED, dispatcher.submit(request(id, "mail")));
            awaitOutcomes(1);
        }

        assertTrue(dispatcher.status("a").isEmpty(), "oldest finished record was forgotten to stay within the bound");
        assertEquals(Admission.DUPLICATE, dispatcher.submit(request("c", "mail")));
        assertEquals(Admission.ACCEPTED, dispatcher.submit(request("a", "mail")), "known limitation: resend after eviction");
        dispatcher.close();
        assertEquals(2, email.attempts().stream().filter(m -> m.notificationId().equals("a")).count());
    }

    @Test
    void whenEveryTrackedNotificationIsStillInProgressNewOnesAreRejected() throws Exception {
        FakeProvider email = new FakeProvider(true).script(Step.BLOCK, Step.BLOCK);
        Map<Channel, ChannelSender> senders = new EnumMap<>(Channel.class);
        senders.put(Channel.EMAIL, email);
        NotificationDispatcher dispatcher = dispatcher(senders, new DispatcherConfig(2, 4, 2, RETRY));

        assertEquals(Admission.ACCEPTED, dispatcher.submit(request("a", "mail")));
        assertEquals(Admission.ACCEPTED, dispatcher.submit(request("b", "mail")));
        email.awaitBlocked();

        assertEquals(Admission.REJECTED_TRACKING_FULL, dispatcher.submit(request("c", "mail")));

        email.release();
        dispatcher.close();
    }

    @Test
    void closeDrainsAcceptedWorkRejectsNewWorkAndIsIdempotent() {
        FakeProvider email = new FakeProvider(true);
        NotificationDispatcher dispatcher =
                dispatcher(Map.of(Channel.EMAIL, email), new DispatcherConfig(2, 20, 100, RETRY));
        for (int i = 0; i < 20; i++) {
            assertEquals(Admission.ACCEPTED, dispatcher.submit(request("n" + i, "mail")));
        }

        dispatcher.close();
        dispatcher.close();

        assertEquals(20, email.attemptCount(), "everything admitted before close was sent");
        assertThrows(IllegalStateException.class, () -> dispatcher.submit(request("late", "mail")));
    }

    @Test
    void threadsStayBoundedByTheConfiguredLaneSize() {
        FakeProvider email = new FakeProvider(true);
        Map<Channel, ChannelSender> senders = new EnumMap<>(Channel.class);
        senders.put(Channel.EMAIL, email);
        NotificationDispatcher dispatcher = dispatcher(senders, new DispatcherConfig(3, 200, 500, RETRY));
        for (int i = 0; i < 200; i++) {
            dispatcher.submit(request("n" + i, "mail"));
        }
        dispatcher.close();

        assertEquals(200, email.attemptCount());
        assertTrue(email.threadNames().size() <= 3, "200 sends ran on " + email.threadNames());
        assertTrue(email.threadNames().stream().allMatch(name -> name.startsWith("notify-email-")));
    }
}
