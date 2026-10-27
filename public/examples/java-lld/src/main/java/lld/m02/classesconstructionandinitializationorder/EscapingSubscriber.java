package lld.m02.classesconstructionandinitializationorder;

import java.util.ArrayList;
import java.util.List;

/**
 * BROKEN ON PURPOSE: {@code this} escapes from the constructor by registering with a hub that
 * calls back immediately. The callback runs while {@code name} is still unassigned.
 */
public final class EscapingSubscriber {

    /** Calls back each subscriber at registration time. Single-threaded demo. */
    public static final class Hub {
        private final List<EscapingSubscriber> subscribers = new ArrayList<>();

        void register(EscapingSubscriber subscriber) {
            subscribers.add(subscriber);
            subscriber.onWelcome();
        }

        public int size() {
            return subscribers.size();
        }
    }

    private final String name;
    private final List<String> seenNames = new ArrayList<>();

    public EscapingSubscriber(Hub hub, String name) {
        hub.register(this); // escape: 'this' is visible before 'name' is assigned
        this.name = name;
    }

    private void onWelcome() {
        seenNames.add(String.valueOf(name));
    }

    public List<String> namesSeenDuringWelcome() {
        return List.copyOf(seenNames);
    }

    public String name() {
        return name;
    }

    /** The fix: finish construction first, then publish through a factory. */
    public static EscapingSubscriber createRegistered(Hub hub, String name) {
        EscapingSubscriber subscriber = new EscapingSubscriber(name);
        hub.register(subscriber);
        return subscriber;
    }

    private EscapingSubscriber(String name) {
        this.name = name;
    }
}
