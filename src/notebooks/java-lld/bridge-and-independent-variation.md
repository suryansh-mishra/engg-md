---
title: "Bridge and independent variation"
subtitle: "When a class varies along two independent axes, stop multiplying subclasses: split the axes into two hierarchies joined by one reference, and know when the axes are not really independent."
description: "Model notifications that vary by kind (alert, digest, receipt) and by channel (email, SMS) as a bridge, watch the cross-product version drift apart when a limit is fixed in only one copy, and add a new channel without touching any existing kind."
readingTime: "12 min"
---

A class hierarchy can grow in two directions at once. A notification system has *kinds* of message, an alert, a digest, a receipt, and *channels* to send them on, email and SMS. If you model both with inheritance, each kind-and-channel pair becomes a class: `AlertEmail`, `AlertSms`, `DigestEmail`, `DigestSms`, and so on. Refactoring.Guru describes exactly this growth: adding a new shape and a new colour to a shape hierarchy grows it exponentially, because a new shape needs one subclass per colour and a new colour needs one per shape.[^br] The **Bridge** pattern splits the two axes into separate hierarchies, an *abstraction* and an *implementation*, connected by a reference, so that each can change without the other. The names are old and unhelpful; the structure is one object holding another through an interface.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/notebooks/java-lld/bridge-and-independent-variation.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size"><img src="/images/notebooks/java-lld/bridge-and-independent-variation.svg" width="960" height="540" loading="lazy" alt="Left, a grid of four cross-product subclasses with a forgotten truncation fix in DigestSms. Right, a Notification abstraction with Alert, Digest and Receipt joined by a channel reference to a Channel implementation interface with EmailChannel, SmsChannel and a new JsonChannel, with class counts of three plus three instead of three times three." /></a>
  <figcaption>Figure 1. Kinds and channels as two hierarchies joined by one reference: adding a channel is one class, not one per kind.</figcaption>
</figure>

## Two axes, one reference

The *implementation* side is the transport. It exposes primitive operations and nothing about what is being said:

```java
public interface Channel {
    String name();
    Delivery deliver(Message message);
}
```

`SmsChannel` owns SMS rules and `EmailChannel` owns email rules. The SMS limit is an illustrative 160 Java chars here; real SMS limits depend on the character encoding, which this code does not model. Truncation is the channel's job, and it reports that it happened:

```java
public Delivery deliver(Message m) {
    String full = m.recipient() + ": " + m.subject() + " - " + m.body();
    if (full.length() <= MAX_CHARS) {
        return new Delivery(name(), full, false);
    }
    return new Delivery(name(), full.substring(0, MAX_CHARS - 1) + "…", true);
}
```

`EmailChannel` has a different rule. It refuses line breaks in the recipient and subject, because a newline in a header field would let a caller smuggle an extra header such as `Bcc:` into the message:

```java
private static void rejectLineBreaks(String field, String value) {
    if (value.indexOf('\r') >= 0 || value.indexOf('\n') >= 0) {
        throw new IllegalArgumentException(field + " must not contain a line break");
    }
}
```

The *abstraction* side is the notification: what to say. It holds a `Channel` and delegates the sending, with subclasses supplying only content:

```java
public abstract class Notification {
    private final Channel channel;

    protected Notification(Channel channel) {
        this.channel = Objects.requireNonNull(channel, "channel");
    }

    public final Delivery send(String recipient) {
        return channel.deliver(new Message(recipient, subject(), body()));
    }

    protected abstract String subject();
    protected abstract String body();
}
```

`Alert`, `Digest` and `Receipt` extend it. `Digest` copies its item list with `List.copyOf` and caps it at 50 items, so later mutation by the caller cannot change a queued digest and a runaway list cannot create an unbounded message. `Receipt` formats a `BigDecimal` to exactly two decimals and refuses sub-cent totals. Neither class knows that SMS exists. This matches Refactoring.Guru's description of the roles: the abstraction provides high-level control logic and relies on the implementation object for the low-level work, the implementation interface declares only what the abstraction needs, and the client links the two by passing an implementation to the abstraction's constructor.[^br] The abstraction's interface and the implementation's interface need not match; `Notification.send(recipient)` and `Channel.deliver(Message)` are different on purpose.

