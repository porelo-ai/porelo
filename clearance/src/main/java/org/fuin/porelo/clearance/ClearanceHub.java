package org.fuin.porelo.clearance;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import org.fuin.porelo.wire.varlink.Caller;
import org.jspecify.annotations.Nullable;

/**
 * Decides what happens to each blocked connection, once per destination.
 *
 * <p><strong>Deduplication is not an optimisation here, it is what makes the feature
 * usable.</strong> A blocked connection is retried: an agent's HTTP client, a package manager or a
 * build tool will produce hundreds of identical drop events a second. Asking once per event would
 * bury the desktop and make the answer meaningless.
 *
 * <p>A destination that has been asked about is never asked about again for the life of the task,
 * in either direction. Re-asking after a deny would let an agent extract an allow by simply
 * retrying until the operator's attention slipped - and that is why {@link #restore(List)} exists:
 * the hub of a resumed task starts empty, so without reading its decisions back the retry only has
 * to outlast a watcher rather than an operator.
 */
public class ClearanceHub {

    private final String project;

    private final String task;

    private final ClearancePrompt prompt;

    private final java.util.function.BiConsumer<String, String> allow;

    private final Map<String, Verdict> decided = new ConcurrentHashMap<>();

    private final Map<String, Blocked> seen = new ConcurrentHashMap<>();

    /**
     * How many questions one run asks a person. Each port of one address was a question of its own,
     * asked for the whole prompt time: an agent could keep a person answering, and a real question
     * waited behind a thousand. Beyond it a new destination stays blocked unasked, recorded as
     * {@link Decision#LIMIT}; a client can still answer it.
     */
    static final int MAX_QUESTIONS = 20;

    private final java.util.concurrent.atomic.AtomicInteger questions =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * The destinations whose notification is on screen now, until it is answered there or
     * elsewhere.
     */
    private final java.util.Set<String> asking = ConcurrentHashMap.newKeySet();

    private final List<Consumer<Decision>> listeners = new CopyOnWriteArrayList<>();

    /**
     * The destinations a person answered, at the notification or from a client. A grant of a name
     * gives way to their answer; it overrides only a verdict nobody gave: a question that ran out,
     * one past the limit, or one still on screen.
     */
    private final java.util.Set<String> answered = ConcurrentHashMap.newKeySet();

    /**
     * Names this run was granted while it was running; asked afresh, because grants arrive late.
     */
    private java.util.function.Predicate<String> granted = name -> false;

    /**
     * Addresses nobody is asked about and nobody can allow: the host as the task reaches it, and
     * every IPv4 link-local address.
     */
    private java.util.function.Predicate<String> unasked = address -> false;

    private java.time.Duration hold = java.time.Duration.ZERO;

    private Consumer<String> askingAbout = about -> {};

    private Runnable answeredAll = () -> {};

    /**
     * The hub's lock: what is decided, the firewall and the journal change together under it. A
     * held question waits on it, woken when a client answers or a grant settles it.
     */
    private final Object answers = new Object();

    /**
     * Constructor.
     *
     * @param project Project name, shown to the operator.
     * @param task Task name, shown to the operator.
     * @param prompt How the operator is asked.
     * @param allow Called with the address when the answer is yes.
     */
    public ClearanceHub(
            String project,
            String task,
            ClearancePrompt prompt,
            java.util.function.BiConsumer<String, String> allow) {
        this.project = project;
        this.task = task;
        this.prompt = prompt;
        this.allow = allow;
    }

    /**
     * Sets how long a question the prompt could not put stays open for a client to answer.
     *
     * <p>A session bus without a notification service, or none at all, is where a test account and
     * a headless machine run. Without this the question was gone at once: nothing said the task was
     * waiting, and the list and an interface had nothing they could answer. Zero, the default,
     * keeps that behaviour for a hub that has no client to wait for.
     *
     * @param hold How long, normally the prompt's own timeout.
     */
    public void holdFor(java.time.Duration hold) {
        this.hold = hold;
    }

    /** Who answers at this hub's own prompt, or {@code null} when nobody does. */
    private volatile @Nullable Caller promptAnswerer;

