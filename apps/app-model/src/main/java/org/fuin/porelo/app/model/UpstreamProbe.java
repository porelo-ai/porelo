package org.fuin.porelo.app.model;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.fuin.porelo.app.account.CredentialReadiness;
import org.fuin.porelo.app.account.CredentialWords;
import org.fuin.porelo.app.account.GitCredentialNames;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.UnattendedGit;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.process.CalledOff;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.FirstAnswer;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.gate.GitCredentials;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/**
 * Reads an upstream the way the gate's clone will read it, and says why it cannot.
 *
 * <p><strong>Asked before anything is created.</strong> A key the forge refused surfaced from the
 * gate's {@code git clone --bare} as "no git gate for this task" with git's own words, after the
 * task had been half made, and the start then offered a shell that had an empty workspace and fixed
 * nothing about the key (found on 2026-10-13). So the start asks first - through the very lease the
 * clone takes, in the process that will clone, so the answer is the clone's - and names the cause
 * with what fixes it.
 */
public final class UpstreamProbe {

    /** What a path may not carry into words: a control, format or line character. */
    private static final java.util.regex.Pattern HIDDEN =
            java.util.regex.Pattern.compile("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}]");

    private UpstreamProbe() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** Why an upstream could not be read. */
    public enum Cause {

        /** ssh has never met the host on that port. {@code trust-host} answers it. */
        UNKNOWN_HOST_KEY,

        /** The host refused what was offered: no key it accepts, or a token it does not. */
        KEY_REFUSED,

        /** The host answered and has no such repository, or none this credential may read. */
        NOT_FOUND,

        /** Nothing answered: no route, no such name, a timeout. */
        UNREACHABLE,

        /** Anything else; untrusted tool output is not safe to display. */
        UNREADABLE
    }

    /**
     * Why an upstream could not be read, and what fixes it.
     *
     * @param cause The cause.
     * @param detail Prose for a person: what was tried and what happened.
     * @param fix What to type, or "" when nothing on this machine helps.
     */
    public record Answer(Cause cause, String detail, String fix) {}

    /**
     * What a start would find when it reads a repository's upstream.
     *
     * @param answer Why it cannot be read.
     * @param refuses Whether the start must stop: there is no mirror yet, and the clone needs the
     *     upstream. With a mirror the start goes on from what it holds, as its refresh already
     *     allows, and this is a warning.
     * @param silentFor How long the host was waited for without an answer, so that a start does not
     *     wait for it again; {@code null} for every other cause.
     */
    public record Finding(Answer answer, boolean refuses, java.time.@Nullable Duration silentFor) {}

    /** What a read that failed says, and how long a silent host was waited for. */
    private record Unreadable(Answer answer, java.time.@Nullable Duration silentFor) {}

    /**
     * Reads the upstream a gated start of one repository would clone or refresh from, and asks it
     * anew.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param upstream The address the gate will use: {@code --upstream} when given, else the
     *     repository's own.
     * @return What is in the way, or {@code null} when it was read or there is nothing to ask - no
     *     upstream, as in an {@code offline} project. A local path is read on this machine's disk.
     */
    public static @Nullable Finding forStart(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final @Nullable String upstream) {
        return forStart(
                context,
                project,
                repository,
                upstream,
                GateSupport.credentials(context, project.name(), repository.name()),
                null);
    }

    /**
     * As the other, through a lending the caller watches.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @param upstream The address, as in the other.
     * @param lending What lends the credential, the gate's own for a start.
     * @param directory Where git runs, or {@code null} for where this process stands.
     * @return What is in the way, or {@code null}.
     */
    public static @Nullable Finding forStart(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final @Nullable String upstream,
            final GitCredentials lending,
            final @Nullable Path directory) {
        final String address =
                upstream != null && !upstream.isBlank() ? upstream : repository.upstream();
        if (address == null || address.isBlank()) {
            return null;
        }
        final Unreadable found;
        if (remote(address)) {
            found = probe(context, lending, address, directory);
        } else {
            final Answer answer = local(address);
            found = answer == null ? null : new Unreadable(answer, null);
        }
        // An offline project names no upstream, and takes no --upstream: it never gets here.
        return found == null
                ? null
                : new Finding(
                        found.answer(), !mirrored(context, project, repository), found.silentFor());
    }

