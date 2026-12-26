package org.fuin.porelo.app.model;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.CredentialAdapters;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.CredentialWords;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.HostForgeSettings;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.build.api.ForgeContracts;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.core.process.ProgramLog;
import org.fuin.porelo.core.project.AddressInstance;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.fuin.porelo.wire.RootOwnedFile;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * Moves the forge entries an older Porelo kept in the vault into credentials, when the vault is
 * opened.
 *
 * <p>The old entries are {@code git.token.<host>}, {@code git.token}, {@code git.ssh.<host>},
 * {@code git.ssh}, {@code ssh.default}, {@code git.author.<host>} and, on a host, the forge's
 * {@code <forge>.person} and {@code <forge>.central}. An entry that names a host becomes a
 * credential of its holder, a person, at the instance whose adapter hosts git at that host, or at
 * Porelo's own git where none does; the same secret under two names becomes one credential. An
 * entry that names no host, and two entries that hold different secrets for one need, are deleted:
 * nothing can say which is meant. An entry that cannot be placed stays and is looked at again at
 * the next opening.
 *
 * <p>The whole move is one vault update under the records' lock, with the records written after it;
 * a records write that fails puts the vault back as it was. Every credential written and every
 * deletion is one line in Porelo's log naming the entries, never a secret.
 */
public final class OldForgeEntries {

    private static final String TOKEN_PREFIX = "git.token.";

    private static final String AUTHOR_PREFIX = "git.author.";

    private static final String SSH_PREFIX = "git.ssh.";

    /** The names that carry no host. */
    private static final Set<String> HOSTLESS = Set.of("git.token", "git.ssh", "ssh.default");

    private static final Pattern PUSH_REPOSITORY =
            Pattern.compile("^\\s*repository\\s+(?:\\S+\\s+)?(https://[^\\s/]+)/\\S+\\s*$");

    private final PoreloContext context;

    private final CredentialDeclarations declarations;

    private final Supplier<List<AdapterDescription>> adapters;

    private final Supplier<@Nullable HostForgeSettings> forge;

    private final Supplier<List<String>> centrals;

    private final Supplier<List<String>> installed;

    private final Supplier<@Nullable OrganizationForge> organization;

    private final Consumer<String> log;

    /**
     * Moves on the real machine: the installed adapters describe themselves, the host's forge
     * settings are read where the host keeps them, and the log is standard error.
     *
     * @param context The machine.
     */
    public OldForgeEntries(final PoreloContext context) {
        this(
                context,
                new CredentialDeclarations(context),
                () -> described(context),
                () -> settings(context, HostCentral.ATTRIBUTES),
                () -> pushedTo(context),
                () -> ForgeAdapters.of(context).names(),
                () -> OrganizationForge.here(context),
                ProgramLog.lines("porelo: ", "an old forge entry in the vault was not moved"));
    }

    /**
     * Moves with what a test provides.
     *
     * @param context The machine.
     * @param declarations Asks the accounts and writes the records.
     * @param adapters What the adapters describe.
     * @param forge The host's forge settings, or {@code null} off a host.
     * @param centrals The addresses of the central forges the person pushes to.
     * @param installed The names of the installed adapters, which is cheap to ask, unlike what they
     *     describe.
     * @param organization The organization, whose forge its named adapter serves, or {@code null}.
     * @param log Where each line goes, as it is written to standard error.
     */
    OldForgeEntries(
            final PoreloContext context,
            final CredentialDeclarations declarations,
            final Supplier<List<AdapterDescription>> adapters,
            final Supplier<@Nullable HostForgeSettings> forge,
            final Supplier<List<String>> centrals,
            final Supplier<List<String>> installed,
            final Supplier<@Nullable OrganizationForge> organization,
            final Consumer<String> log) {
        this.context = context;
        this.declarations = declarations;
        this.adapters = adapters;
        this.forge = forge;
        this.centrals = centrals;
        this.installed = installed;
        this.organization = organization;
        // Whatever a line is made of, it is one line without control characters.
        this.log = line -> log.accept(safe(line));
    }