    /**
     * Says who answers at this hub's own prompt: the person at the account's desktop, whose click
     * is their own answer. A prompt that answers by itself, or none at all, names nobody, and
     * neither does a question that ran out.
     *
     * @param answerer Who clicks the notification.
     */
    public void promptAnsweredBy(Caller answerer) {
        this.promptAnswerer = answerer;
    }

    /**
     * Registers what is told when a question is put and when it ends, however it ends.
     *
     * <p>Around the whole question, the prompt and the hold after it, so a task waits for exactly
     * as long as a person can still answer.
     *
     * @param asking Told what is being asked about, as it is shown.
     * @param answered Told that nothing is being asked any more.
     */
    public void onAsking(Consumer<String> asking, Runnable answered) {
        this.askingAbout = asking;
        this.answeredAll = answered;
    }

    /**
     * Registers something to be told about each decision, once, when it is first reached.
     *
     * <p>Once and not per event: the journal and any interface hang off this, and a destination an
     * agent retries a hundred times a second is one decision. A listener that throws is not caught
     * here - the ones that can fail know what to say about it, and this class does not.
     *
     * @param listener Told about each new decision.
     */
    public void onDecision(Consumer<Decision> listener) {
        listeners.add(listener);
    }

    /**
     * Says which names this run has been granted, so they are not asked about.
     *
     * <p>A predicate rather than a list, and consulted on every event rather than once: a grant is
     * made while the task runs, usually because an agent has just been refused something, so a copy
     * taken at start would never contain the grant that matters.
     *
     * @param names Answers whether a name has been granted to this run.
     */
    public void granted(java.util.function.Predicate<String> names) {
        this.granted = names;
    }

    /**
     * Says which addresses are never asked about and never allowed.
     *
     * <p>The host as the task reaches it: the firewall opens only the ports Porelo serves there,
     * and an allow would add the address to the allow set and open every other port with it. The
     * same holds for a cloud's metadata service and any other IPv4 link-local address. A drop there
     * is still recorded, as denied by {@link Decision#HOST}.
     *
     * @param addresses Answers whether an address is never to be asked about.
     */
    public void unasked(java.util.function.Predicate<String> addresses) {
        this.unasked = addresses;
    }

    /**
     * Tells whether an address is one nobody is asked about, so a watcher does not put it in front
     * of anybody as a question.
     *
     * @param address Address as text.
     * @return {@code true} if it is never asked about.
     */
    public boolean neverAsked(String address) {
        return unasked.test(address.strip());
    }

    /**
     * Handles one blocked connection.
     *
     * @param blocked What the firewall stopped.
     * @return The verdict in force for this destination.
     */
    public Verdict handle(Blocked blocked) {

        final String key = blocked.key();
        // The check and the write are one step under the hub's lock, with the firewall and the
        // journal: apart, a client's deny landed between them and a grant wrote over it.
        synchronized (answers) {
            final Verdict without = withoutAsking(blocked);
            if (without != null) {
                return without;
            }
        }

        // Asked outside the lock: a person takes seconds, and a client answers meanwhile.
        Verdict verdict;
        // The hold counts from here, the moment its deadline was shown, not from a failure.
        final long asked = System.nanoTime();
        askingAbout.accept(blocked.shown());
        try {
            verdict =
                    prompt.ask(
                            new ClearanceRequest(
                                    project,
                                    task,
                                    blocked.shown(),
                                    blocked.destination(),
                                    blocked.protocol()));
        } catch (ClearanceException ex) {
            // Not put on any screen, so still open: a client can answer it until the hold runs out.
            verdict = held(key, asked);
        } finally {
            answeredAll.run();
        }
        synchronized (answers) {
            // A person who answered from a client while the notification waited has decided: its
            // running out says nothing. Written over, the firewall was open while the hub said it
            // was not, and a resume never allowed it again. An answer at the notification itself
            // came last, and stands.
            // A client's answer while it waited stands against the notification's too: a person's
            // answer is final, the first one.
            if (!asking.remove(key) && (verdict == Verdict.TIMEOUT || answered.contains(key))) {
                return decided.getOrDefault(key, Verdict.DENY);
            }
            if (verdict != Verdict.TIMEOUT) {
                answered.add(key);
            }
            decided.put(key, verdict);

            if (verdict.allows()) {
                allow.accept(blocked.destination(), blocked.name());
            }
            // A real answer is the person's who clicked it; one that ran out is nobody's.
            announce(
                    blocked,
                    verdict,
                    Decision.PROMPT,
                    verdict == Verdict.TIMEOUT ? null : promptAnswerer);
            return verdict;
        }
    }

