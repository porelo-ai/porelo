package org.fuin.porelo.app.task;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.certify.KeyRelease;
import org.fuin.porelo.app.certify.RemoteStart;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshCertificate;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.Directories;
import org.jspecify.annotations.Nullable;

/**
 * Task keys the person certified ahead, kept per project and purpose, each valid only until an end
 * the person chose.
 *
 * <p>The keys are made on this machine, each bound to a task name Porelo chooses ({@code ahead-<8
 * hex>}) and to the principal {@code task:<project>:<name>}. A private half lies in the person's
 * vault, so a locked vault makes and certifies nothing; what is public - the key, its end and its
 * certificate - lies beside the vault, so that what is left can be read with the vault locked.
 * Certifying starts nothing, and no task reaches a stock: the methods that serve it are never
 * offered to a task's endpoint or to an MCP client.
 *
 * <p>The purpose is the caller's opaque text; {@link #purposeRefusal} is the one place that judges
 * it, for every method here.
 */
public final class KeyStock {

    /** The most characters a purpose may have. */
    public static final int PURPOSE_MOST = KeyRelease.PURPOSE_MOST;

    /** The most keys one call asks a stock to hold. */
    public static final int COUNT_MOST = 1000;

    /** The vault entries of a stock's keys lie in the task namespace, which no listing shows. */
    private static final String VAULT_OWNER = "stock-";

    private static final String VAULT_SEED = "/signing-key";

    private static final SecureRandom RANDOM = new SecureRandom();

    /**
     * A key a stock wants a certificate for.
     *
     * @param name The task name Porelo chose, {@code ahead-<8 hex>}.
     * @param principal Its principal, {@code task:<project>:<name>}.
     * @param key Its public key, {@code ssh-ed25519 AAAA...}.
     * @param keyId The key id its certificate carries: the one a task's certificate carries
     *     anywhere, {@code porelo task <name> by <login>}, so a host takes it as one certified at a
     *     start.
     */
    public record Wanted(String name, String principal, String key, String keyId) {}

    /**
     * A key lacking a certificate, with the end its certificate may have.
     *
     * @param wanted The key.
     * @param until The end its certificate may have at the latest.
     */
    public record Pending(Wanted wanted, Instant until) {}

    /**
     * A certified key a start drew from a stock: the task's key and its certificate, by the name
     * that names the task.
     *
     * @param name The task name, {@code ahead-<8 hex>}.
     * @param principal The principal its certificate names, {@code task:<project>:<name>}.
     * @param key Its public key, {@code ssh-ed25519 AAAA...}.
     * @param until The end the person chose for it.
     * @param made When the stock made it, which orders the stock.
     * @param certificate Its certificate line.
     * @param seed Its private half as the vault holds it, never shown.
     */
    public record Drawn(
            String name,
            String principal,
            String key,
            Instant until,
            Instant made,
            String certificate,
            String seed) {

        @Override
        public String toString() {
            return "Drawn[" + principal + "]";
        }
    }

    /**
     * A certified key left in a stock.
     *
     * @param name The task name it will give.
     * @param until The end of its certificate.
     * @param cover What its certificate releases it for.
     */
    public record Left(String name, Instant until, Cover cover) {}

    /**
     * What a start needs a key's release to name: the repository it is settled on, compared exactly
     * by its key in the project file, or the whole project for a start that reads every repository.
     *
     * @param repository The repository's key, or {@code null} for the whole project.
     */
    public record Need(@Nullable String repository) {

        /** A start that reads every repository of its project. */
        public static final Need WHOLE_PROJECT = new Need(null);

        /**
         * A start settled on one repository.
         *
         * @param repository The repository's key.
         * @return The need.
         */
        public static Need of(final String repository) {
            return new Need(repository);
        }
    }

    /**
     * What a stock key's certificate releases it for, read from the certificate whose signature its
     * reader checked, never from a record beside it.
     */
    public sealed interface Cover {

        /**
         * Whether a key may start what a start needs, the one place that decides it: a start that
         * reads every repository needs the whole project, every other start its repository in the
         * list, and the whole project never lets a start work on a repository outside it. A key
         * certified before releases covers every start until it ends; one whose certificate or
         * release does not read covers none.
         *
         * @param need What the start needs.
         * @return Whether this key covers it.
         */
        default boolean covers(final Need need) {
            return switch (this) {
                case Unreleased unreleased -> true;
                case Unreadable unreadable -> false;
                case Released released -> {
                    final String repository = need.repository();
                    yield repository == null
                            ? released.release().projectReads()
                            : released.release().repositories().contains(repository);
                }
            };
        }

        /**
         * Whether a key may start everything a release asked for allows: each of its repositories,
         * and the whole project when it reads that. The words for the work are not compared.
         *
         * @param asked The release asked for.
         * @return Whether this key covers it.
         */
        default boolean covers(final KeyRelease asked) {
            if (asked.projectReads() && !covers(Need.WHOLE_PROJECT)) {
                return false;
            }
            return asked.repositories().stream().allMatch(each -> covers(Need.of(each)));
        }

        /** A key certified before releases were signed in: it covers every start until it ends. */
        record Unreleased() implements Cover {}

        /**
         * A key whose certificate carries a release for the stock's purpose.
         *
         * @param release The release.
         */
        record Released(KeyRelease release) implements Cover {}

        /**
         * A key whose certificate does not read, or whose release does not read or is for another
         * purpose: it covers nothing.
         *
         * @param reason Why.
         */
        record Unreadable(String reason) implements Cover {}
    }