    /**
     * Reads a local upstream as this account can: there, and readable, or why not.
     *
     * @param address A path, or a {@code file://} address.
     * @return Why it cannot be read, or {@code null} when it can or its place cannot be told here.
     */
    static @Nullable Answer local(final String address) {
        final String said = address.strip();
        final Path path;
        try {
            path = said.startsWith("file://") ? Path.of(java.net.URI.create(said)) : Path.of(said);
        } catch (final IllegalArgumentException | java.nio.file.FileSystemNotFoundException ex) {
            return null;
        }
        if (!path.isAbsolute()) {
            return null;
        }
        if (Files.exists(path)) {
            return readsAsGitDoes(path) ? null : unreadable(path);
        }
        for (Path parent = path.getParent(); parent != null; parent = parent.getParent()) {
            if (Files.exists(parent)) {
                // What lies in a directory this account cannot enter is unreadable, not missing.
                return Files.isExecutable(parent)
                        ? new Answer(
                                Cause.NOT_FOUND,
                                shown(path)
                                        + " does not exist on this machine: add the repository"
                                        + " again from where it is now",
                                "")
                        : unreadable(path);
            }
        }
        return null;
    }

    /**
     * Tells whether this account can read what git's clone reads of a local upstream: the place
     * itself, and for a bare repository its {@code objects}, for a working tree its {@code .git}
     * and {@code .git/objects}, each directory readable and searchable.
     *
     * @param path The upstream, there.
     * @return {@code false} when git would fail on its permissions.
     */
    private static boolean readsAsGitDoes(final Path path) {
        if (!Files.isDirectory(path)) {
            return Files.isReadable(path);
        }
        if (!enterable(path)) {
            return false;
        }
        final Path dotGit = path.resolve(".git");
        if (Files.exists(dotGit, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            if (!Files.isDirectory(dotGit)) {
                // A worktree's or a submodule's link file: what it names is git's to read.
                return Files.isReadable(dotGit);
            }
            return enterable(dotGit) && enterable(dotGit.resolve("objects"));
        }
        final Path objects = path.resolve("objects");
        return !Files.exists(objects) || enterable(objects);
    }

    private static boolean enterable(final Path directory) {
        return Files.isReadable(directory) && Files.isExecutable(directory);
    }

    /** A path as words may show it: a project.yml names it, and the words reach a terminal. */
    private static String shown(final Path path) {
        return HIDDEN.matcher(path.toString()).replaceAll("?");
    }

    private static Answer unreadable(final Path path) {
        return new Answer(
                Cause.UNREADABLE,
                shown(path)
                        + " cannot be read by this account: give it read access, or add a copy it"
                        + " can read",
                "");
    }

    /**
     * Tells whether a repository's mirror is there, so a start can go on from it whatever the
     * upstream says.
     *
     * @param context The machine.
     * @param project The project.
     * @param repository The repository.
     * @return {@code true} when the mirror holds objects.
     */
    public static boolean mirrored(
            final PoreloContext context, final Project project, final Repository repository) {
        return Files.isDirectory(
                GateSupport.mirror(context, project, repository).resolve("objects"));
    }

    /**
     * Reads an upstream through a lending, as the gate does.
     *
     * @param context The machine.
     * @param lending What lends the credential - the gate's own for a start.
     * @param url The upstream.
     * @return Why it cannot be read, or {@code null} when it was read.
     */
    public static @Nullable Answer probe(
            final PoreloContext context, final GitCredentials lending, final String url) {
        final Unreadable found = probe(context, lending, url, null);
        return found == null ? null : found.answer();
    }

    private static @Nullable Unreadable probe(
            final PoreloContext context,
            final GitCredentials lending,
            final String url,
            final @Nullable Path directory) {
        final CommandResult asked;
        try (GitCredentials.Lease lease = lending.forUrl(url)) {
            final List<String> command = new ArrayList<>(List.of("git"));
            command.addAll(lease.arguments());
            command.addAll(List.of("ls-remote", "--heads", "--end-of-options", url));
            final Command listing =
                    Command.of(command)
                            .withEnvironment(bounded(lease.environment(), context.limits()))
                            .withLimitInstead(FirstAnswer.limit(context.limits()));
            asked =
                    UnattendedGit.runner(context)
                            .run(directory == null ? listing : listing.in(directory));
        } catch (final org.fuin.porelo.core.net.GitTrustRefused ex) {
            return new Unreadable(trust(context, url, ex.reason()), null);
        } catch (final RuntimeException ex) {
            CalledOff.passOn(ex);
            final java.time.Duration limit =
                    ex instanceof org.fuin.porelo.core.process.CommandException git
                            ? git.limit()
                            : null;
            if (limit != null) {
                return new Unreadable(
                        new Answer(
                                Cause.UNREACHABLE,
                                HostKeys.nameOf(url)
                                        + " did not answer within "
                                        + limit.toSeconds()
                                        + " s",
                                ""),
                        limit);
            }
            return new Unreadable(
                    new Answer(
                            Cause.UNREADABLE,
                            "the upstream check for "
                                    + url
                                    + " could not finish"
                                    + unfinished(ex)
                                    + ". Check the credential declaration and its source before"
                                    + " retrying.",
                            "porelo credentials list"),
                    null);
        }
        if (asked.successful()) {
            return null;
        }
        return new Unreadable(
                answer(context, url, asked.standardError() + "\n" + asked.standardOutput()), null);
    }

    /** Branches that were not read, with why and what fixes it. */
    public static final class Unread extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final transient Answer answer;

        private final boolean unmet;

        Unread(final Answer answer, final boolean unmet) {
            super(answer.detail());
            this.answer = answer;
            this.unmet = unmet;
        }

        /**
         * Returns why they were not read.
         *
         * @return The cause, the words and the fix.
         */
        public Answer answer() {
            return answer;
        }

        /**
         * Tells whether this machine never met the host, so its key can be confirmed; a key that
         * changed is none to confirm.
         *
         * @return Whether it never did.
         */
        public boolean unmet() {
            return unmet;
        }
    }