    /**
     * Settles a blocked connection that needs no question, under the hub's lock.
     *
     * @param blocked What the firewall stopped.
     * @return The verdict in force, or {@code null} when a person is to be asked; it is then on the
     *     list of questions asked.
     */
    private @Nullable Verdict withoutAsking(Blocked blocked) {
        final String key = blocked.key();
        final Verdict already = decided.get(key);
        if (already != null
                && (already.allows()
                        || answered.contains(key)
                        || neverAsked(blocked.destination())
                        || blocked.name() == null
                        || !granted.test(blocked.name()))) {
            return already;
        }

        if (neverAsked(blocked.destination())) {
            decided.put(key, Verdict.DENY);
            seen.put(key, blocked);
            announce(blocked, Verdict.DENY, Decision.HOST);
            return Verdict.DENY;
        }

        // Somebody has already said this run may reach that name, so there is nothing to ask. The
        // first connection to it was still dropped - the packet is gone and the agent will retry -
        // and every one after this is not.
        if (blocked.name() != null && granted.test(blocked.name())) {
            // A question still on screen is settled: its running out must not undo this, and one
            // held for a client ends now.
            asking.remove(key);
            answers.notifyAll();
            decided.put(key, Verdict.ALLOW);
            seen.put(key, blocked);
            allow.accept(blocked.destination(), blocked.name());
            announce(blocked, Verdict.ALLOW, Decision.GRANTED);
            return Verdict.ALLOW;
        }

        // Recorded before asking, so a burst of retries arriving while the notification is on
        // screen does not produce a second notification.
        decided.put(key, Verdict.DENY);
        seen.put(key, blocked);
        if (questions.incrementAndGet() > MAX_QUESTIONS) {
            announce(blocked, Verdict.DENY, Decision.LIMIT);
            return Verdict.DENY;
        }
        asking.add(key);
        return null;
    }