    /**
     * What {@link #keyStock} answers.
     *
     * @param pending The keys that lack a certificate, each with the end it may be certified until.
     * @param left How many certified keys are left that cover the release asked for.
     * @param certifiers The keys that may certify the project's keys, as a start gives them; empty
     *     for a project that names none.
     */
    public record Wants(List<Pending> pending, int left, List<String> certifiers) {

        /** Compact constructor: the lists are copied. */
        public Wants {
            pending = List.copyOf(pending);
            certifiers = List.copyOf(certifiers);
        }

        /**
         * Returns the keys that lack a certificate, without their ends.
         *
         * @return The keys.
         */
        public List<Wanted> wanted() {
            return pending.stream().map(Pending::wanted).toList();
        }
    }

    /** A parameter that no stock method takes; the contract's {@code InvalidParameter}. */
    public static final class BadParameter extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String parameter;

        BadParameter(String parameter, String message) {
            super(message);
            this.parameter = parameter;
        }

        /**
         * Returns the parameter.
         *
         * @return Its name.
         */
        public String parameter() {
            return parameter;
        }
    }

    /** The vault is locked or not there; the contract's {@code VaultLocked}. */
    public static final class VaultLocked extends RuntimeException {

        private static final long serialVersionUID = 1L;

        VaultLocked(String message) {
            super(message);
        }
    }

    /** The project is not one this machine has; the contract's {@code NoSuchProject}. */
    public static final class NoSuchProject extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String project;

        /**
         * Constructor.
         *
         * @param project The project.
         */
        public NoSuchProject(String project) {
            super("there is no project " + project);
            this.project = project;
        }

        /**
         * Returns the project.
         *
         * @return Its name.
         */
        public String project() {
            return project;
        }
    }

    /** A certificate that a stock does not take; the contract's {@code StockCertificateRefused}. */
    public static final class CertificateRefused extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final String name;

        private final String reason;

        CertificateRefused(String name, String reason) {
            super(reason);
            this.name = name;
            this.reason = reason;
        }

        /**
         * Returns the key's task name.
         *
         * @return The name, empty when the certificate is of no key of the stock.
         */
        public String name() {
            return name;
        }

        /**
         * Returns which check failed.
         *
         * @return The reason.
         */
        public String reason() {
            return reason;
        }
    }

    /** One key as it is kept beside the vault. */
    private record Entry(
            String name, String key, Instant until, Instant made, @Nullable String certificate) {}

    private final PoreloContext context;

    private final Clock clock;

    private final Function<String, List<String>> certifiers;

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param clock The time.
     * @param certifiers Gives the keys that may certify a project's tasks; refuses with {@link
     *     NoSuchProject} for a project that is not there.
     */
    public KeyStock(PoreloContext context, Clock clock, Function<String, List<String>> certifiers) {
        this.context = context;
        this.clock = clock;
        this.certifiers = certifiers;
    }

    /**
     * Returns the stock of this machine as its projects name their certifiers.
     *
     * @param context The machine.
     * @return The stock.
     */
    public static KeyStock of(PoreloContext context) {
        return new KeyStock(
                context,
                Clock.systemUTC(),
                project -> {
                    try {
                        GateSupport.byName(context, project);
                    } catch (RuntimeException ex) {
                        throw new NoSuchProject(project);
                    }
                    return ProjectCertifiers.of(context).certifying(project).keys();
                });
    }

    /**
     * Says why a purpose cannot name a stock, or {@code null} when it can.
     *
     * <p>The purpose is the caller's own and opaque to Porelo, so nothing else of it is judged.
     *
     * @param purpose The purpose, as given.
     * @return The reason, or {@code null}.
     */
    public static @Nullable String purposeRefusal(String purpose) {
        return KeyRelease.purposeRefusal(purpose);
    }

    /**
     * Returns the keys that may certify a project's tasks.
     *
     * @param project The project.
     * @return Their keys.
     * @throws NoSuchProject If this machine has no such project.
     */
    public List<String> certifiersOf(String project) {
        return certifiers.apply(project);
    }

    /**
     * Reads the release a call of {@link #keyStock} asks for, judging the project and the purpose
     * first.
     *
     * @param project The project.
     * @param purpose The purpose.
     * @param work The words for the work, or empty.
     * @param repositories The repositories its keys may start tasks in.
     * @param wholeProject Whether its tasks may also read the whole project.
     * @return The release.
     * @throws BadParameter Naming {@code project} or {@code purpose}, then {@code release} for a
     *     release that cannot be signed in.
     */
    public static KeyRelease release(
            String project,
            String purpose,
            String work,
            List<String> repositories,
            boolean wholeProject) {
        checkNames(project, purpose);
        try {
            return new KeyRelease(purpose, work, repositories, wholeProject);
        } catch (IllegalArgumentException ex) {
            throw new BadParameter("release", String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Makes the keys a stock misses for a release up to {@code count} and answers those lacking a
     * certificate.
     *
     * <p>Only the unused certified keys whose own release covers the one asked for count, beside
     * the keys not certified yet; of those, only as many are answered as the count still needs. A
     * higher count later adds keys, the same count adds none, and {@code until} holds for the keys
     * this call makes. A key past its end is dropped and counts as missing.
     *
     * @param project The project.
     * @param purpose The purpose.
     * @param release The release the keys are wanted for; its purpose is {@code purpose}.
     * @param count How many keys the stock holds for it, certified or not.
     * @param until The end of the new keys' certificates.
     * @return The keys lacking a certificate, and how many certified ones cover the release.
     * @throws BadParameter If a parameter is not taken.
     * @throws NoSuchProject If this machine has no such project.
     * @throws VaultLocked If the vault is locked.
     */
    public Wants keyStock(
            String project, String purpose, KeyRelease release, int count, Instant until) {
        final Made made = made(project, purpose, release, count, until);
        return new Wants(made.pending(), made.covering(), certifiers.apply(project));
    }

    /**
     * Makes the keys as {@link #keyStock} does, answering each with the end it may be certified
     * until.
     *
     * @param project The project.
     * @param purpose The purpose.
     * @param release The release the keys are wanted for.
     * @param count How many keys the stock holds for it.
     * @param until The end of the new keys' certificates.
     * @return The keys lacking a certificate.
     */
    public List<Pending> pending(
            String project, String purpose, KeyRelease release, int count, Instant until) {
        return made(project, purpose, release, count, until).pending();
    }

    /** What a call that makes keys answers: the keys to certify, and the certified ones that do. */
    private record Made(List<Pending> pending, int covering) {}

    private Made made(
            String project, String purpose, KeyRelease release, int count, Instant until) {
        checkNames(project, purpose);
        if (!release.purpose().equals(purpose)) {
            throw new BadParameter("release", "the release is for another purpose");
        }
        if (count < 1 || count > COUNT_MOST) {
            throw new BadParameter(
                    "count", "count is a number from 1 to " + COUNT_MOST + ", not " + count);
        }
        final Instant now = clock.instant();
        checkUntil(until, now);
        certifiers.apply(project);
        final VaultFile.Opener opener = opener();
        try {
            return new TaskReservations(context)
                    .locked(() -> make(project, purpose, release, count, until, now, opener));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private Made make(
            String project,
            String purpose,
            KeyRelease release,
            int count,
            Instant until,
            Instant now,
            VaultFile.Opener opener)
            throws IOException {
        final Map<String, VaultEntry> inVault;
        try {
            inVault = context.vault().read(opener);
        } catch (VaultException ex) {
            throw new VaultLocked("the vault could not be read: " + ex.getMessage());
        }
        final List<Entry> held = new ArrayList<>();
        final List<Entry> ended = new ArrayList<>();
        int covering = 0;
        for (final Entry each : read(project, purpose)) {
            // A key whose private half the vault no longer holds can never be certified or
            // drawn: it is as good as ended and is replaced.
            final boolean usable =
                    each.until().isAfter(now)
                            && inVault.containsKey(vaultName(project, each.name()));
            if (!usable) {
                ended.add(each);
                continue;
            }
            final String line = each.certificate();
            if (line == null) {
                held.add(each);
            } else if (cover(line, purpose).covers(release)) {
                // A certified key of another release stays for the starts it covers, and counts
                // for none of this one.
                covering++;
            }
        }
        final Set<String> taken = names(project);
        final Map<String, VaultEntry> made = new LinkedHashMap<>();
        final List<Entry> added = new ArrayList<>();
        while (covering + held.size() + added.size() < count) {
            String name;
            do {
                name = "ahead-" + HexFormat.of().formatHex(randomBytes(4));
            } while (taken.contains(name) || carriedByTask(project, name));
            taken.add(name);
            final SigningKey key = SigningKey.generate("porelo stock " + project + " " + name);
            final String[] fields = key.authorizedKeysLine().split(" ");
            made.put(vaultName(project, name), VaultEntry.of(key.seedBase64()));
            added.add(new Entry(name, fields[0] + " " + fields[1], until, now, null));
        }
        final Set<String> live = new HashSet<>(taken);
        ended.forEach(each -> live.remove(each.name()));
        try {
            context.vault()
                    .update(
                            opener,
                            entries -> {
                                final Map<String, VaultEntry> updated =
                                        new LinkedHashMap<>(entries);
                                updated.keySet().removeIf(name -> orphan(name, project, live));
                                updated.putAll(made);
                                return updated;
                            });
        } catch (VaultException ex) {
            throw new VaultLocked("the vault could not be written: " + ex.getMessage());
        }
        for (final Entry each : ended) {
            Files.deleteIfExists(file(project, purpose, each.name()));
        }
        for (final Entry each : added) {
            write(project, purpose, each);
        }
        final List<Pending> pending = new ArrayList<>();
        final List<Entry> all = new ArrayList<>(held);
        all.addAll(added);
        all.sort(ORDER);
        // Only as many as the count still needs: the others wait for a call that needs them.
        final int needed = Math.max(0, Math.min(all.size(), count - covering));
        for (final Entry each : all.subList(0, needed)) {
            pending.add(
                    new Pending(
                            new Wanted(
                                    each.name(),
                                    principal(project, each.name()),
                                    each.key(),
                                    keyId(each.name())),
                            each.until()));
        }
        return new Made(pending, covering);
    }

    /** Whether a task of the project carries the name: a key named so would name that task. */
    private boolean carriedByTask(String project, String name) {
        return new TaskIdentities(context).lookup(name, project) instanceof TaskIdentities.Found;
    }

    /**
     * Takes back the certificates for the keys {@link #keyStock} wanted.
     *
     * <p>Each is checked as a start checks one: this key, exactly its principal, valid now, no
     * later than the key's end, itself at most {@code task.certificate_days} away, signed by a
     * certifier of the project, and carrying a readable release for exactly this purpose. One that
     * does not hold keeps all of the call out.
     *
     * @param project The project.
     * @param purpose The purpose.
     * @param certificates One OpenSSH certificate line each.
     * @return How many certified keys are left.
     * @throws BadParameter If a parameter is not taken.
     * @throws NoSuchProject If this machine has no such project.
     * @throws VaultLocked If the vault is locked.
     * @throws CertificateRefused If a certificate does not hold.
     */
    public int certify(String project, String purpose, List<String> certificates) {
        checkNames(project, purpose);
        final List<String> signers = certifiers.apply(project);
        final VaultFile.Opener opener = opener();
        final Instant now = clock.instant();
        try {
            return new TaskReservations(context)
                    .locked(() -> certified(project, purpose, certificates, signers, opener, now));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private int certified(
            String project,
            String purpose,
            List<String> certificates,
            List<String> signers,
            VaultFile.Opener opener,
            Instant now)
            throws IOException {
        final Map<String, VaultEntry> vault;
        try {
            vault = context.vault().read(opener);
        } catch (VaultException ex) {
            throw new VaultLocked("the vault could not be read: " + ex.getMessage());
        }
        final List<Entry> held = read(project, purpose);
        final Map<String, Entry> accepted = new LinkedHashMap<>();
        for (final String line : certificates) {
            final SshCertificate certificate;
            try {
                certificate = SshCertificate.read(line.strip());
            } catch (CardException ex) {
                throw new CertificateRefused("", "it does not read as a certificate");
            }
            final Optional<Entry> found =
                    held.stream().filter(each -> each.key().equals(certificate.key())).findFirst();
            if (found.isEmpty()) {
                throw new CertificateRefused("", "it is of no key this stock holds");
            }
            final Entry key = found.get();
            refuse(
                    key,
                    certificate,
                    project,
                    purpose,
                    signers,
                    vault,
                    accepted.containsKey(key.name()),
                    now);
            accepted.put(
                    key.name(),
                    new Entry(key.name(), key.key(), key.until(), key.made(), certificate.line()));
        }
        // Every file is written under a staged name before the first is moved into place, so a
        // failure to write one keeps none of the call.
        final List<Staged> staged = new ArrayList<>();
        try {
            for (final Entry each : accepted.values()) {
                staged.add(stage(project, purpose, each));
            }
            for (final Staged each : staged) {
                Files.move(each.written(), each.file(), StandardCopyOption.ATOMIC_MOVE);
            }
        } finally {
            for (final Staged each : staged) {
                Files.deleteIfExists(each.written());
            }
        }
        return (int)
                read(project, purpose).stream()
                        .filter(each -> each.certificate() != null)
                        .filter(each -> each.until().isAfter(now))
                        .count();
    }

    private void refuse(
            Entry key,
            SshCertificate certificate,
            String project,
            String purpose,
            List<String> signers,
            Map<String, VaultEntry> vault,
            boolean again,
            Instant now) {
        final String name = key.name();
        if (again) {
            throw new CertificateRefused(name, "it is given twice in one call");
        }
        if (key.certificate() != null) {
            throw new CertificateRefused(
                    name, "the key is certified already, perhaps by another call");
        }
        if (!key.until().isAfter(now)) {
            throw new CertificateRefused(name, "the key's end has passed");
        }
        if (!vault.containsKey(vaultName(project, name))) {
            throw new CertificateRefused(name, "the vault holds no private half of the key");
        }
        if (!certificate.namesOnly(principal(project, name))) {
            throw new CertificateRefused(
                    name, "the certificate must name exactly " + principal(project, name));
        }
        if (!certificate.keyId().equals(keyId(name))) {
            throw new CertificateRefused(name, "the certificate's key id must be " + keyId(name));
        }
        final Optional<KeyRelease> release;
        try {
            release = KeyRelease.of(certificate);
        } catch (IllegalArgumentException ex) {
            throw new CertificateRefused(
                    name, "the certificate's release cannot be read: " + ex.getMessage());
        }
        if (release.isEmpty()) {
            throw new CertificateRefused(
                    name,
                    "the certificate carries no release ("
                            + KeyRelease.EXTENSION
                            + "): a stock takes only keys released for repositories");
        }
        if (!release.get().purpose().equals(purpose)) {
            throw new CertificateRefused(name, "the certificate's release is for another purpose");
        }
        try {
            TaskCertification.checkValidity(certificate, now, TaskCertification.validity(context));
        } catch (TaskCertification.Refused ex) {
            throw new CertificateRefused(name, String.valueOf(ex.getMessage()));
        }
        if (certificate.validBefore().isAfter(key.until())) {
            throw new CertificateRefused(
                    name, "the certificate is valid longer than the key's end " + key.until());
        }
        if (signers.isEmpty()) {
            throw new CertificateRefused(
                    name, "no key of project " + project + "'s members may certify it");
        }
        if (!signers.contains(certificate.signer())) {
            throw new CertificateRefused(
                    name,
                    "the certificate is signed by "
                            + certificate.signer().split(" ")[0]
                            + " "
                            + org.fuin.porelo.vault.PersonCard.fingerprint(certificate.signer())
                            + ", not a certifier of "
                            + project);
        }
    }

    /**
     * Drops the keys of a stock that no start has drawn. Needs no open vault: with it shut, the
     * private halves stay encrypted until the next {@link #keyStock} removes them.
     *
     * @param project The project.
     * @param purpose The purpose.
     * @throws BadParameter If a parameter is not taken.
     */
    public void end(String project, String purpose) {
        checkNames(project, purpose);
        try {
            new TaskReservations(context)
                    .locked(
                            () -> {
                                final List<Entry> held = read(project, purpose);
                                for (final Entry each : held) {
                                    Files.deleteIfExists(file(project, purpose, each.name()));
                                }
                                dropPrivate(project, held);
                                // A stock that is gone is how a start that drew a key learns the
                                // person ended it, and drops that key instead of giving it back.
                                try {
                                    Files.deleteIfExists(directory(project, purpose));
                                } catch (java.nio.file.DirectoryNotEmptyException stray) {
                                    // Something that is no key lies there: the stock is ended all
                                    // the same, and the directory stays.
                                }
                                return Boolean.TRUE;
                            });
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private void dropPrivate(String project, List<Entry> dropped) {
        final Optional<VaultFile.Opener> opener =
                context.vault().exists() ? context.opener() : Optional.empty();
        if (opener.isEmpty() || dropped.isEmpty()) {
            return;
        }
        final Set<String> names = new HashSet<>();
        dropped.forEach(each -> names.add(vaultName(project, each.name())));
        try {
            context.vault()
                    .update(
                            opener.get(),
                            entries -> {
                                final Map<String, VaultEntry> updated =
                                        new LinkedHashMap<>(entries);
                                updated.keySet().removeAll(names);
                                return updated;
                            });
        } catch (VaultException ex) {
            // Left encrypted and unreachable: no public file names them, and the next KeyStock
            // of the project removes them.
        }
    }

    /**
     * Returns the certified keys left, oldest first, each with the end of its certificate and what
     * it is released for. Makes none, and reads nothing the vault holds; each certificate is read
     * once.
     *
     * @param project The project.
     * @param purpose The purpose.
     * @return The keys; one past its end is not among them.
     * @throws BadParameter If a parameter is not taken.
     */
    public List<Left> left(String project, String purpose) {
        checkNames(project, purpose);
        final Instant now = clock.instant();
        try {
            final List<Left> left = new ArrayList<>();
            for (final Entry each : read(project, purpose)) {
                final String line = each.certificate();
                if (line != null && each.until().isAfter(now)) {
                    left.add(new Left(each.name(), each.until(), cover(line, purpose)));
                }
            }
            return List.copyOf(left);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /**
     * Takes the named certified key out of a stock, so that no other start draws it. The key's
     * private half and its certificate are first kept in the vault under the drawing task's own
     * name, and only then does the stock's public file go: the next {@link #keyStock} of the
     * project removes every stock entry no public file names, and must not take the task's key.
     *
     * @param project The project.
     * @param purpose The purpose, exactly as the stock was made for it.
     * @param name The key's task name, one {@link #left} answered.
     * @param container The container name of the task the key names.
     * @param need What the start needs the key's release to name, judged under the stock's lock
     *     before the private half moves.
     * @return The key, or empty when it is gone, past its end, not certified, not released for the
     *     start or without a private half.
     * @throws BadParameter If a parameter is not taken.
     * @throws VaultLocked If the vault is locked.
     */
    public Optional<Drawn> draw(
            String project, String purpose, String name, String container, Need need) {
        checkNames(project, purpose);
        final VaultFile.Opener opener = opener();
        final Instant now = clock.instant();
        try {
            return new TaskReservations(context)
                    .locked(() -> drawn(project, purpose, name, container, need, opener, now));
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private Optional<Drawn> drawn(
            String project,
            String purpose,
            String name,
            String container,
            Need need,
            VaultFile.Opener opener,
            Instant now)
            throws IOException {
        final Optional<Entry> found =
                read(project, purpose).stream()
                        .filter(each -> each.name().equals(name))
                        .findFirst();
        if (found.isEmpty() || !found.get().until().isAfter(now)) {
            return Optional.empty();
        }
        final Entry entry = found.get();
        final String line = entry.certificate();
        if (line == null) {
            return Optional.empty();
        }
        final SshCertificate certificate;
        try {
            certificate = SshCertificate.read(line);
        } catch (CardException ex) {
            return Optional.empty();
        }
        if (!certificate.validAt(now) || !cover(certificate, purpose).covers(need)) {
            // The file as it is now, under the lock: one exchanged since the listing gives nothing.
            return Optional.empty();
        }
        final VaultEntry seed;
        try {
            seed = context.vault().read(opener).get(vaultName(project, name));
        } catch (VaultException ex) {
            throw new VaultLocked("the vault could not be read: " + ex.getMessage());
        }
        if (seed == null) {
            return Optional.empty();
        }
        final String unkept =
                new TaskSecrets(context)
                        .keepSigning(container, new TaskSecrets.Signing(seed.value(), line));
        if (!unkept.isEmpty()) {
            throw new VaultLocked(unkept);
        }
        Files.deleteIfExists(file(project, purpose, name));
        return Optional.of(
                new Drawn(
                        name,
                        principal(project, name),
                        entry.key(),
                        entry.until(),
                        entry.made(),
                        line,
                        seed.value()));
    }

    /**
     * Puts a key a start drew back into its stock, for a start that was refused before it made its
     * task: the stock holds it again in its old place, with its private half in the vault.
     *
     * @param project The project.
     * @param purpose The purpose.
     * @param drawn The key {@link #draw} answered.
     * @param container The container name the key was drawn for, whose own copy goes.
     * @throws BadParameter If a parameter is not taken.
     * @throws VaultLocked If the vault is locked.
     */
    public void giveBack(String project, String purpose, Drawn drawn, String container) {
        checkNames(project, purpose);
        settle(project, purpose, drawn, container);
    }

    /**
     * Drops a key a start drew and cannot use, with the task's copy of it, and puts nothing back.
     * Only the two entries {@link #draw} wrote go, and only while they still hold the drawn key.
     *
     * @param project The project.
     * @param drawn The key {@link #draw} answered.
     * @param container The container name the key was drawn for.
     * @throws VaultLocked If the vault is locked.
     */
    public void discard(String project, Drawn drawn, String container) {
        settle(project, null, drawn, container);
    }

    /**
     * Takes the task's copy of a drawn key away and, for a purpose whose stock still stands, puts
     * the key back in its old place; a stock the person ended since the draw gets nothing back.
     */
    private void settle(String project, @Nullable String purpose, Drawn drawn, String container) {
        final VaultFile.Opener opener = opener();
        try {
            new TaskReservations(context)
                    .locked(
                            () -> {
                                final boolean restore =
                                        purpose != null
                                                && Files.isDirectory(
                                                        directory(project, purpose),
                                                        LinkOption.NOFOLLOW_LINKS);
                                try {
                                    context.vault()
                                            .update(
                                                    opener,
                                                    entries -> {
                                                        final Map<String, VaultEntry> updated =
                                                                new LinkedHashMap<>(entries);
                                                        removeIfDrawn(
                                                                updated,
                                                                TaskSecrets.PREFIX
                                                                        + container
                                                                        + VAULT_SEED,
                                                                drawn.seed());
                                                        removeIfDrawn(
                                                                updated,
                                                                TaskSecrets.PREFIX
                                                                        + container
                                                                        + "/certificate",
                                                                drawn.certificate());
                                                        if (restore) {
                                                            updated.putIfAbsent(
                                                                    vaultName(
                                                                            project, drawn.name()),
                                                                    VaultEntry.of(drawn.seed()));
                                                        } else {
                                                            updated.remove(
                                                                    vaultName(
                                                                            project, drawn.name()));
                                                        }
                                                        return updated;
                                                    });
                                } catch (VaultException ex) {
                                    throw new VaultLocked(
                                            "the vault could not be written: " + ex.getMessage());
                                }
                                if (restore) {
                                    write(
                                            project,
                                            java.util.Objects.requireNonNull(purpose),
                                            new Entry(
                                                    drawn.name(),
                                                    drawn.key(),
                                                    drawn.until(),
                                                    drawn.made(),
                                                    drawn.certificate()));
                                }
                                return Boolean.TRUE;
                            });
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static void removeIfDrawn(Map<String, VaultEntry> entries, String name, String value) {
        final VaultEntry held = entries.get(name);
        if (held != null && held.value().equals(value)) {
            entries.remove(name);
        }
    }

    /**
     * Drops the private half a stock still holds of a key a start drew, once the task made from it
     * keeps its own. Best effort: what is left is removed by the next {@link #keyStock} of the
     * project.
     *
     * @param project The project.
     * @param drawn The key {@link #draw} answered.
     */
    public void spent(String project, Drawn drawn) {
        final Optional<VaultFile.Opener> opener =
                context.vault().exists() ? context.opener() : Optional.empty();
        if (opener.isEmpty()) {
            return;
        }
        try {
            new TaskReservations(context)
                    .locked(
                            () -> {
                                dropPrivate(
                                        project,
                                        List.of(
                                                new Entry(
                                                        drawn.name(),
                                                        drawn.key(),
                                                        drawn.until(),
                                                        drawn.made(),
                                                        drawn.certificate())));
                                return Boolean.TRUE;
                            });
        } catch (IOException ex) {
            // Left for the next KeyStock of the project, which removes a private half no key names.
        }
    }

    /**
     * Fills a stock the way the person's own side does: makes the keys, has each certified and
     * takes the certificates back. A certificate whose release does not cover the one asked for is
     * refused before any is kept: the person's side signs its own release, and this side counted
     * for this one.
     *
     * @param project The project.
     * @param purpose The purpose.
     * @param release The release the keys are wanted for.
     * @param count How many keys the stock holds for it.
     * @param until The end of the new keys' certificates.
     * @param certifier The person's side.
     * @param signing Told how many keys are signed now, before the first is; not told when none is.
     * @return How many certified keys are left.
     * @throws TaskCertification.Refused If the person's side refuses or gives what is not taken.
     */
    int fill(
            String project,
            String purpose,
            KeyRelease release,
            int count,
            Instant until,
            TaskCertification.Certifier certifier,
            java.util.function.IntConsumer signing) {
        final List<Pending> pending = pending(project, purpose, release, count, until);
        if (!pending.isEmpty()) {
            signing.accept(pending.size());
        }
        final List<String> lines = new ArrayList<>();
        for (final Pending each : pending) {
            final String line =
                    certifier.certify(
                            each.wanted().key(),
                            each.wanted().principal(),
                            each.wanted().keyId(),
                            each.until());
            if (!cover(line, purpose).covers(release)) {
                throw new TaskCertification.Refused(
                        "the certificate for "
                                + each.wanted().name()
                                + " is not released for what was asked: "
                                + said(release));
            }
            lines.add(line);
        }
        return certify(project, purpose, lines);
    }

    /** A release as a refusal names it: its repositories, and whether it reads the project. */
    private static String said(KeyRelease release) {
        final String repositories = String.join(", ", release.repositories());
        if (!release.projectReads()) {
            return repositories;
        }
        return repositories.isEmpty()
                ? "reading the whole project"
                : repositories + " and reading the whole project";
    }

    /**
     * Reads what a stock key's certificate releases it for, checking the certificate's signature.
     *
     * @param line The certificate line.
     * @param purpose The stock's purpose, which the release must carry exactly.
     * @return What it covers.
     */
    static Cover cover(String line, String purpose) {
        final SshCertificate certificate;
        try {
            certificate = SshCertificate.read(line);
        } catch (CardException ex) {
            return new Cover.Unreadable("the certificate does not read");
        }
        return cover(certificate, purpose);
    }

    /**
     * Reads what a stock key's read certificate releases it for.
     *
     * @param certificate The certificate, its signature checked by its reader.
     * @param purpose The stock's purpose, which the release must carry exactly.
     * @return What it covers.
     */
    static Cover cover(SshCertificate certificate, String purpose) {
        final Optional<KeyRelease> release;
        try {
            release = KeyRelease.of(certificate);
        } catch (IllegalArgumentException ex) {
            return new Cover.Unreadable("the release does not read: " + ex.getMessage());
        }
        if (release.isEmpty()) {
            return new Cover.Unreleased();
        }
        if (!release.get().purpose().equals(purpose)) {
            return new Cover.Unreadable("the release is for another purpose");
        }
        return new Cover.Released(release.get());
    }

    private static final Comparator<Entry> ORDER =
            Comparator.comparing(Entry::made).thenComparing(Entry::name);

    /** The key id of a stock key's certificate: the person who fills the stock starts its task. */
    private static String keyId(String name) {
        return TaskCertification.keyId(name, System.getProperty("user.name", ""));
    }

    private static String principal(String project, String name) {
        return "task:" + project + ":" + name;
    }

    private static String vaultName(String project, String name) {
        return TaskSecrets.PREFIX + VAULT_OWNER + project + "-" + name + VAULT_SEED;
    }

    private static boolean orphan(String vaultName, String project, Set<String> live) {
        final String prefix = TaskSecrets.PREFIX + VAULT_OWNER + project + "-";
        if (!vaultName.startsWith(prefix) || !vaultName.endsWith(VAULT_SEED)) {
            return false;
        }
        final String name =
                vaultName.substring(prefix.length(), vaultName.length() - VAULT_SEED.length());
        return TaskCertification.STOCK_NAME.matcher(name).matches() && !live.contains(name);
    }

    private static byte[] randomBytes(int length) {
        final byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    private static void checkNames(String project, String purpose) {
        if (!project.matches(RemoteStart.PROJECT)) {
            throw new BadParameter("project", "project is not a project's name");
        }
        final String refused = purposeRefusal(purpose);
        if (refused != null) {
            throw new BadParameter("purpose", "the purpose " + refused);
        }
    }

    private void checkUntil(Instant until, Instant now) {
        checkUntil(until, now, TaskCertification.validity(context));
    }

    /**
     * Checks an end a person named for a certificate.
     *
     * @param until The end.
     * @param now The time.
     * @param validity The longest a certificate may hold.
     * @throws BadParameter If it is past, or later than the validity allows.
     */
    static void checkUntil(final Instant until, final Instant now, final Duration validity) {
        if (!until.isAfter(now)) {
            throw new BadParameter("until", "until is already past");
        }
        if (until.isAfter(now.plus(validity).plus(TaskCertification.SLACK))) {
            throw new BadParameter(
                    "until",
                    "until is more than "
                            + validity.toDays()
                            + " days away (task.certificate_days)");
        }
    }

    /**
     * Reads a time as {@code until} takes it.
     *
     * @param text ISO-8601 UTC.
     * @return The instant.
     * @throws BadParameter If it is no time.
     */
    public static Instant until(String text) {
        try {
            return Instant.parse(text);
        } catch (DateTimeParseException ex) {
            throw new BadParameter("until", "until is a time like 2030-01-01T00:00:00Z");
        }
    }

    private VaultFile.Opener opener() {
        if (!context.vault().exists()) {
            throw new VaultLocked("there is no vault");
        }
        return context.opener().orElseThrow(() -> new VaultLocked("the vault is locked"));
    }

    private Path stocks() {
        return context.paths().xdg().state().resolve("task-key-stocks");
    }

    private Path directory(String project, String purpose) {
        try {
            final byte[] digest =
                    MessageDigest.getInstance("SHA-256")
                            .digest(purpose.getBytes(StandardCharsets.UTF_8));
            return stocks().resolve(project).resolve(HexFormat.of().formatHex(digest));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private Path file(String project, String purpose, String name) {
        return directory(project, purpose).resolve(name + ".json");
    }

    private Set<String> names(String project) throws IOException {
        final Set<String> names = new HashSet<>();
        final Path root = stocks().resolve(project);
        if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) {
            return names;
        }
        try (Stream<Path> purposes = Files.list(root)) {
            for (final Path purpose : purposes.toList()) {
                if (!Files.isDirectory(purpose, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                try (Stream<Path> files = Files.list(purpose)) {
                    files.forEach(
                            each -> {
                                final String name = each.getFileName().toString();
                                if (name.endsWith(".json")) {
                                    names.add(name.substring(0, name.length() - ".json".length()));
                                }
                            });
                }
            }
        }
        return names;
    }

    private List<Entry> read(String project, String purpose) throws IOException {
        final Path directory = directory(project, purpose);
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        final List<Entry> entries = new ArrayList<>();
        try (Stream<Path> files = Files.list(directory)) {
            for (final Path each : files.toList()) {
                final String name = each.getFileName().toString();
                if (!name.endsWith(".json")
                        || !TaskCertification.STOCK_NAME
                                .matcher(name.substring(0, name.length() - 5))
                                .matches()
                        || !Files.isRegularFile(each, LinkOption.NOFOLLOW_LINKS)) {
                    continue;
                }
                final Entry entry = entry(each);
                if (entry != null) {
                    entries.add(entry);
                }
            }
        }
        entries.sort(ORDER);
        return entries;
    }

    private static @Nullable Entry entry(Path file) throws IOException {
        try {
            if (Json.parse(Files.readString(file, StandardCharsets.UTF_8)) instanceof Map<?, ?> map
                    && map.get("name") instanceof String name
                    && map.get("key") instanceof String key
                    && map.get("until") instanceof String until
                    && map.get("made") instanceof String made) {
                final Object certificate = map.get("certificate");
                return new Entry(
                        name,
                        key,
                        Instant.parse(until),
                        Instant.parse(made),
                        certificate instanceof String line ? line : null);
            }
        } catch (RuntimeException ex) {
            // A file that does not read is no key of the stock: it is neither offered nor drawn.
        }
        return null;
    }

    private Staged stage(String project, String purpose, Entry entry) throws IOException {
        final Path file = file(project, purpose, entry.name());
        final Map<String, Object> record = new LinkedHashMap<>();
        record.put("name", entry.name());
        record.put("purpose", purpose);
        record.put("key", entry.key());
        record.put("until", entry.until().toString());
        record.put("made", entry.made().toString());
        if (entry.certificate() != null) {
            record.put("certificate", entry.certificate());
        }
        return new Staged(stage(file, record), file);
    }

    private void write(String project, String purpose, Entry entry) throws IOException {
        final Staged staged = stage(project, purpose, entry);
        try {
            Files.move(staged.written(), staged.file(), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(staged.written());
        }
    }

    /** A key's file written under a name of its own, to be moved into place. */
    private record Staged(Path written, Path file) {}

    private static Path stage(Path file, Map<String, Object> record) throws IOException {
        Directories.create(
                file.getParent(),
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        final Path written = Files.createTempFile(file.getParent(), ".key-", ".tmp");
        try {
            Files.writeString(written, Json.write(record) + "\n", StandardCharsets.UTF_8);
            return written;
        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(written);
            throw ex;
        }
    }

    /**
     * Takes a certified key a start drew from a stock as the key of the task it names, under the
     * checks a certificate of a start is held to.
     *
     * <p>The release signed into the certificate is judged once more on the certificate drawn: its
     * purpose is the stock's and it covers what the start needs, so a stock file exchanged between
     * the listing and the draw gives nothing.
     *
     * @param drawn The key and its certificate, as the stock kept them.
     * @param login The person who starts the task.
     * @param project The task's project.
     * @param purpose The stock's purpose.
     * @param need What the start needs the key's release to name.
     * @param certifiers The keys allowed to certify the project's tasks.
     * @param validity How long a certificate may hold.
     * @param clock The time.
     * @return The key, its certificate and the gate's lines.
     * @throws TaskCertification.Refused If the certificate is not accepted now.
     */
    static TaskCertification.Issued fromStock(
            Drawn drawn,
            String login,
            String project,
            String purpose,
            Need need,
            List<String> certifiers,
            Duration validity,
            Clock clock) {
        if (certifiers.isEmpty()) {
            throw new TaskCertification.Refused(
                    "no key of project " + project + "'s members may certify it");
        }
        final SigningKey key;
        try {
            key =
                    new SigningKey(
                            java.util.Base64.getDecoder().decode(drawn.seed()),
                            "porelo stock " + project + " " + drawn.name());
        } catch (IllegalArgumentException | org.fuin.porelo.vault.VaultException ex) {
            throw new TaskCertification.Refused("the stock's private key does not read");
        }
        final String[] fields = key.authorizedKeysLine().split(" ");
        if (!(fields[0] + " " + fields[1]).equals(drawn.key())) {
            throw new TaskCertification.Refused(
                    "the stock's private key is not the key its certificate is for");
        }
        final SshCertificate read;
        try {
            read = SshCertificate.read(drawn.certificate());
        } catch (CardException ex) {
            throw new TaskCertification.Refused(
                    "the task's certificate is not accepted: " + ex.getMessage());
        }
        if (!read.keyId().equals(TaskCertification.keyId(drawn.name(), login))) {
            throw new TaskCertification.Refused(
                    "the certificate's key id is not '"
                            + TaskCertification.keyId(drawn.name(), login)
                            + "'");
        }
        if (!cover(read, purpose).covers(need)) {
            throw new TaskCertification.Refused(
                    "the certificate's release does not cover this start");
        }
        return TaskCertification.accepted(
                project,
                drawn.principal(),
                key,
                drawn.key(),
                drawn.certificate(),
                certifiers,
                validity,
                clock.instant());
    }
}