    /**
     * Reads the branches of a repository at its address, as the gate reaches it.
     *
     * @param context The machine.
     * @param lending What lends the credential for the address.
     * @param url The address.
     * @param places The listings that may run at once; one more waits for a place within its time.
     * @return The branches and the one {@code HEAD} names.
     * @throws org.fuin.porelo.gate.SourceInputs.NotAllowed When the address is none git is told.
     * @throws Unread When they cannot be read, or are more than are shown.
     */
    public static org.fuin.porelo.gate.RemoteBranches.Answer branches(
            final PoreloContext context,
            final GitCredentials lending,
            final String url,
            final java.util.concurrent.Semaphore places) {
        return branches(context, lending, url, places, FirstAnswer.limit(context.limits()));
    }

    /** The wait for a place counts against the listing's time, so a caller waits no longer. */
    static org.fuin.porelo.gate.RemoteBranches.Answer branches(
            final PoreloContext context,
            final GitCredentials lending,
            final String url,
            final java.util.concurrent.Semaphore places,
            final java.time.Duration limit) {
        final long begun = System.nanoTime();
        boolean placed = false;
        try {
            placed = places.tryAcquire(limit.toNanos(), java.util.concurrent.TimeUnit.NANOSECONDS);
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
        }
        if (!placed) {
            throw new Unread(
                    new Answer(
                            Cause.UNREADABLE,
                            "other listings of branches are still running; ask again in a moment",
                            ""),
                    false);
        }
        try {
            final java.time.Duration left = limit.minusNanos(System.nanoTime() - begun);
            return listed(
                    context,
                    lending,
                    url,
                    left.toMillis() > 0 ? left : java.time.Duration.ofMillis(1));
        } finally {
            places.release();
        }
    }

