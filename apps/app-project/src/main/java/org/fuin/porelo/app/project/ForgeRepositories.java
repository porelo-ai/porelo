package org.fuin.porelo.app.project;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.fuin.porelo.app.account.ForgeServices;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.project.ForgeRefusal.Reason;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.ForgeDirectoryRefused;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.ReachablePage;
import org.fuin.porelo.build.api.ReachableRepository;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.RunningTelemetry;
import org.fuin.porelo.gate.SourceInputs;
import org.fuin.porelo.wire.adapter.AdapterRefused;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * Reads every repository the person's credentials reach, instance by instance: one that cannot
 * answer is named, and the others still answer.
 *
 * <p>What an adapter answers is a forge's text, and it ends as the address of a start: each row is
 * judged before anyone sees it, and the rows, pages and characters read are bounded. Nothing is cut
 * short unsaid: an instance that passes a bound is refused, and one whose rows are left out is
 * named beside those that are shown.
 *
 * <p>A forge counts its requests against the person, so one read of an instance is in flight at a
 * time, shared by all who ask, and a refusal is answered again for {@link #REMEMBERED}, or for as
 * long as the forge asks to be left alone.
 */
public final class ForgeRepositories {

    /** The most pages read of one instance. */
    static final int MOST_PAGES = 100;

    /** The most rows one reading holds, of all instances together. */
    static final int MOST_ROWS = 20_000;

    /** The most characters one reading's rows hold together. */
    static final long MOST_CHARACTERS = 8_000_000;

    /** The longest name, address or branch of a row. */
    static final int LONGEST = 1024;

    /** The longest cursor taken back to an adapter. */
    static final int LONGEST_CURSOR = 4096;

    /** How long an instance's refusal is answered without asking it again. */
    static final Duration REMEMBERED = Duration.ofSeconds(5);

    /**
     * The longest a forge's own wait is kept to: one that names a longer one, rightly or not, is
     * asked again after it, so that no forge's word keeps the person out for hours.
     */
    static final Duration LONGEST_REMEMBERED = Duration.ofMinutes(10);

    /**
     * How long the whole reading of an instance may take; whoever waits for it, waits no longer.
     */
    private static final Duration LIMIT = Duration.ofMinutes(2);

    private static final String DIGEST = "HmacSHA256";

    private final Parts parts;

    private final Map<String, CompletableFuture<Answer>> flights = new ConcurrentHashMap<>();

    private final Map<String, Remembered> refusals = new ConcurrentHashMap<>();

    /** What keys the digest of a token, made anew in each process. */
    private final byte[] secret = new byte[32];

    /** What came of asking an instance, with how long it is answered again, if at all. */
    private record Asked(Answer answer, @Nullable Duration remembered, long retryAfter) {

        private Asked(final Answer answer, final @Nullable Duration remembered) {
            this(answer, remembered, 0);
        }

        private static Asked refused(final ForgeRefusal refusal) {
            return new Asked(Answer.of(refusal), REMEMBERED);
        }

        private static Asked limited(final ForgeRefusal refusal, final long retryAfter) {
            final long seconds =
                    Math.clamp(retryAfter, REMEMBERED.toSeconds(), LONGEST_REMEMBERED.toSeconds());
            return new Asked(Answer.of(refusal), Duration.ofSeconds(seconds), retryAfter);
        }
    }

    /** A refusal, and until when the forge is not asked again. */
    private record Remembered(ForgeRefusal refusal, Instant since, Instant until, long retryAfter) {

        /** The refusal as it is true now: a forge's wait has become shorter. */
        private ForgeRefusal at(final Instant now) {
            return retryAfter <= 0
                    ? refusal
                    : ForgeRepositories.limited(
                            refusal.instance(),
                            Math.max(1, retryAfter - Duration.between(since, now).toSeconds()));
        }
    }

    /** One page of an instance's repositories. */
    @FunctionalInterface
    interface Pages {

        /**
         * Asks for a page.
         *
         * @param cursor Where it starts, or {@code null} for the first.
         * @return The page.
         */
        ReachablePage page(@Nullable String cursor);
    }

    /** Starts an instance's adapter and asks it. */
    @FunctionalInterface
    interface Asking {

        /**
         * Asks an instance.
         *
         * @param instance The instance and its token.
         * @param reading What reads the pages.
         * @return What it answered.
         */
        Answer ask(ForgeInstances.Instance instance, Function<Pages, Answer> reading);
    }

    /**
     * What one call reaches, from one look at what is installed.
     *
     * @param instances The instances, all or the one chosen.
     * @param asking Asks one of them.
     */
    record Reach(List<ForgeInstances.Instance> instances, Asking asking) {}

    /**
     * What this needs of the machine.
     *
     * @param reach Finds the instances, all or the one chosen, and what asks them.
     * @param clock When a refusal was answered.
     * @param limit How long the whole reading of an instance may take.
     */
    record Parts(Function<@Nullable String, Reach> reach, InstantSource clock, Duration limit) {

        static Parts of(final PoreloContext context) {
            return new Parts(
                    chosen -> {
                        final ForgeServices.Installed forges = ForgeServices.directories(context);
                        return new Reach(
                                new ForgeInstances(ForgeInstances.Parts.of(context, forges))
                                        .all(chosen),
                                (instance, reading) -> ask(forges, instance, reading));
                    },
                    InstantSource.system(),
                    context.limits().services(LIMIT));
        }

        private static Answer ask(
                final ForgeServices.Installed forges,
                final ForgeInstances.Instance instance,
                final Function<Pages, Answer> reading) {
            final ForgeAccess access =
                    new ForgeAccess(
                            instance.address(), java.util.Objects.requireNonNull(instance.token()));
            return forges.ask(
                    instance.adapter(),
                    instance.address(),
                    // Never a search: the whole is kept and searched here.
                    reader -> reading.apply(cursor -> reader.reachable(access, null, cursor)));
        }
    }

    /**
     * What a reading answers.
     *
     * @param repositories The repositories, by instance.
     * @param refused The instances that did not answer with all of theirs.
     */
    public record Answer(List<ForgeRepository> repositories, List<ForgeRefusal> refused) {

        /** Keeps copies. */
        public Answer {
            repositories = List.copyOf(repositories);
            refused = List.copyOf(refused);
        }

        private static Answer of(final ForgeRefusal refusal) {
            return new Answer(List.of(), List.of(refusal));
        }
    }

    /**
     * Constructor.
     *
     * @param context The machine.
     */
    public ForgeRepositories(final PoreloContext context) {
        this(Parts.of(context));
    }

    ForgeRepositories(final Parts parts) {
        this.parts = parts;
        new SecureRandom().nextBytes(secret);
    }

    /**
     * Reads the repositories.
     *
     * @param chosen The one instance to read, or {@code null} for every one.
     * @return What they answered.
     */
    public Answer read(final @Nullable String chosen) {
        final Reach reach = parts.reach().apply(chosen);
        final List<ForgeInstances.Instance> instances = reach.instances();
        if (chosen != null && instances.isEmpty()) {
            return Answer.of(
                    new ForgeRefusal(
                            chosen,
                            Reason.NO_CREDENTIAL,
                            "no credential of the person names this instance",
                            null));
        }
        final List<CompletableFuture<Answer>> readings =
                instances.stream().map(each -> reading(each, reach.asking())).toList();
        return joined(instances, readings.stream().map(CompletableFuture::join).toList());
    }

    /** Where a repository stands in the list, and how closely the credential that lists it fits. */
    private record Listed(int at, int standing) {}

    /**
     * Puts the answers together. A repository more than one credential of an instance reaches is
     * listed once, as the one for the longest part that holds it says.
     */
    private static Answer joined(
            final List<ForgeInstances.Instance> instances, final List<Answer> answers) {
        final List<ForgeRepository> repositories = new ArrayList<>();
        final List<ForgeRefusal> refused = new ArrayList<>();
        final Map<String, Listed> listed = new HashMap<>();
        long characters = 0;
        for (int i = 0; i < answers.size(); i++) {
            final ForgeInstances.Instance instance = instances.get(i);
            final List<ForgeRepository> added = new ArrayList<>();
            final Map<String, Listed> here = new HashMap<>();
            final Map<Integer, ForgeRepository> closer = new HashMap<>();
            for (final ForgeRepository row : answers.get(i).repositories()) {
                final int standing = standing(instance, row);
                final Listed before = listed.get(row.https());
                if (before == null) {
                    here.put(row.https(), new Listed(repositories.size() + added.size(), standing));
                    added.add(row);
                } else if (standing > before.standing()) {
                    here.put(row.https(), new Listed(before.at(), standing));
                    closer.put(before.at(), row);
                }
            }
            long more = added.stream().mapToLong(row -> characters(row)).sum();
            for (final Map.Entry<Integer, ForgeRepository> each : closer.entrySet()) {
                more += characters(each.getValue()) - characters(repositories.get(each.getKey()));
            }
            if (repositories.size() + added.size() > MOST_ROWS
                    || characters + more > MOST_CHARACTERS) {
                refused.add(instance.named(tooMany(instance.address())));
                continue;
            }
            characters += more;
            closer.forEach(repositories::set);
            repositories.addAll(added);
            listed.putAll(here);
            answers.get(i).refused().forEach(each -> refused.add(instance.named(each)));
        }
        return new Answer(repositories, refused);
    }

    /** The length of the part a credential is for, or -1 for a repository outside that part. */
    private static int standing(final ForgeInstances.Instance instance, final ForgeRepository row) {
        final String part =
                instance.part() == null ? "" : instance.part().replaceAll("/+$", "") + "/";
        final String path = URI.create(row.https()).getRawPath();
        return path != null && path.startsWith("/" + part) ? part.length() : -1;
    }

    /** One read of an instance for all who ask while it runs, answered at its deadline at last. */
    private CompletableFuture<Answer> reading(
            final ForgeInstances.Instance instance, final Asking asking) {
        if (instance.refusal() != null) {
            // Judged here without asking anyone, so a fix counts at the next call.
            return CompletableFuture.completedFuture(Answer.of(instance.refusal()));
        }
        final String key = key(instance);
        final Remembered remembered = refusals.get(key);
        if (remembered != null) {
            final Instant now = parts.clock().instant();
            if (now.isBefore(remembered.until())) {
                return CompletableFuture.completedFuture(Answer.of(remembered.at(now)));
            }
            refusals.remove(key, remembered);
        }
        final CompletableFuture<Answer> mine = new CompletableFuture<>();
        final CompletableFuture<Answer> running = flights.putIfAbsent(key, mine);
        if (running != null) {
            return running;
        }
        final ForgeRefusal late =
                new ForgeRefusal(
                        instance.address(), Reason.UNREACHABLE, "it did not answer in time", null);
        mine.completeOnTimeout(Answer.of(late), parts.limit().toMillis(), TimeUnit.MILLISECONDS);
        Thread.ofVirtual()
                .start(
                        RunningTelemetry.carried(
                                () -> {
                                    Asked asked =
                                            new Asked(Answer.of(broken(instance.address())), null);
                                    try {
                                        asked = asked(instance, asking, mine::isDone);
                                    } finally {
                                        // Past its deadline, what came is no longer what
                                        // was answered.
                                        remember(key, mine.isDone() ? Asked.refused(late) : asked);
                                        // Until here it stays in flight, so a stuck one is
                                        // not read twice.
                                        flights.remove(key, mine);
                                        mine.complete(asked.answer());
                                    }
                                }));
        return mine;
    }

    /** Another credential is another reading; its value is in no key as itself. */
    private String key(final ForgeInstances.Instance instance) {
        try {
            final Mac digest = Mac.getInstance(DIGEST);
            digest.init(new SecretKeySpec(secret, DIGEST));
            digest.update((instance.credential() + "\n").getBytes(StandardCharsets.UTF_8));
            return instance.adapter()
                    + "@"
                    + instance.address()
                    + "@"
                    + HexFormat.of()
                            .formatHex(
                                    digest.doFinal(
                                            String.valueOf(instance.token())
                                                    .getBytes(StandardCharsets.UTF_8)));
        } catch (final GeneralSecurityException ex) {
            throw new IllegalStateException(DIGEST + " is part of every Java runtime", ex);
        }
    }

    private void remember(final String key, final Asked asked) {
        final Instant now = parts.clock().instant();
        refusals.values().removeIf(each -> !now.isBefore(each.until()));
        if (asked.remembered() != null) {
            refusals.put(
                    key,
                    new Remembered(
                            asked.answer().refused().getFirst(),
                            now,
                            now.plus(asked.remembered()),
                            asked.retryAfter()));
        }
    }

    private static ForgeRefusal broken(final String address) {
        return new ForgeRefusal(
                address, Reason.UNREACHABLE, "the reading of it broke off; ask again", null);
    }

    private static boolean cancelled(final Throwable failure) {
        for (Throwable each = failure; each != null; each = each.getCause()) {
            if (each instanceof CommandException command && command.cancelled()) {
                return true;
            }
        }
        return false;
    }

    private Asked asked(
            final ForgeInstances.Instance instance,
            final Asking asking,
            final BooleanSupplier over) {
        try {
            final Answer answer = asking.ask(instance, pages -> whole(instance, pages, over));
            return answer.repositories().isEmpty() && !answer.refused().isEmpty()
                    ? Asked.refused(answer.refused().getFirst())
                    : new Asked(answer, null);
        } catch (final ForgeDirectoryRefused ex) {
            final ForgeRefusal refusal = refused(instance.address(), ex);
            return ex.reason() == ForgeDirectoryRefused.Reason.RATE_LIMITED
                    ? Asked.limited(refusal, ex.retryAfterSeconds())
                    : Asked.refused(refusal);
        } catch (final RuntimeException ex) {
            return cancelled(ex)
                    ? new Asked(Answer.of(broken(instance.address())), null)
                    : Asked.refused(refused(instance, ex));
        } catch (final Error ex) {
            // Nothing the forge said: the others still answer, and the next call reads again.
            return new Asked(Answer.of(broken(instance.address())), null);
        }
    }

    private static ForgeRefusal refused(
            final ForgeInstances.Instance instance, final RuntimeException failure) {
        final String address = instance.address();
        return switch (failure) {
            case FunctionNotSupported ex ->
                    ForgeInstances.notSupported(instance.adapter(), address);
            case AdapterRefused ex ->
                    ex.reason() == AdapterRefused.Reason.LACKS_FUNCTION
                                    || ex.reason() == AdapterRefused.Reason.FUNCTION_UNKNOWN
                            ? ForgeInstances.notSupported(instance.adapter(), address)
                            : new ForgeRefusal(
                                    address,
                                    Reason.UNREACHABLE,
                                    "the adapter " + instance.adapter() + " refused the call",
                                    null);
            case LendingRefused ex ->
                    new ForgeRefusal(
                            address, Reason.UNREACHABLE, String.valueOf(ex.getMessage()), null);
            // Only an answer that came is one that could not be read.
            case BuildReaderException ex ->
                    ex.unanswered()
                            ? new ForgeRefusal(
                                    address, Reason.UNREACHABLE, "it did not answer in time", null)
                            : unread(address, "its answer could not be read");
            default ->
                    new ForgeRefusal(
                            address,
                            Reason.UNREACHABLE,
                            "the adapter " + instance.adapter() + " did not answer",
                            null);
        };
    }

    private static ForgeRefusal limited(final String address, final long retryAfter) {
        return new ForgeRefusal(
                address,
                Reason.RATE_LIMITED,
                "it takes no more requests for now"
                        + (retryAfter > 0 ? "; ask again in " + retryAfter + " seconds" : ""),
                null);
    }

    private static ForgeRefusal refused(final String address, final ForgeDirectoryRefused ex) {
        return switch (ex.reason()) {
            case RATE_LIMITED -> limited(address, ex.retryAfterSeconds());
            case CREDENTIAL_REFUSED ->
                    new ForgeRefusal(
                            address,
                            Reason.CREDENTIAL_REFUSED,
                            "it does not honor the credential; renew it",
                            null);
            case UNREACHABLE ->
                    new ForgeRefusal(address, Reason.UNREACHABLE, "it did not answer", null);
            case NO_SUCH_ACCOUNT, NO_SUCH_ORGANIZATION, NO_SUCH_REPOSITORY ->
                    unread(address, "it answered a question it was not asked");
        };
    }

    private static ForgeRefusal unread(final String address, final String detail) {
        return new ForgeRefusal(address, Reason.FORGE_ANSWER, detail, null);
    }

    private static ForgeRefusal tooMany(final String address) {
        return new ForgeRefusal(
                address,
                Reason.BOUNDS,
                "it has more repositories than are shown at once; none of them is shown",
                null);
    }

    /** Every page, until no cursor comes: one that holds no row is not the end. */
    private static Answer whole(
            final ForgeInstances.Instance instance, final Pages pages, final BooleanSupplier over) {
        final String address = instance.address();
        final List<ForgeRepository> rows = new ArrayList<>();
        final Set<String> cursors = new HashSet<>();
        long characters = 0;
        int leftOut = 0;
        String cursor = null;
        // Past the deadline nobody waits for it, so it asks the forge no more.
        for (int page = 0; page < MOST_PAGES && !over.getAsBoolean(); page++) {
            final ReachablePage answered = pages.page(cursor);
            for (final ReachableRepository each : answered.repositories()) {
                final ForgeRepository row = judged(instance, each);
                if (row == null) {
                    leftOut++;
                } else {
                    rows.add(row);
                    characters += characters(row);
                }
                if (rows.size() + leftOut > MOST_ROWS || characters > MOST_CHARACTERS) {
                    return Answer.of(tooMany(address));
                }
            }
            cursor = answered.cursor();
            if (cursor == null) {
                return new Answer(
                        rows,
                        leftOut == 0
                                ? List.of()
                                : List.of(
                                        new ForgeRefusal(
                                                address,
                                                Reason.BOUNDS,
                                                leftOut
                                                        + (leftOut == 1
                                                                ? " repository is"
                                                                : " repositories are")
                                                        + " left out: the name, address or"
                                                        + " default branch cannot be shown or"
                                                        + " used safely",
                                                null)));
            }
            if (cursor.length() > LONGEST_CURSOR || !cursors.add(cursor)) {
                return Answer.of(unread(address, "its pages do not end"));
            }
        }
        return Answer.of(tooMany(address));
    }

    /** A row as it may be shown, or {@code null} for one that may not be. */
    private static @Nullable ForgeRepository judged(
            final ForgeInstances.Instance instance, final ReachableRepository row) {
        final String ssh = row.ssh();
        final String branch = row.defaultBranch();
        if (unshowable(row.fullName())
                || unshowable(row.https())
                || ssh != null && unshowable(ssh)
                || branch != null && unshowable(branch)
                || !row.https().startsWith("https://")
                || ssh != null && ssh.startsWith("https://")) {
            return null;
        }
        try {
            SourceInputs.address(row.https(), false);
            if (ssh != null) {
                SourceInputs.address(ssh, false);
            }
            if (branch != null) {
                SourceInputs.branch(branch);
            }
        } catch (final SourceInputs.NotAllowed ex) {
            return null;
        }
        if (!sameHost(instance.address(), row.https())) {
            return null;
        }
        return new ForgeRepository(
                instance.address(),
                instance.adapter(),
                row.fullName(),
                row.https(),
                ssh,
                branch,
                row.isPrivate(),
                row.push());
    }

    /** An ssh address may have a host of its own, as many forges give it; an https one not. */
    private static boolean sameHost(final String instance, final String https) {
        try {
            final URI one = URI.create(https);
            final URI other = URI.create(instance);
            return one.getHost() != null
                    && one.getHost().equalsIgnoreCase(other.getHost())
                    && port(one) == port(other);
        } catch (final IllegalArgumentException ex) {
            return false;
        }
    }

    private static int port(final URI https) {
        return https.getPort() < 0 ? 443 : https.getPort();
    }

    private static boolean unshowable(final String value) {
        return value.length() > LONGEST
                || value.codePoints()
                        .anyMatch(
                                each ->
                                        switch (Character.getType(each)) {
                                            case Character.CONTROL,
                                                    Character.FORMAT,
                                                    Character.SURROGATE,
                                                    Character.LINE_SEPARATOR,
                                                    Character.PARAGRAPH_SEPARATOR ->
                                                    true;
                                            default -> false;
                                        });
    }

    private static long characters(final ForgeRepository row) {
        return (long) row.fullName().length()
                + row.https().length()
                + (row.ssh() == null ? 0 : row.ssh().length())
                + (row.defaultBranch() == null ? 0 : row.defaultBranch().length());
    }
}
