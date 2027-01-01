package org.fuin.porelo.app.model;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.HostForgeReviewLending;
import org.fuin.porelo.app.account.HostForgeSettings;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.OrganizationProjects;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.build.api.Lending;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.build.api.PullRequestRow;
import org.fuin.porelo.build.api.ReviewFacts;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.BoundedPrograms;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.RootOwnedFile;
import org.jspecify.annotations.Nullable;

/** Reads a person's host forge reviews and confirms the end of previously observed reviews. */
public final class HostPullRequestReader {
    /** The bound on one daemon reply: one answer, less room for its envelope. */
    private static final int MAXIMUM_REPLY = org.fuin.porelo.app.kernel.AnswerSize.MOST - 64 * 1024;

    private final PoreloContext context;
    private final Path conf;
    private final RootOwnedFile.Attributes attributes;
    private final java.util.function.Supplier<HostReview> reviews;

    private final Lending lending;

    /**
     * A repository whose reviews could not be read this round, while the others' were.
     *
     * @param repository The repository's name in the project.
     * @param reason The machine-readable cause.
     * @param status The forge's status, or {@code null} when the forge was not asked.
     * @param path The path asked, without the host's address or the query, or {@code null}.
     * @param message Porelo's words: status, path and what to do, never the forge's.
     */
    public record Refusal(
            String repository,
            String reason,
            @org.jspecify.annotations.Nullable Integer status,
            @org.jspecify.annotations.Nullable String path,
            String message) {
        /** The fields sent to porelod. */
        public Map<String, Object> asMap() {
            final Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("repository", repository);
            fields.put("reason", reason);
            if (status != null) fields.put("status", status.longValue());
            if (path != null) fields.put("path", path);
            fields.put("message", message);
            return fields;
        }
    }

    /** A bounded observation of a review, with makers read from its commit. */
    public record Pull(
            String repository,
            long number,
            String title,
            String head,
            String author,
            String committer,
            List<String> trailers,
            String state) {
        /** Keeps immutable maker data for a polling round. */
        public Pull {
            trailers = List.copyOf(trailers);
        }

        /** The fields sent to porelod. */
        public Map<String, Object> asMap() {
            return Map.of(
                    "repository",
                    repository,
                    "number",
                    number,
                    "title",
                    title,
                    "head",
                    head,
                    "author",
                    author,
                    "committer",
                    committer,
                    "trailers",
                    trailers,
                    "state",
                    state);
        }
    }

    /**
     * A current open list and confirmed terminal events for one polling round, with the
     * repositories refused this round and the earlier rows of those repositories, kept for the next
     * round since a refusal never ends a review.
     */
    public record Round(List<Pull> open, List<Pull> ended, List<Refusal> refused, List<Pull> kept) {
        /** Keeps immutable snapshots rather than a live watch's collections. */
        public Round {
            open = List.copyOf(open);
            ended = List.copyOf(ended);
            refused = List.copyOf(refused);
            kept = List.copyOf(kept);
        }

        /** A round in which every repository answered. */
        public Round(List<Pull> open, List<Pull> ended) {
            this(open, ended, List.of(), List.of());
        }

        /**
         * A watch's snapshot as one answer of the daemon, refused when it does not fit one;
         * PullRequests pages a reading instead.
         */
        public Map<String, Object> asMap() {
            final Map<String, Object> reply = new LinkedHashMap<>();
            reply.put("pullRequests", open.stream().map(Pull::asMap).toList());
            reply.put("ended", ended.stream().map(Pull::asMap).toList());
            // Absent when every repository answered, so a reply keeps its earlier shape.
            if (!refused.isEmpty())
                reply.put("refused", refused.stream().map(Refusal::asMap).toList());
            if (Json.write(reply).getBytes(StandardCharsets.UTF_8).length > MAXIMUM_REPLY) {
                throw new Refused("bounds", "the review reply exceeds its size bound");
            }
            return reply;
        }
    }

    /** No usable person token was stored; the caller can offer the token command. */
    public static final class MissingToken extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final org.fuin.porelo.core.credential.CredentialNeed need;
        private final @Nullable String credential;