## The failure trace: copies that drift

The anti-example `CrossProduct` keeps one class per pair. Each class repeats its channel's rules. Trace a real maintenance event:

1. A bug report says SMS alerts longer than 160 characters are rejected by the carrier. A developer fixes `AlertSms` to truncate to 160 characters with an ellipsis.
2. `DigestSms` is a different class in a different file. It has the same limit and the same bug, and nobody searches for the sibling.
3. A digest of one 400-character item goes out as a 400-plus-character SMS. The test `crossProductCopiesDriftApart` asserts the fixed class returns exactly 160 characters while the forgotten one returns more than 400.
4. With the bridge, the rule exists once. `everyKindGetsEveryChannelsLimitsForFree` sends an alert, a digest and a receipt through `SmsChannel` with 400 characters of content and asserts each wire string is exactly 160 characters, ends with the ellipsis and is flagged truncated.

The cost is counted in classes too. With three kinds and two channels, inheritance needs six leaf classes; the bridge needs three kinds, two channels and the base types. Add a push channel and inheritance needs three more, the bridge one. The test `newChannelWorksWithExistingKindsWithoutEditingThem` defines a JSON channel inside the test and sends a `Receipt` and a `Digest` through it with no change to either class, which is the property Refactoring.Guru credits to the pattern: new abstractions and implementations can be introduced independently.[^br]

## Bridge, Strategy and Adapter share a shape

All three hold a collaborator behind an interface and delegate to it. Refactoring.Guru says Bridge, State, Strategy and to some degree Adapter have very similar structures, all based on composition, and that they solve different problems; the pattern is also a message about intent to other developers.[^br] Use the intent to choose:

| Pattern | The reference points at | Intent | Typical timing |
| --- | --- | --- | --- |
| Bridge | A platform or transport hierarchy | Two axes that vary independently | Designed up front |
| Strategy | One interchangeable algorithm | Swap how one thing is computed | At any point; see [composition, delegation and strategy](/java-lld/composition-delegation-and-strategy/) |
| Adapter | A foreign object | Make an incompatible interface usable | Applied to an existing app; see [adapter and facade](/java-lld/adapter-and-facade-at-boundaries/) |
| State | The current lifecycle behaviour | Behaviour changes as the object changes | See [state and mediator](/java-lld/state-and-mediator/) |

Refactoring.Guru also notes that Bridge is usually designed up front, while Adapter is commonly used with an existing app, and that you can combine Bridge with Abstract Factory when some abstractions work only with specific implementations.[^br] Compatibility between a kind and a channel is a real design question: if `Receipt` only made sense on email, the axes would not be independent and the bridge would be hiding a constraint.

## Trade-offs and when not to use it

| Choice | Gain | Cost |
| --- | --- | --- |
| Bridge | Each axis grows additively; one copy of each rule | Two hierarchies and an interface to design before the second axis proves itself |
| Cross-product subclasses | No indirection; each class is concrete and obvious | Class count multiplies; every rule copied per pair |
| One class with `if (channel == SMS)` | Smallest at first | Every new channel edits every method; the class loses cohesion |
| Enum plus switch in one method | Fine for two stable values | Same edit-everything cost, no extension point |

- **One axis only.** If there are three kinds and one channel, or one kind and three channels, there is no cross-product. A plain interface or Strategy is enough. Refactoring.Guru's own con is that applying the pattern to a highly cohesive class may make the code more complicated.[^br]
- **Axes that are not independent.** If most pairs need special handling, such as an SMS alert that says something different from an email alert, you are writing pair-specific classes behind a bridge. Count how many pairs really share rules before paying for the split.
- **A fixed, small matrix.** Two kinds and two channels that will not grow cost four classes; two hierarchies plus a base class may cost more to read.
- **The primitive set is wrong.** The implementation interface should offer operations every channel can do. If `Channel` grows `supportsAttachments()` and `supportsMarkdown()` checks that the abstraction branches on, the abstraction is learning each platform and the split is leaking.
- **Not a plugin loader.** The bridge says nothing about discovery or configuration of channels; the client still chooses which `Channel` to pass in.
- **Real transports are not here.** These channels render a wire string. Network failure, retries and idempotent sending belong to [errors and retry contracts](/system/learn/errors-and-retry-contracts/), not to this pattern.