    /** Waits until a client answers the question or the hold runs out. */
    private Verdict held(String key, long asked) {
        final long until = asked + hold.toNanos();
        synchronized (answers) {
            long left;
            while (asking.contains(key) && (left = until - System.nanoTime()) > 0) {
                try {
                    java.util.concurrent.TimeUnit.NANOSECONDS.timedWait(answers, left);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        return Verdict.TIMEOUT;
    }

    /**
     * Records a verdict that came from somewhere other than this hub's own prompt.
     *
     * <p>Used by the varlink {@code Verdict} method, so an operator can answer from a client that
     * is not the notification Porelo raised. It may arrive for a destination this hub never asked
     * about - the event reaches subscribers before the answer is waited for - and it may arrive
     * after a prompt ran out, which is the only way an expired question is ever answered.
     *
     * @param key Deduplication key for the destination.
     * @param address Address to allow if the verdict allows it.
     * @param verdict What was decided.
     * @param by Who answered, as the connection that brought the answer established them, or {@code
     *     null} when none did; named only with the decision it makes, never with an answer that
     *     comes too late to decide anything.
     */
    public void decide(String key, String address, Verdict verdict, @Nullable Caller by) {
        // Whole under the lock a held question waits on: woken before the verdict was in, it read
        // the stand-in deny and wrote that over the person's allow.
        synchronized (answers) {
            asking.remove(key);
            try {
                final Blocked blocked =
                        seen.computeIfAbsent(key, unknown -> Blocked.fromKey(unknown, address));
                if (neverAsked(address) || neverAsked(blocked.destination())) {
                    // Recorded once, when it was first denied; a client's answer changes nothing.
                    if (decided.put(key, Verdict.DENY) == null) {
                        announce(blocked, Verdict.DENY, Decision.HOST);
                    }
                    return;
                }
                if (answered.contains(key)) {
                    // A person answered already: DENY then ALLOW opened the firewall, and ALLOW
                    // then DENY left it open while the hub said deny. The first answer stands.
                    return;
                }
                if (verdict != Verdict.TIMEOUT) {
                    answered.add(key);
                }
                final Verdict previous = decided.put(key, verdict);
                if (verdict.allows() && (previous == null || !previous.allows())) {
                    // No name here: a verdict from a client names an address, and the name it was
                    // reached by is not part of that call.
                    allow.accept(address, null);
                }
                announce(blocked, verdict, Decision.CLIENT, by);
            } finally {
                answers.notifyAll();
            }
        }
    }

    /**
     * Takes back the decisions of an earlier watcher, without asking anything or recording
     * anything.
     *
     * <p><strong>An allow is applied again, not only remembered.</strong> A resumed task gets a
     * fresh network namespace and the hook rebuilds its ruleset from the project, so the addresses
     * the operator cleared last time are no longer in it: remembering them would leave the hub
     * answering allow for a destination the firewall still drops, which is the worst of the three
     * possible states because nothing asks again.
     *
     * <p>Nothing is announced. These decisions are already in the journal, and writing them again
     * on every resume would make the record grow with the number of restarts rather than with the
     * number of decisions.
     *
     * @param decisions What was decided before, oldest first.
     */
    public void restore(List<Decision> decisions) {
        final Map<String, Decision> last = new LinkedHashMap<>();
        for (final Decision decision : decisions) {
            last.put(decision.key(), decision);
        }
        synchronized (answers) {
            restoreUnderLock(last.values());
        }
    }

    private void restoreUnderLock(java.util.Collection<Decision> last) {
        for (final Decision decision : last) {
            if (neverAsked(decision.destination())) {
                // Allowed by an older watcher that did not know the host; never again.
                decided.put(decision.key(), Verdict.DENY);
                continue;
            }
            decided.put(decision.key(), decision.verdict());
            if (decision.verdict() != Verdict.TIMEOUT
                    && (Decision.PROMPT.equals(decision.source())
                            || Decision.CLIENT.equals(decision.source()))) {
                answered.add(decision.key());
            }
            seen.put(
                    decision.key(),
                    new Blocked(
                            decision.destination(),
                            decision.port(),
                            decision.protocol(),
                            decision.shown()));
            if (decision.verdict().allows()) {
                // Replayed after a restart. The name is not in the journal, and it does not need to
                // be: what was recorded at grant time is already on disk.
                allow.accept(decision.destination(), null);
            }
        }
    }

    private void announce(Blocked blocked, Verdict verdict, String source) {
        announce(blocked, verdict, source, null);
    }

    private void announce(Blocked blocked, Verdict verdict, String source, @Nullable Caller by) {
        final Decision decision =
                new Decision(
                        Instant.now(),
                        project,
                        task,
                        blocked.key(),
                        blocked.destination(),
                        blocked.port(),
                        blocked.protocol(),
                        blocked.shown(),
                        verdict,
                        source,
                        by);
        listeners.forEach(listener -> listener.accept(decision));
    }

    /**
     * Returns the destinations that have been decided, and how.
     *
     * @return Decisions so far.
     */
    /**
     * Returns whether this destination has already been answered.
     *
     * <p>Asked before a question is published, so an answered one is not announced again. A dropped
     * connection is retried, and this hub deliberately records a verdict before asking so a burst
     * produces one question rather than many - without this, every retry still reached a subscriber
     * as though it were open, and an interface put a decided question back on screen with buttons
     * under it. Measured against a real blocked connection on 2026-09-11.
     *
     * <p>A cheaper answer than {@link #decisions()}, which copies the whole map, and this is asked
     * for every dropped packet.
     *
     * @param key Key the destination is decided under.
     * @return Whether something has already been decided for it.
     */
    public boolean settled(String key) {
        return decided.containsKey(key);
    }

    public Map<String, Verdict> decisions() {
        return Map.copyOf(decided);
    }

    /**
     * Returns the destinations that were allowed.
     *
     * @return Allowed keys.
     */
    public Set<String> allowed() {
        return decided.entrySet().stream()
                .filter(entry -> entry.getValue().allows())
                .map(Map.Entry::getKey)
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }
}