    /**
     * Returns what a program installs to have the old entries moved at the first opening of a
     * vault.
     *
     * @return The hook for {@link PoreloContext#real(PoreloContext.OpenedVault,
     *     org.fuin.porelo.runtime.container.RuntimeFactory, java.util.function.Function)}.
     */
    public static PoreloContext.OpenedVault hook() {
        return (context, opener) -> new OldForgeEntries(context).moveOn(opener);
    }

    /**
     * Moves the old forge entries of the vault, if it holds any.
     *
     * @param opener What opens the vault.
     * @return Whether it is done: moved, nothing to move, or what is left is known and unchanged;
     *     {@code false} after a failure, which left the vault as it was.
     */
    public boolean moveOn(final VaultFile.Opener opener) {
        try {
            move(opener);
            return true;
        } catch (IOException | RuntimeException ex) {
            log.accept(
                    "the old forge entries in the vault were not moved, and the vault is as it was: "
                            + ex.getMessage()
                            + "; they are looked at again at a later opening");
            return false;
        }
    }

    private void move(final VaultFile.Opener opener) throws IOException {
        final Map<String, VaultEntry> held = context.vault().read(opener);
        final @Nullable HostForgeSettings host = forge.get();
        final Map<String, VaultEntry> old = new TreeMap<>();
        held.forEach(
                (name, entry) -> {
                    if (isOld(name, host)) {
                        old.put(name, entry);
                    }
                });
        if (old.isEmpty()) {
            Files.deleteIfExists(keptFile());
            return;
        }
        // What stayed last time and is unchanged costs nothing and says nothing again.
        final @Nullable OrganizationForge central = organization.get();
        final String remembered = remembered(old, host, central);
        if (Files.isRegularFile(keptFile())
                && remembered.equals(Files.readString(keptFile(), StandardCharsets.UTF_8))) {
            return;
        }
        final Plan plan = plan(old, host, central);
        if (!plan.moves.isEmpty() || !plan.deletions.isEmpty()) {
            apply(opener, plan);
        }
        plan.kept.forEach((name, why) -> log.accept(keptLine(name, why)));
        if (plan.kept.isEmpty()) {
            Files.deleteIfExists(keptFile());
        } else {
            final Map<String, VaultEntry> left = new TreeMap<>(old);
            left.keySet().retainAll(plan.kept.keySet());
            final Path pending = Files.createTempFile(keptFile().getParent(), "kept-", ".pending");
            try {
                Files.writeString(pending, remembered(left, host, central), StandardCharsets.UTF_8);
                Files.move(pending, keptFile(), StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(pending);
            }
        }
    }

    /** The small file beside the vault that says which entries stayed, by name and digest. */
    private Path keptFile() {
        final Path vault = context.paths().vault().vaultFile().toAbsolutePath();
        return vault.resolveSibling(vault.getFileName() + ".kept");
    }

    /**
     * The text of the kept file for these entries and the inputs a placement depends on: each name
     * with the digest of its value, never the value.
     */
    private String remembered(
            final Map<String, VaultEntry> entries,
            final @Nullable HostForgeSettings host,
            final @Nullable OrganizationForge central) {
        final StringBuilder text = new StringBuilder();
        entries.forEach(
                (name, entry) ->
                        text.append(name.replaceAll("[\\p{Cntrl}]", "?"))
                                .append('\t')
                                .append(digest(entry.value()))
                                .append('\n'));
        String centralList;
        try {
            centralList = String.join(",", centrals.get());
        } catch (RuntimeException ex) {
            centralList = "unreadable";
        }
        text.append("inputs\t")
                .append(
                        digest(
                                (host == null ? "" : host.name() + ":" + host.port())
                                        + "|"
                                        + centralList
                                        + "|"
                                        + String.join(",", installed.get())
                                        + "|"
                                        + (central == null
                                                ? ""
                                                : central.repository() + " " + central.adapter())))
                .append('\n');
        return text.toString();
    }

    private static String digest(final String text) {
        try {
            return java.util.HexFormat.of()
                    .formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required", ex);
        }
    }

    private static boolean isOld(final String name, final @Nullable HostForgeSettings host) {
        if (VaultNames.reserved(name)) {
            return false;
        }
        return HOSTLESS.contains(name)
                || name.length() > TOKEN_PREFIX.length() && name.startsWith(TOKEN_PREFIX)
                || name.length() > AUTHOR_PREFIX.length() && name.startsWith(AUTHOR_PREFIX)
                || name.length() > SSH_PREFIX.length() && name.startsWith(SSH_PREFIX)
                || host != null
                        && host.validName()
                        && (name.equals(oldPersonEntry(host))
                                || name.equals(oldCentralEntry(host)));
    }

    /** The name an older Porelo gave the person's token at a host's own forge. */
    private static String oldPersonEntry(final HostForgeSettings host) {
        return host.name() + ".person";
    }

    /** The name an older Porelo gave the person's token at the central forge. */
    private static String oldCentralEntry(final HostForgeSettings host) {
        return host.name() + ".central";
    }

    /** What the move does, decided before the vault is changed. */
    private static final class Plan {
        final Map<String, VaultEntry> snapshot = new TreeMap<>();
        final List<Move> moves = new ArrayList<>();
        final Map<String, String> deletions = new LinkedHashMap<>();
        final Map<String, String> kept = new LinkedHashMap<>();
    }

    /** One credential to write, from the entries that hold its secret. */
    private record Move(List<String> names, String host, Credential draft, VaultEntry secret) {}

    /** What an entry is a credential of. */
    private record Need(
            Credential.Instance instance, Credential.@Nullable Scope scope, String kind) {}

    /** An entry placed at a need. */
    private record Placed(String name, String host, Need need, VaultEntry entry) {}

    private Plan plan(
            final Map<String, VaultEntry> old,
            final @Nullable HostForgeSettings host,
            final @Nullable OrganizationForge central) {
        final Plan plan = new Plan();
        plan.snapshot.putAll(old);
        final List<AdapterDescription> described = adapters.get();
        final Map<Need, List<Placed>> needs = new LinkedHashMap<>();
        for (final Map.Entry<String, VaultEntry> each : old.entrySet()) {
            final String name = each.getKey();
            if (HOSTLESS.contains(name)) {
                plan.deletions.put(name, "it names no host, so no instance can hold it");
                continue;
            }
            if (each.getValue().value().isBlank()) {
                plan.kept.put(name, "it holds no secret");
                continue;
            }
            try {
                final @Nullable Placed placed =
                        place(name, each.getValue(), host, described, central);
                if (placed == null) {
                    plan.kept.put(name, "it names no instance yet: nothing says where it belongs");
                } else {
                    needs.computeIfAbsent(placed.need, key -> new ArrayList<>()).add(placed);
                }
            } catch (RuntimeException ex) {
                plan.kept.put(name, "it cannot be placed: " + ex.getMessage());
            }
        }
        for (final Map.Entry<Need, List<Placed>> each : needs.entrySet()) {
            final List<Placed> placed = each.getValue();
            final Set<String> secrets = new LinkedHashSet<>();
            placed.forEach(one -> secrets.add(one.entry.value()));
            if (secrets.size() > 1) {
                for (final Placed one : placed) {
                    plan.deletions.put(
                            one.name,
                            "it holds another secret than "
                                    + others(placed, one)
                                    + " for the same "
                                    + each.getKey().kind
                                    + " at "
                                    + label(each.getKey().instance)
                                    + ", and neither can be chosen");
                }
                continue;
            }
            final Placed first = placed.get(0);
            final Credential draft = draft(each.getKey());
            try {
                CredentialWords.checkPossible(draft);
                final @Nullable AdapterDescription description =
                        describing(described, draft.instance().adapter());
                if (description != null) {
                    CredentialAdapters.validate(description, draft);
                }
            } catch (CredentialException
                    | org.fuin.porelo.wire.adapter.AdapterRefused
                    | org.fuin.porelo.wire.adapter.FunctionNotSupported ex) {
                placed.forEach(
                        one ->
                                plan.kept.put(
                                        one.name, "it cannot be a credential: " + ex.getMessage()));
                continue;
            }
            final Credential.@Nullable Account account =
                    declarations.confirmation().asked(draft, first.entry);
            plan.moves.add(
                    new Move(
                            placed.stream().map(Placed::name).sorted().toList(),
                            first.host,
                            account == null ? draft : draft.withAccount(account, true),
                            first.entry));
        }
        return plan;
    }

    private static String others(final List<Placed> placed, final Placed one) {
        return placed.stream()
                .filter(other -> other != one)
                .map(other -> "'" + safe(other.name) + "'")
                .collect(java.util.stream.Collectors.joining(", "));
    }

    private static @Nullable AdapterDescription describing(
            final List<AdapterDescription> described, final String adapter) {
        return described.stream()
                .filter(each -> each.adapter().equals(adapter))
                .findFirst()
                .orElse(ForgeContracts.BUILT_IN_GIT.equals(adapter) ? ForgeContracts.GIT : null);
    }

    private static Credential draft(final Need need) {
        return new Credential(
                "moved",
                need.instance,
                need.scope,
                new Credential.Holder("PERSON", null),
                null,
                need.kind,
                Map.of(),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    private @Nullable Placed place(
            final String name,
            final VaultEntry entry,
            final @Nullable HostForgeSettings host,
            final List<AdapterDescription> described,
            final @Nullable OrganizationForge organization) {
        if (host != null && host.validName() && name.equals(oldPersonEntry(host))) {
            return host.validPort()
                    ? at(
                            name,
                            "http://127.0.0.1:" + host.port() + "/",
                            false,
                            entry,
                            described,
                            organization)
                    : null;
        }
        if (host != null && host.validName() && name.equals(oldCentralEntry(host))) {
            final Set<String> addresses = new LinkedHashSet<>(centrals.get());
            if (addresses.size() != 1) {
                return null;
            }
            final String central = addresses.iterator().next();
            return at(name, central + "/", false, entry, described, organization);
        }
        if (name.startsWith(SSH_PREFIX)) {
            final String named = name.substring(SSH_PREFIX.length());
            return at(name, "ssh://" + named + "/", true, entry, described, organization);
        }
        final String named =
                name.substring(
                        (name.startsWith(TOKEN_PREFIX) ? TOKEN_PREFIX : AUTHOR_PREFIX).length());
        return at(name, "https://" + named + "/", false, entry, described, organization);
    }

    private static @Nullable Placed at(
            final String name,
            final String address,
            final boolean key,
            final VaultEntry entry,
            final List<AdapterDescription> described,
            final @Nullable OrganizationForge organization) {
        final String named = address.replaceFirst("^\\w+://", "").replaceFirst("/$", "");
        if (named.indexOf('@') >= 0) {
            throw new CredentialException("an address with a user part names no host");
        }
        final String adapter = OrganizationForge.adapterAt(organization, address);
        final AddressInstance.Found found =
                AddressInstance.of(
                        OrganizationForge.hosting(
                                described.stream()
                                        .filter(
                                                each ->
                                                        adapter == null
                                                                || adapter.equals(each.adapter()))
                                        .toList()),
                        address + "x");
        if (adapter != null && !found.found()) {
            throw new CredentialException(
                    "the adapter "
                            + adapter
                            + ", which the organization's settings name, is not installed or hosts"
                            + " no git there");
        }
        if (found.ambiguous()) {
            throw new CredentialException(
                    "adapters " + String.join(", ", found.candidates()) + " host git there");
        }
        final Credential.Instance instance =
                found.found()
                        ? new Credential.Instance(
                                Objects.requireNonNull(found.adapter()),
                                Objects.requireNonNull(found.address()),
                                null)
                        : Credential.Instance.at(ForgeContracts.BUILT_IN_GIT, address);
        final String kind = key ? "ssh-key" : "token";
        final @Nullable String hostOfInstance = URI.create(instance.address()).getHost();
        if (hostOfInstance == null || hostOfInstance.isBlank()) {
            throw new CredentialException("its host does not parse");
        }
        return new Placed(
                name,
                hostOfInstance,
                new Need(instance, key ? new Credential.Scope("git", List.of()) : null, kind),
                entry);
    }

    private void apply(final VaultFile.Opener opener, final Plan plan) throws IOException {
        final List<String> said = new ArrayList<>();
        declarations
                .records()
                .toTheEndUnderRegistryLock(
                        () -> {
                            final Path file = context.paths().vault().credentialRegistry();
                            // Read under the lock: whatever was written meanwhile is what is built
                            // upon.
                            final List<Credential> before =
                                    List.copyOf(CredentialRegistry.read(file).all());
                            final List<Credential> next = new ArrayList<>(before);
                            final List<String> created = new ArrayList<>();
                            // The vault first and the records second, so that a record never
                            // appears
                            // without its secret; a crash between leaves secrets no record names
                            // yet.
                            context.vault()
                                    .update(
                                            opener,
                                            entries -> {
                                                changed(plan, entries);
                                                said.clear();
                                                created.clear();
                                                next.clear();
                                                next.addAll(before);
                                                for (final Move move : plan.moves) {
                                                    write(move, next, entries, said, created);
                                                }
                                                plan.deletions.forEach(
                                                        (name, why) -> {
                                                            entries.remove(name);
                                                            said.add(
                                                                    "vault entry '"
                                                                            + name
                                                                            + "' deleted: "
                                                                            + why);
                                                        });
                                                return entries;
                                            });
                            if (next.equals(before)) {
                                return;
                            }
                            try {
                                declarations.records().write(next);
                            } catch (IOException | RuntimeException ex) {
                                // The records were not written: the vault goes back to what it
                                // held.
                                try {
                                    context.vault()
                                            .update(
                                                    opener,
                                                    entries -> {
                                                        plan.snapshot.forEach(entries::put);
                                                        created.forEach(entries::remove);
                                                        return entries;
                                                    });
                                } catch (RuntimeException failed) {
                                    ex.addSuppressed(failed);
                                }
                                throw ex;
                            }
                        });
        said.forEach(log);
    }

    /** Refuses a change that began from other entries than the plan was made from. */
    private static void changed(final Plan plan, final Map<String, VaultEntry> now) {
        for (final Map.Entry<String, VaultEntry> each : plan.snapshot.entrySet()) {
            if (!each.getValue().equals(now.get(each.getKey()))) {
                throw new VaultException(
                        "the entry '" + safe(each.getKey()) + "' changed while it was being moved");
            }
        }
    }

    /** Whether a record is a credential for what the draft is one for, its login aside. */
    private static boolean sameNeed(final Credential record, final Credential draft) {
        return record.instance().equals(draft.instance())
                && record.holder().equals(draft.holder())
                && record.kind().equals(draft.kind())
                && (draft.login() == null || draft.login().equalsIgnoreCase(record.login()));
    }

    private void write(
            final Move move,
            final List<Credential> next,
            final Map<String, VaultEntry> entries,
            final List<String> said,
            final List<String> created) {
        final Credential draft = move.draft;
        final @Nullable Credential existing =
                next.stream().filter(each -> sameNeed(each, draft)).findFirst().orElse(null);
        final String names =
                move.names.stream()
                        .map(name -> "'" + name + "'")
                        .collect(java.util.stream.Collectors.joining(" and "));
        if (existing != null) {
            // The credential there wins, whether or not it holds the same secret.
            final @Nullable VaultEntry held = entries.get(existing.vaultName());
            move.names.forEach(entries::remove);
            said.add(
                    "vault "
                            + (move.names.size() == 1 ? "entry " : "entries ")
                            + names
                            + " deleted: a credential for that need exists ('"
                            + existing.id()
                            + "', "
                            + (held != null && held.value().equals(move.secret.value())
                                    ? "with the same secret"
                                    : "it is kept as it is")
                            + ")");
            return;
        }
        final Set<String> used = new LinkedHashSet<>();
        next.forEach(each -> used.add(each.id()));
        entries.keySet().stream()
                .filter(name -> name.startsWith(VaultNames.CREDENTIAL_PREFIX))
                .forEach(name -> used.add(name.substring(VaultNames.CREDENTIAL_PREFIX.length())));
        final String id = freshId(draft, move.host, used);
        final Credential record =
                new Credential(
                        id,
                        draft.instance(),
                        draft.exception(),
                        draft.holder(),
                        draft.account(),
                        draft.kind(),
                        draft.parameters(),
                        draft.carried(),
                        Credential.Source.VAULT,
                        null,
                        null,
                        draft.confirmed());
        next.add(record);
        entries.put(record.vaultName(), CredentialSecrets.bind(record, move.secret.value()));
        created.add(record.vaultName());
        move.names.forEach(entries::remove);
        said.add(
                "vault "
                        + (move.names.size() == 1 ? "entry " : "entries ")
                        + names
                        + " moved to credential '"
                        + id
                        + "' ("
                        + record.kind()
                        + " of its holder, a person, at "
                        + label(record.instance())
                        + ", account "
                        + (record.confirmed()
                                ? "confirmed"
                                : "not confirmed, asked again at its first use")
                        + ")");
    }

    private static String freshId(
            final Credential draft, final String host, final Set<String> used) {
        return CredentialIds.fresh(draft.login(), host, used);
    }

    private static String label(final Credential.Instance instance) {
        return instance.adapter() + "@" + instance.address();
    }

    private static String keptLine(final String name, final String why) {
        return "vault entry '"
                + safe(name)
                + "' not moved: "
                + why
                + "; it stays in the vault, and is looked at again when it or what places it changes";
    }

    /** An entry's name for the log: nothing that could break a line. */
    private static String safe(final String name) {
        return name.replaceAll("[\\p{Cntrl}]", "?");
    }

    private static List<AdapterDescription> described(final PoreloContext context) {
        return ForgeAdapters.of(context)
                .described(context.limits().machines(Duration.ofSeconds(10)))
                .stream()
                .filter(ForgeAdapters.Described::servesForge)
                .map(ForgeAdapters.Described::description)
                .filter(Objects::nonNull)
                .toList();
    }

    /**
     * The host's forge settings, read from root's {@code forge.conf} alone: whether the host
     * program is there decides nothing.
     *
     * @param context The machine.
     * @param attributes Where the settings' ownership is read from.
     * @return The settings, or {@code null} without the file or when it is not root's.
     */
    static @Nullable HostForgeSettings settings(
            final PoreloContext context, final RootOwnedFile.Attributes attributes) {
        return HostForgeSettings.read(
                context.paths().hostDirectory().resolve("forge.conf"), attributes);
    }

    /** The central forges the person's push files name, as {@code https://host[:port]}. */
    private static List<String> pushedTo(final PoreloContext context) {
        final Path directory =
                org.fuin.porelo.core.config.XdgPaths.home(context.environment())
                        .resolve(".config/porelo-host/push");
        final List<String> addresses = new ArrayList<>();
        if (!Files.isDirectory(directory)) {
            return addresses;
        }
        try (DirectoryStream<Path> files = Files.newDirectoryStream(directory, "*.conf")) {
            for (final Path file : files) {
                for (final String line : Files.readAllLines(file)) {
                    final Matcher found = PUSH_REPOSITORY.matcher(line);
                    if (found.matches() && !addresses.contains(found.group(1))) {
                        addresses.add(found.group(1));
                    }
                }
            }
        } catch (IOException | RuntimeException ex) {
            throw new CredentialException("the push files in " + directory + " cannot be read");
        }
        return addresses;
    }
}