        /**
         * Names what is needed and the credential that was found without a usable value, never the
         * value.
         *
         * @param need What reading the host's forge needs.
         * @param credential The id of the credential found, or {@code null} when none answers.
         */
        public MissingToken(
                org.fuin.porelo.core.credential.CredentialNeed need, @Nullable String credential) {
            super("no usable person token for " + need.words() + "; run porelo host forge-token");
            this.need = need;
            this.credential = credential;
        }

        /** What the host's forge is read with: the person's token at its instance. */
        public org.fuin.porelo.core.credential.CredentialNeed need() {
            return need;
        }

        /** The id of the credential found, or {@code null} when none answers the need. */
        public @Nullable String credential() {
            return credential;
        }
    }

    /** A safe, named refusal; no forge or process error text reaches this exception. */
    public static final class Refused extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String reason;

        Refused(String reason, String message) {
            super(message);
            this.reason = reason;
        }

        /** The machine-readable reason for refusing the observation. */
        public String reason() {
            return reason;
        }
    }

    /** One repository's error answer; the round goes on with the others. */
    private static final class RepositoryRefused extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final String reason;

        RepositoryRefused(String reason, String message) {
            super(message, null, false, false);
            this.reason = reason;
        }

        Refusal of(String repository) {
            return new Refusal(repository, reason, null, null, String.valueOf(getMessage()));
        }
    }

    /** Uses the host's checked configuration and the host forge's installed adapter. */
    public HostPullRequestReader(PoreloContext context) {
        this(
                context,
                context.paths().hostDirectory().resolve("forge.conf"),
                HostCentral.ATTRIBUTES,
                HostReview.installed(
                        context, context.paths().hostDirectory().resolve("forge.conf")),
                HostForgeReviewLending.forReview(context));
    }

    /** With the machine's files, the adapter and what holds the forge supplied by a local test. */
    HostPullRequestReader(
            PoreloContext context,
            Path conf,
            RootOwnedFile.Attributes attributes,
            java.util.function.Supplier<HostReview> reviews,
            Lending lending) {
        this.context = context;
        this.conf = conf;
        this.attributes = attributes;
        this.reviews = reviews;
        this.lending = lending;
    }

    /** Reads a named project's open reviews, including one not yet placed by a start. */
    public List<Pull> open(String project) {
        return poll(project, List.of()).open();
    }

    /**
     * Says whether a read must take the project first: one no start placed here, which the host
     * carries for this person now. Any other name is left to the read's own refusal, so a read
     * never fetches a project the host does not carry for this person.
     *
     * @param project The project's name.
     * @return Whether to take it before reading.
     * @throws Refused {@code not-carried} when the host withholds it or its records do not read.
     */
    public boolean takesFirst(String project) {
        if (!project.matches(Project.NAME_PATTERN)
                || ProjectSource.resolve(context, project).file() != null) {
            return false;
        }
        final OrganizationProjects.Placed carried;
        try {
            carried =
                    OrganizationProjects.of(context).host(System.getProperty("user.name"), project);
        } catch (IOException ex) {
            throw new Refused(
                    "not-carried",
                    "this person's list of carried projects or the host's record of this project does not read; repair it before reading reviews");
        }
        if (carried == null || !carried.project().equals(project)) {
            return false;
        }
        status(project);
        return true;
    }

    /** Resolves a file first, then the host's record for this person, on every polling round. */
    public Round poll(String project, List<Pull> previous) {
        if (project.matches(Project.NAME_PATTERN)
                && ProjectSource.resolve(context, project).file() == null) {
            try {
                final OrganizationProjects.Placed carried =
                        OrganizationProjects.of(context)
                                .host(System.getProperty("user.name"), project);
                if (carried != null && carried.project().equals(project)) {
                    status(project);
                    throw new Refused(
                            "not-carried",
                            "the carried project's verified file is not placed; take the project before reading reviews");
                }
            } catch (IOException ex) {
                throw new Refused(
                        "not-carried",
                        "this person's list of carried projects or the host's record of this project does not read; repair it before reading reviews");
            }
        }
        // Keep the normal file checks and the refusal naming this person's known projects.
        return poll(GateSupport.byName(context, project), previous);
    }

    /** Reads open reviews, fetching missing heads into the reader's own store. */
    public List<Pull> open(Project project) {
        return poll(project, List.of()).open();
    }

    /** Confirms the state of reviews absent from a subsequent open list. */
    public Round poll(Project project, List<Pull> previous) {
        return poll(project.name(), previous, settings -> repositories(project, settings));
    }

    private Round poll(
            String project,
            List<Pull> previous,
            java.util.function.Function<HostForgeSettings, Map<String, URI>> sources) {
        final HostForgeSettings read = HostForgeSettings.read(conf, attributes);
        if (HostForgeSettings.refusal(read, conf, true) != null) {
            throw new Refused(
                    "settings",
                    "repair the host's root-owned forge settings before reading reviews");
        }
        final HostForgeSettings settings =
                java.util.Objects.requireNonNull(read, "absent forge settings are refused");
        if (context.readableCredentials().isEmpty()) {
            throw new Refused(
                    "vault-unreadable",
                    "the vault is locked or unreadable; unlock or repair it before reading reviews");
        }
        final String token = personToken(settings);
        final Map<String, URI> repositories = sources.apply(settings);
        final HostReviews forge = new HostReviews(reviews, settings.port());
        final Map<String, List<PullRequestRow>> scanned = new LinkedHashMap<>();
        final Map<String, Pull> current = new LinkedHashMap<>();
        final Map<String, Refusal> refused = new LinkedHashMap<>();
        for (var repository : repositories.entrySet()) {
            final Map<String, Pull> rows = new LinkedHashMap<>();
            try {
                read(project, repository.getKey(), repository.getValue(), token, forge, rows);
            } catch (RepositoryRefused ex) {
                refused.put(repository.getKey(), ex.of(repository.getKey()));
                continue;
            }
            current.putAll(rows);
        }
        final List<Pull> ended = new ArrayList<>();
        final List<Pull> kept = new ArrayList<>();
        for (Pull old : previous) {
            if (current.containsKey(key(old))) continue;
            if (refused.containsKey(old.repository())) {
                kept.add(old);
                continue;
            }
            final URI repository = repositories.get(old.repository());
            if (repository == null) {
                refused.put(
                        old.repository(),
                        new Refusal(
                                old.repository(),
                                "not-carried",
                                null,
                                null,
                                "the host no longer carries this repository; its reviews are kept until it is carried again"));
                kept.add(old);
                continue;
            }
            final Pull now;
            try {
                now = ended(project, old, repository, token, forge, scanned);
            } catch (RepositoryRefused ex) {
                refused.put(old.repository(), ex.of(old.repository()));
                kept.add(old);
                continue;
            }
            if (now.state().equals("open")) current.put(key(now), now);
            else ended.add(now);
        }
        final List<Refusal> ordered = new ArrayList<>();
        for (String name : repositories.keySet())
            if (refused.containsKey(name)) ordered.add(refused.remove(name));
        // What remains is no longer carried, in the order its rows were watched.
        ordered.addAll(refused.values());
        // Never bounded here: PullRequests pages a large reading, and a watch refuses it.
        return new Round(List.copyOf(current.values()), ended, ordered, kept);
    }

    /**
     * Reads the person's token at the host's forge: the credential that answers what reading its
     * reviews needs, by the instance, the service and function and the holder.
     */
    private String personToken(final HostForgeSettings settings) {
        final org.fuin.porelo.core.credential.CredentialNeed need =
                settings.personNeed("review", "read");
        final NeedCredentials needs = new NeedCredentials(context);
        final org.fuin.porelo.core.credential.Credential found;
        try {
            found = needs.answerKinds(need, java.util.Set.of("token"));
        } catch (org.fuin.porelo.core.credential.NoCredential none) {
            throw new MissingToken(need, null);
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            throw new Refused("credential", String.valueOf(ex.getMessage()));
        }
        final String value;
        try {
            value = needs.value(found, null);
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            throw new Refused("credential", String.valueOf(ex.getMessage()));
        }
        if (value == null || !value.matches("[0-9a-f]{40}"))
            throw new MissingToken(need, found.id());
        return value;
    }

    /** Reads one repository's open list into rows. */
    private void read(
            String project,
            String name,
            URI repository,
            String token,
            HostReviews forge,
            Map<String, Pull> rows) {
        final List<PullRequestRow> listed;
        try {
            listed = forge.rows(repository, token, ReviewFacts.State.OPEN);
        } catch (HostReviews.Refusal ex) {
            throw translated(ex, false);
        }
        for (final PullRequestRow each : listed) {
            final Pull pull = pull(project, name, repository, each, token, forge);
            if (rows.putIfAbsent(key(pull), pull) != null) throw malformed();
        }
    }

    /**
     * Finds a pull request that left the open list among the merged and then the closed ones of its
     * repository, each list read once a round.
     */
    private Pull ended(
            String project,
            Pull old,
            URI repository,
            String token,
            HostReviews forge,
            Map<String, List<PullRequestRow>> scanned) {
        List<PullRequestRow> rows = scanned.get(old.repository());
        if (rows == null) {
            rows = new ArrayList<>();
            try {
                rows.addAll(forge.rows(repository, token, ReviewFacts.State.MERGED));
                rows.addAll(forge.rows(repository, token, ReviewFacts.State.CLOSED));
            } catch (HostReviews.Refusal ex) {
                throw translated(ex, true);
            }
            scanned.put(old.repository(), rows);
        }
        // Found exactly once across both lists: a number listed as merged and as closed is two
        // answers that contradict each other, and neither is taken.
        final List<PullRequestRow> found =
                rows.stream().filter(each -> each.number() == old.number()).toList();
        if (found.size() == 1) {
            return pull(project, old.repository(), repository, found.get(0), token, forge);
        }
        throw translated(new HostReviews.Refusal(HostReviews.Kind.ANSWER), true);
    }

    /**
     * What a refused call is in the reader's words: the token refuses the whole read, any other
     * only the repository asked, whose reason says whether the forge or its answer failed.
     */
    private static RuntimeException translated(HostReviews.Refusal ex, boolean repository) {
        if (ex.getCause() instanceof LendingRefused) {
            return new Refused("forge", String.valueOf(ex.getMessage()));
        }
        return switch (ex.kind()) {
            case TOKEN ->
                    new Refused(
                            "forge-token",
                            "the host forge refuses the person token; renew it with porelo host forge-token");
            case ACCESS ->
                    new RepositoryRefused(
                            "forge-access",
                            "the host forge's repository is not there for this person - its first copy is not made yet or the person is not admitted; an administrator of the host makes it or admits them");
            case FORGE ->
                    new RepositoryRefused(
                            "forge",
                            "the host forge failed or could not be asked through its adapter; ask for reviews again later");
            case ANSWER ->
                    repository
                            ? new RepositoryRefused(
                                    "forge-answer",
                                    "the host forge returned an unusable review answer; repair the forge and ask again")
                            : malformed();
            case ADAPTER -> new RepositoryRefused("forge", String.valueOf(ex.getMessage()));
        };
    }

    private Map<String, URI> repositories(Project project, HostForgeSettings settings) {
        if (!project.name().matches(Project.NAME_PATTERN))
            throw new Refused("not-carried", "the host carries no such project for this person");
        final OrganizationProjects.Placed carried;
        try {
            carried =
                    OrganizationProjects.host(
                            conf.resolveSibling("organization/projects"), project.name());
        } catch (IOException ex) {
            throw new Refused(
                    "not-carried",
                    "the host's record of this project does not read; repair it before reading reviews");
        }
        if (carried == null
                || !project.name().matches(Project.NAME_PATTERN)
                || !carried.project().equals(project.name())) {
            throw new Refused("not-carried", "the host carries no such project for this person");
        }
        final HostCentral.Status status = status(project.name());
        final Map<String, URI> result = new LinkedHashMap<>();
        for (Repository repository : project.allRepositories()) {
            final boolean own = repository.name().equals(project.name());
            if (!(own ? status.permitsCarrying() : status.permitsRepository(repository.name())))
                continue;
            // The record's list is a second bound; the project's own goes with the project.
            if (!own
                    && !carried.repositories().isEmpty()
                    && !carried.repositories().contains(repository.name())) continue;
            final String central =
                    repository.name().equals(project.name())
                            ? project.upstream()
                            : repository.central();
            final String copy = OrganizationProjects.copyOf(project.name(), central);
            if (copy == null) continue;
            result.put(repository.name(), api(settings, copy));
        }
        return result;
    }

    private static URI api(HostForgeSettings settings, String copy) {
        return HostReviews.address(settings.port(), copy);
    }

    private HostCentral.Status status(String project) {
        // The host's published carry state, the same checked file the window reads: a repository
        // it does not show as carried here has no copy on the forge to ask.
        final HostCentral.Status status =
                new HostCentral(conf.resolveSibling("organization/central"), attributes)
                        .status(project);
        if ("cannot-say".equals(status.state()))
            throw new Refused(
                    "not-carried",
                    "the host's carry state of this project does not read; ask for reviews again once the host's follow has published it");
        if (!status.permitsCarrying())
            throw new Refused(
                    "not-carried",
                    "this host does not carry the project now ("
                            + status.state()
                            + (status.why() == null || status.why().isBlank()
                                    ? ""
                                    : ": " + status.why())
                            + ")");
        return status;
    }

    private Pull pull(
            String project,
            String repository,
            URI source,
            PullRequestRow row,
            String token,
            HostReviews forge) {
        final String[] makers =
                reviewMakers(project, repository, source, row.number(), row.head(), token, forge);
        final List<String> trailers =
                trailers(java.util.Arrays.stream(makers).skip(3).toList()).stream()
                        .map(line -> shown(line, token))
                        .toList();
        return new Pull(
                repository,
                row.number(),
                shown(row.title(), token),
                row.head(),
                shown(makers[1], token),
                shown(makers[2], token),
                trailers,
                row.state().wire());
    }

    /** The most trailers a row carries. */
    private static final int MOST_TRAILERS = 50;

    /**
     * The trailers that name a helper or say how the work's gate stood, at most {@link
     * #MOST_TRAILERS}, in their order. Those of the gate are never crowded out by the others.
     */
    static List<String> trailers(final List<String> lines) {
        final List<String> named =
                lines.stream()
                        .filter(
                                line ->
                                        line.matches(
                                                "(?i)(Assisted-by|Co-Authored-By|Porelo-Gate):.*"))
                        .toList();
        final long gate = named.stream().filter(HostPullRequestReader::ofGate).count();
        long others = Math.max(0, MOST_TRAILERS - gate);
        final List<String> kept = new java.util.ArrayList<>();
        for (final String line : named) {
            if (kept.size() < MOST_TRAILERS && (ofGate(line) || others-- > 0)) {
                kept.add(line);
            }
        }
        return List.copyOf(kept);
    }

    private static boolean ofGate(final String line) {
        return line.regionMatches(true, 0, "Porelo-Gate:", 0, "Porelo-Gate:".length());
    }

    private String[] reviewMakers(
            String project,
            String repository,
            URI source,
            long number,
            String commit,
            String token,
            HostReviews forge) {
        final LimitFactors limits = context.limits();
        try {
            return makers(GateSupport.mirror(context, project, repository), commit, limits);
        } catch (Refused ex) {
            // The gate alone writes its mirror. Review reads keep missing heads in their own store.
        } catch (HostReviewHeads.OutOfMemory ex) {
            throw new Refused("makers", String.valueOf(ex.getMessage()));
        }
        final Path store =
                context.paths()
                        .xdg()
                        .state()
                        .resolve("reviews")
                        .resolve(project)
                        .resolve(repository + ".git");
        try {
            return FileLocks.holdingWithin(
                            store.resolveSibling(repository + ".lock"),
                            fetchWait(limits),
                            limits,
                            () -> {
                                try {
                                    return makers(store, commit, limits);
                                } catch (Refused absent) {
                                    // Not fetched yet: a head kept from an earlier round is read
                                    // again, never fetched again.
                                }
                                HostReviewHeads.fetch(
                                        store,
                                        source,
                                        forge.headRef(number),
                                        commit,
                                        forge.forGit(token),
                                        limits,
                                        lending);
                                return makers(store, commit, limits);
                            })
                    .orElseThrow(HostPullRequestReader::noMakers);
        } catch (HostReviews.Refusal ex) {
            throw translated(ex, true);
        } catch (LendingRefused ex) {
            throw new Refused("forge", String.valueOf(ex.getMessage()));
        } catch (HostReviewHeads.OutOfMemory ex) {
            throw new Refused("makers", String.valueOf(ex.getMessage()));
        } catch (IOException ex) {
            throw noMakers();
        }
    }

    /**
     * Returns how long reading a commit's makers from a mirror may take.
     *
     * @param limits The factors.
     * @return Ten seconds under {@code machines}: a local {@code git log}, as {@code MirrorTree}'s.
     */
    static Duration makersBound(final LimitFactors limits) {
        return limits.machines(Duration.ofSeconds(10));
    }

    /**
     * Returns how long a read waits for the review store another read holds.
     *
     * @param limits The factors.
     * @return 75 seconds under {@code machines}: long enough to wait out another read's fetch of
     *     three git commands and its makers read, which all follow {@code machines}.
     */
    static Duration fetchWait(final LimitFactors limits) {
        return limits.machines(Duration.ofSeconds(75));
    }

    private static String[] makers(Path mirror, String commit, LimitFactors limits)
            throws HostReviewHeads.OutOfMemory {
        final Process process;
        try {
            final ProcessBuilder builder =
                    new ProcessBuilder(
                            BoundedPrograms.held(
                                    List.of(
                                            "git",
                                            "--no-pager",
                                            "--no-replace-objects",
                                            "--git-dir=" + mirror,
                                            "-c",
                                            "log.showSignature=false",
                                            "log",
                                            "-1",
                                            "--no-walk",
                                            "--no-notes",
                                            "--no-show-signature",
                                            "--format=%H%n%an <%ae>%n%cn <%ce>%n%(trailers:only,unfold)",
                                            commit,
                                            "--")));
            builder.environment().clear();
            builder.environment()
                    .putAll(
                            Map.of(
                                    "PATH",
                                    System.getenv().getOrDefault("PATH", "/usr/bin:/bin"),
                                    "LC_ALL",
                                    "C",
                                    "GIT_CONFIG_GLOBAL",
                                    "/dev/null",
                                    "GIT_CONFIG_NOSYSTEM",
                                    "1",
                                    "GIT_CONFIG_COUNT",
                                    "0",
                                    "GIT_NO_REPLACE_OBJECTS",
                                    "1"));
            process = builder.start();
            process.getOutputStream().close();
        } catch (IOException ex) {
            throw noMakers();
        }
        final BoundedPrograms.Said said = BoundedPrograms.reading(process);
        // Reading and waiting share a deadline: neither a full pipe nor a stuck git may hold the
        // daemon.
        try (var readers = Executors.newVirtualThreadPerTaskExecutor()) {
            final Duration bound = makersBound(limits);
            final long deadline = System.nanoTime() + bound.toNanos();
            try {
                final var read =
                        readers.submit(() -> process.getInputStream().readNBytes(64 * 1024 + 1));
                final byte[] bytes = read.get(bound.toNanos(), TimeUnit.NANOSECONDS);
                if (bytes.length > 64 * 1024
                        || !process.waitFor(
                                Math.max(1, deadline - System.nanoTime()), TimeUnit.NANOSECONDS))
                    throw noMakers();
                if (process.exitValue() != 0) {
                    if (said.outOfMemory()) {
                        throw new HostReviewHeads.OutOfMemory("reads the review's makers");
                    }
                    throw noMakers();
                }
                final String[] lines = new String(bytes, StandardCharsets.UTF_8).split("\n", -1);
                if (lines.length < 3 || !lines[0].equals(commit)) throw noMakers();
                return lines;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw noMakers();
            } catch (ExecutionException | TimeoutException ex) {
                throw noMakers();
            } finally {
                process.destroyForcibly();
                try {
                    process.getInputStream().close();
                } catch (IOException ex) {
                    /* The process is already stopped. */
                }
            }
        }
    }

    private static String shown(String value, String token) {
        final String safe =
                value.replace(token, "<token>")
                        .replaceAll("[\\p{Cntrl}\\p{Cf}\\p{Zl}\\p{Zp}]", " ");
        return safe.codePointCount(0, safe.length()) <= 1000
                ? safe
                : safe.substring(0, safe.offsetByCodePoints(0, 1000));
    }

    private static String key(Pull pull) {
        return pull.repository() + ":" + pull.number();
    }

    private static Refused malformed() {
        return new Refused(
                "forge-answer",
                "the host forge returned an unusable review answer; repair the forge and ask again");
    }

    private static Refused noMakers() {
        return new Refused(
                "makers",
                "the mirror or bounded host forge fetch could not supply makers for the exact review head; check the forge and ask again");
    }
}