    private static org.fuin.porelo.gate.RemoteBranches.Answer listed(
            final PoreloContext context,
            final GitCredentials lending,
            final String url,
            final java.time.Duration limit) {
        final org.fuin.porelo.gate.RemoteBranches.Answer asked;
        try {
            asked =
                    org.fuin.porelo.gate.RemoteBranches.read(
                            context.runner(),
                            lending,
                            url,
                            lent -> bounded(lent, context.limits()),
                            limit);
        } catch (final org.fuin.porelo.gate.SourceInputs.NotAllowed ex) {
            throw ex;
        } catch (final org.fuin.porelo.gate.RemoteBranches.NotShown ex) {
            throw new Unread(
                    new Answer(Cause.UNREADABLE, String.valueOf(ex.getMessage()), ""), false);
        } catch (final org.fuin.porelo.core.net.GitTrustRefused ex) {
            throw new Unread(trust(context, url, ex.reason()), false);
        } catch (final org.fuin.porelo.core.process.CommandException ex) {
            throw new Unread(
                    ex.timedOut()
                            ? new Answer(
                                    Cause.UNREACHABLE,
                                    HostKeys.nameOf(url) + " did not answer in time",
                                    "")
                            : new Answer(Cause.UNREADABLE, "git could not be run to the end", ""),
                    false);
        } catch (final RuntimeException ex) {
            throw new Unread(
                    new Answer(
                            Cause.UNREADABLE,
                            "the branches of "
                                    + url
                                    + " could not be read"
                                    + unfinished(ex)
                                    + ". Check the credential declaration and its source before"
                                    + " retrying.",
                            "porelo credentials list"),
                    false);
        }
        if (asked.result().successful()) {
            return asked;
        }
        final String said = asked.result().standardError();
        final Answer answer = answer(context, url, said);
        throw new Unread(
                answer, answer.cause() == Cause.UNKNOWN_HOST_KEY && !HostKeys.changed(said));
    }

    /**
     * What an upstream says of two of its branches.
     *
     * @param main The branch its {@code HEAD} names.
     * @param beside The full commit of the branch asked for with it, or {@code null} without one.
     */
    public record Heads(String main, @org.jspecify.annotations.Nullable String beside) {}

    /**
     * Asks an upstream for its default branch, and where another one stands.
     *
     * @param context The machine.
     * @param lending What lends the credential for the address.
     * @param url The address.
     * @param beside The other branch.
     * @return Both, or empty when they cannot be read or {@code HEAD} names no branch.
     */
    public static java.util.Optional<Heads> heads(
            final PoreloContext context,
            final GitCredentials lending,
            final String url,
            final String beside) {
        try {
            final org.fuin.porelo.gate.SourceRemote.Branches read =
                    new org.fuin.porelo.gate.SourceRemote(
                                    UnattendedGit.runner(context),
                                    lending,
                                    lent -> bounded(lent, context.limits()),
                                    FirstAnswer.limit(context.limits()))
                            .branches(url, List.of(beside));
            final String main = read.defaultBranch();
            return main == null
                    ? java.util.Optional.empty()
                    : java.util.Optional.of(new Heads(main, read.commits().get(beside)));
        } catch (final RuntimeException ex) {
            CalledOff.passOn(ex);
            return java.util.Optional.empty();
        }
    }

    /**
     * Says which part of the account's TLS trust could not be set up, in fixed words and with the
     * file this account owns for that part, recomputed here: a lending can throw the refusal too,
     * so nothing it carries but its reason is shown.
     */
    private static Answer trust(
            final PoreloContext context,
            final String url,
            final org.fuin.porelo.core.net.GitTrustRefused.Reason reason) {
        final org.fuin.porelo.core.config.XdgPaths xdg = context.paths().xdg();
        final String what =
                switch (reason) {
                    case NO_SYSTEM_BUNDLE ->
                            "no system CA bundle; looked for "
                                    + String.join(
                                            ", ",
                                            org.fuin.porelo.core.net.GitCertificates.SYSTEM_BUNDLES
                                                    .stream()
                                                    .map(UpstreamProbe::shown)
                                                    .toList())
                                    + ". Install the distribution's CA certificates package";
                    case SYSTEM_BUNDLE_UNREADABLE ->
                            "the system CA bundle cannot be read as certificates: "
                                    + org.fuin.porelo.core.net.GitCertificates.SYSTEM_BUNDLES
                                            .stream()
                                            .filter(Files::isRegularFile)
                                            .findFirst()
                                            .map(UpstreamProbe::shown)
                                            .orElse("none is there now")
                                    + ". Reinstall the distribution's CA certificates package";
                    case ACCOUNT_CERTIFICATES_UNREADABLE ->
                            "the certificates this account adds, in "
                                    + shown(org.fuin.porelo.core.net.TrustedCertificates.file(xdg))
                                    + ", cannot be read as certificates. Put the authority's"
                                    + " PEM certificate there, or remove the file";
                    case BUNDLE_NOT_WRITTEN ->
                            "the CA bundle for git, "
                                    + shown(xdg.gitCaCertificates())
                                    + ", cannot be made. Check that this account can write its"
                                    + " state directory";
                };
        return new Answer(
                Cause.UNREADABLE,
                "the upstream check for " + url + " could not set up TLS trust: " + what + ".",
                "");
    }

