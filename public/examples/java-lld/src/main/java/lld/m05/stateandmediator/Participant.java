package lld.m05.stateandmediator;

/** A peer in a {@link ChatRoom}. It knows only the room, never the other peers. */
public interface Participant {
    String name();

    /** Called by the room, outside the room's lock. May throw; the room reports the failure. */
    void receive(String from, String text);
}