## Exercise

1. Add `PushChannel` with a 100-character limit and a title that is capped separately at 30 characters. Show that `Alert`, `Digest` and `Receipt` compile unchanged and that a test over all three kinds passes.
2. Add `Reminder`, a fourth kind with a due date taken from an injected `Clock`. Show no channel class changes.
3. Make `Notification` able to switch channel after construction by returning a copy. Decide what it must copy and why the abstraction should stay immutable.
4. Write a test in which two `Digest`s share a channel instance. Say what would break if `EmailChannel` kept mutable state, and what a safe stateful channel would need.

**Acceptance criteria:** no existing kind or channel file changes for items 1 and 2; truncation is asserted through `Delivery.truncated()` and the exact wire length; email line-break rejection still passes; no test sleeps.

<details class="knowledge-check">
<summary>What problem does Bridge solve, why did the cross-product version fail, and when is the pattern not worth it?</summary>

Bridge separates two independent axes of variation, here message kind and transport, into an abstraction hierarchy and an implementation hierarchy joined by one reference, so each grows on its own and each transport rule exists once. The cross-product version needs a class per pair and copies each rule into several classes, so a fix made in `AlertSms` was missed in `DigestSms` and a digest was sent at more than 400 characters. Skip the pattern when only one axis varies, when the matrix is small and fixed, when most pairs need special handling, or when the implementation interface keeps growing platform checks.

For the exercise: `PushChannel` is one new class implementing `Channel`, and its title cap is its own rule; `Reminder` extends `Notification` and reads the time from an injected `Clock`, so channels are untouched. A channel switch returns a new notification with the same content and a different `Channel`, which keeps the abstraction immutable and thread-safe to share. A stateful shared channel would need its own synchronisation or no shared state at all, because several notifications may call it at once.

</details>

**Takeaway:** use Bridge when two axes really vary independently and each will grow, put each axis's rules in one place, and decline it when there is only one axis, the matrix is small, or the pairs are not actually independent.

Evidence: [Notification.java](/examples/java-lld/src/main/java/lld/m05/bridgeandindependentvariation/Notification.java), [Channel.java](/examples/java-lld/src/main/java/lld/m05/bridgeandindependentvariation/Channel.java), [SmsChannel.java](/examples/java-lld/src/main/java/lld/m05/bridgeandindependentvariation/SmsChannel.java), [EmailChannel.java](/examples/java-lld/src/main/java/lld/m05/bridgeandindependentvariation/EmailChannel.java), [Alert.java](/examples/java-lld/src/main/java/lld/m05/bridgeandindependentvariation/Alert.java), [Digest.java](/examples/java-lld/src/main/java/lld/m05/bridgeandindependentvariation/Digest.java), [Receipt.java](/examples/java-lld/src/main/java/lld/m05/bridgeandindependentvariation/Receipt.java), [CrossProduct.java](/examples/java-lld/src/main/java/lld/m05/bridgeandindependentvariation/demo/CrossProduct.java). Run `mvn -Dtest='lld.m05.bridgeandindependentvariation.*Test' test` from `public/examples/java-lld`. Executed on OpenJDK 21.0.13 with JUnit Jupiter 6.1.3: 8 tests, 0 failures. Related: previous lesson [adapter and facade at boundaries](/java-lld/adapter-and-facade-at-boundaries/), next lesson [composite and iterator contracts](/java-lld/composite-and-iterator-contracts/).

## References

[^br]: Refactoring.Guru, [Bridge](https://refactoring.guru/design-patterns/bridge): the exponential-growth example, the abstraction and implementation roles, applicability, implementation steps, the con about cohesive classes and the relations with Adapter, State, Strategy, Abstract Factory and Builder. Secondary source; the sections named here were read.