    /**
     * Says what stopped the check, without any text a lease or a tool wrote: a credential refusal
     * is named by its outcome, which is a fixed word and holds no secret, and anything else by the
     * kind of failure alone.
     */
    private static String unfinished(final RuntimeException ex) {
        return ex instanceof org.fuin.porelo.core.credential.CredentialRefusal refusal
                ? " (" + refusal.outcome() + ")"
                : " (" + ex.getClass().getSimpleName() + ")";
    }

    /** By how many seconds ssh and git wait longer than the program they run in may. */
    private static final long LATER = 5;

    /**
     * Never a prompt, and never a wait without end: a start has no terminal for ssh to ask on, and
     * a host that does not answer must cost seconds. Nor does ssh or http give up before a host's
     * first answer may still come.
     */
    static Map<String, String> bounded(final Map<String, String> lent, final LimitFactors limits) {
        // Later than the limit the program itself is ended at, so that this end always comes first
        // and says that the host did not answer; ssh's and git's own would leave it to be asked
        // again.
        final long seconds = Math.ceilDiv(FirstAnswer.limit(limits).toMillis(), 1000) + LATER;
        final Map<String, String> environment = new LinkedHashMap<>(lent);
        final String ssh = environment.getOrDefault("GIT_SSH_COMMAND", "ssh");
        environment.put(
                "GIT_SSH_COMMAND",
                ssh.replaceFirst(
                        "^ssh(\\s|$)", "ssh -o BatchMode=yes -o ConnectTimeout=" + seconds + "$1"));
        environment.put("GIT_TERMINAL_PROMPT", "0");
        environment.put("GIT_HTTP_LOW_SPEED_LIMIT", "1");
        environment.put("GIT_HTTP_LOW_SPEED_TIME", String.valueOf(seconds));
        return environment;
    }

    /**
     * Sorts what git and ssh said into a cause, and says what fixes it.
     *
     * @param context The machine, for the declaration that was used.
     * @param url The upstream.
     * @param said What git and ssh wrote.
     * @return The answer.
     */
    public static Answer answer(final PoreloContext context, final String url, final String said) {
        final String host = HostKeys.nameOf(url);
        if (HostKeys.refusedTheHost(said)) {
            return HostKeys.changed(said)
                    ? new Answer(
                            Cause.UNKNOWN_HOST_KEY,
                            host
                                    + " answered with a different key from the one this"
                                    + " machine remembers - nothing was read; find out why before trusting it again",
                            "")
                    : new Answer(
                            Cause.UNKNOWN_HOST_KEY,
                            "this machine has never met " + host,
                            "porelo credentials trust-host " + host);
        }
        final String lower = said.toLowerCase(Locale.ROOT);
        if (lower.contains("repository not found")
                || lower.contains("does not appear to be a git repository")
                || lower.contains("could not be found")
                || lower.contains("does not exist")
                || lower.contains("error: 404")
                || lower.contains(" 404 ")) {
            return new Answer(
                    Cause.NOT_FOUND,
                    host
                            + " has no repository at "
                            + url
                            + ", or none the credential that was offered may read",
                    "");
        }
        if (denied(lower)) {
            return refused(context, url, host);
        }
        if (silent(lower)) {
            return new Answer(
                    Cause.UNREACHABLE,
                    host
                            + " could not be reached from here. Check the host address, DNS and network connection before retrying; changing a credential cannot repair the connection.",
                    "");
        }
        return new Answer(
                Cause.UNREADABLE,
                url
                        + " could not be read. Check the repository address and ask its owner whether your account has access; no specific cause could be established.",
                "porelo credentials list");
    }

    private static boolean denied(final String lower) {
        return lower.contains("permission denied")
                || lower.contains("authentication failed")
                || lower.contains("could not read username")
                || lower.contains("could not read password")
                || lower.contains("error: 401")
                || lower.contains("error: 403")
                || lower.contains(" 401 ")
                || lower.contains(" 403 ");
    }

    private static boolean silent(final String lower) {
        return lower.contains("could not resolve")
                || lower.contains("timed out")
                || lower.contains("no route to host")
                || lower.contains("connection refused")
                || lower.contains("network is unreachable")
                || lower.contains("failed to connect")
                || lower.contains("operation too slow");
    }

    /**
     * Tells whether git failed because the host did not answer, rather than refused.
     *
     * @param failure What a gate threw.
     * @return Whether it did; {@code false} for every failure that is not git's.
     */
    public static boolean unanswered(final Throwable failure) {
        for (Throwable each = failure; each != null; each = each.getCause()) {
            if (each instanceof org.fuin.porelo.core.process.CommandException git) {
                final String said = git.standardError();
                final String lower = said.toLowerCase(Locale.ROOT);
                return git.timedOut()
                        || !HostKeys.refusedTheHost(said) && !denied(lower) && silent(lower);
            }
        }
        return false;
    }

    private static Answer refused(
            final PoreloContext context, final String url, final String host) {
        final CredentialReadiness.Check check = CredentialCheck.git(context, url);
        final org.fuin.porelo.core.credential.Credential used = check.credential();
        final boolean overSsh = GitCredentialNames.kindOf(url) == GitCredentialNames.Kind.KEY;
        // Said for every case: the daemon may know no ssh agent, so what works at a terminal may
        // not work through it.
        final String daemon =
                overSsh
                        ? " Through the daemon a key works that is in the vault or has no passphrase, and"
                                + " one your ssh agent serves only where your systemd user"
                                + " environment names that agent in SSH_AUTH_SOCK."
                        : "";
        if (check.outcome() == CredentialReadiness.Outcome.VAULT_LOCKED) {
            return new Answer(
                    Cause.KEY_REFUSED,
                    host + " refused this machine: " + check.detail(),
                    check.storeCommand());
        }
        if (used != null && check.outcome() != CredentialReadiness.Outcome.READY) {
            return new Answer(
                    Cause.KEY_REFUSED,
                    host + " refused this machine: " + check.detail(),
                    check.storeCommand().isEmpty()
                            ? "porelo credentials list"
                            : check.storeCommand());
        }
        if (used == null) {
            final String offered =
                    overSsh
                            ? "nothing is stored for it, so ssh offered only its default key files and, at a terminal, your"
                                    + " ssh agent"
                            : GitCredentialNames.impliesNoToken(url)
                                    ? "no token was offered, since "
                                            + CredentialWords.NO_IMPLIED_TOKEN
                                    : "nothing is stored for it, so no token was offered";
            return new Answer(
                    Cause.KEY_REFUSED,
                    host + " refused this machine: " + offered + "." + daemon,
                    check.storeCommand().isEmpty()
                            ? GitCredentialNames.storeCommandFor(url)
                            : check.storeCommand());
        }
        final String which =
                used.source() == org.fuin.porelo.core.credential.Credential.Source.VAULT
                        ? "the vault's '" + used.id() + "'"
                        : used.valueAt();
        return new Answer(
                Cause.KEY_REFUSED,
                host
                        + " refused "
                        + which
                        + ", which is what is declared for "
                        + url
                        + (overSsh
                                ? ". Add its public half to your account there, or replace the key at its declared source."
                                : ". The token or sign-in may be expired, revoked or missing access to this repository. Check its rights with the repository owner, or replace it at its declared source.")
                        + daemon,
                CredentialWords.storeCommandFor(used).isEmpty()
                        ? "porelo credentials list"
                        : CredentialWords.storeCommandFor(used));
    }

    /**
     * Tells whether git reaches an address over the network, rather than on this machine's disk.
     *
     * @param address The upstream.
     * @return {@code true} for a URL with a scheme other than {@code file} and for {@code
     *     [user@]host:path}.
     */
    public static boolean remote(final String address) {
        final String said = address.strip();
        if (said.contains("://")) {
            return !said.startsWith("file://");
        }
        return HostKeys.Address.ofUpstream(said) != null;
    }
}
