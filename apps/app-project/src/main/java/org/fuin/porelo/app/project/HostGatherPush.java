package org.fuin.porelo.app.project;

import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.io.UncheckedIOException;
import java.io.Writer;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.fuin.porelo.app.account.FileLocks;
import org.fuin.porelo.app.account.FollowCredential;
import org.fuin.porelo.app.account.ForgeToken;
import org.fuin.porelo.app.account.HostForgeSettings;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.HostCentral;
import org.fuin.porelo.app.model.MissingCredential;
import org.fuin.porelo.app.model.NeedMaps;
import org.fuin.porelo.app.vault.HostForgeTokenCommand;
import org.fuin.porelo.app.vault.HostGatherRefusal;
import org.fuin.porelo.app.vault.HostGatherRunner;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.VaultFile;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine;

/** The person's noninteractive gathered release, shared with the host command. */
public final class HostGatherPush {
    /** Completed remote writes and confirmed unchanged repositories, in selection order. */
    public record Result(List<String> pushed, List<String> upToDate) {
        public Result {
            pushed = List.copyOf(pushed);
            upToDate = List.copyOf(upToDate);
        }
    }

    /** A fixed stage word and a validated repository name; never process output. */
    @FunctionalInterface
    public interface Progress {
        void stage(String repository, String stage) throws IOException;
    }

    final PoreloContext context;
    java.nio.file.Path forgeConf = HostForgeSettings.FILE;
    org.fuin.porelo.wire.RootOwnedFile.Attributes attributes = HostCentral.ATTRIBUTES;
    java.util.function.UnaryOperator<java.nio.file.Path> taken =
            org.fuin.porelo.wire.SystemProgram::at;
    java.util.function.Function<String, java.nio.file.Path> found =
            org.fuin.porelo.wire.SystemProgram::find;
    java.util.function.BooleanSupplier terminal = () -> false;
    java.util.function.LongSupplier uid = org.fuin.porelo.core.process.SocketPeer::ownUid;
    HostGatherFiles files = new HostGatherFiles();
    java.util.function.Supplier<java.util.Optional<VaultFile.Opener>> opener;
    java.util.function.Function<PoreloContext, CredentialDeclarations> declarations =
            HostForgeTokenCommand::declaring;

    /**
     * Makes the forge token's issuer, which reads the host's settings and programs itself; another
     * only in a test.
     */
    java.util.function.BiFunction<PoreloContext, Boolean, HostForgeTokenCommand> issuers =
            HostForgeTokenCommand::forGathering;

    public HostGatherPush(PoreloContext context) {
        this.context = context;
        opener = context::opener;
    }

    public Result push(
            String project, List<String> repositories, Progress progress, BooleanSupplier open)
            throws IOException {
        // A daemon never consults terminal availability, including inside the token issuer.
        final Result result =
                run(
                        false,
                        project,
                        repositories,
                        new PrintWriter(Writer.nullWriter()),
                        new PrintWriter(Writer.nullWriter()),
                        progress,
                        open,
                        false);
        if (result.pushed().isEmpty())
            throw new HostGatherRefusal(
                    HostGatherRefusal.Kind.NOTHING_TO_PUSH,
                    0,
                    "all selected repositories are up to date",
                    Map.of("pushed", result.pushed(), "upToDate", result.upToDate()));
        return result;
    }

    Result run(
            boolean pull,
            String project,
            List<String> repositories,
            PrintWriter out,
            PrintWriter err,
            Progress progress,
            BooleanSupplier open,
            boolean asking)
            throws IOException {
        ForgeToken central = ForgeToken.NONE;
        boolean prompted = false;
        CredentialNeed centralNeed = null;
        String credential = null;
        try {
            if (!project.matches("[a-z0-9]([a-z0-9-]{0,38}[a-z0-9])?"))
                throw HostGatherRefusal.host(
                        "selection", 64, "'" + project + "' is not a project name");
            final var seen = new java.util.HashSet<String>();
            for (String name : repositories) {
                if (!HostGatherConfig.repositoryName(name))
                    throw HostGatherRefusal.host("selection", 64, "invalid repository name");
                if (!seen.add(name))
                    throw HostGatherRefusal.host("selection", 64, "a repository is named twice");
            }
            final long caller = uid.getAsLong();
            if (caller == 0)
                throw HostGatherRefusal.host(
                        "account", 77, "push and pull run in the person's own account");
            final HostForgeSettings settings = settings();
            final Path git = program("git");
            program("getent");
            program("sudo");
            try {
                taken.apply(HostForgeTokenCommand.HOST_PROGRAM);
            } catch (UncheckedIOException | IllegalArgumentException ex) {
                throw HostGatherRefusal.host(
                        "program",
                        69,
                        "the host token issuer is not a program root alone can change");
            }
            final VaultState state = vaultBeforePrograms(asking);
            final Path home = home(caller);
            final Path source = home.resolve(".config/porelo-host/push/" + project + ".conf");
            HostGatherConfig config =
                    HostGatherConfig.parse(
                            source,
                            files.read(home, caller, project, context.limits()),
                            project,
                            "http://127.0.0.1:" + settings.port());
            final List<HostGatherConfig.Repository> chosen = config.select(repositories);
            try {
                final Path ca =
                        org.fuin.porelo.wire.RootOwnedAuthority.resolve(
                                config.ca(), Path.of("/"), 0, attributes);
                config =
                        new HostGatherConfig(
                                config.local(), config.owner(), ca, config.repositories());
            } catch (IOException | IllegalArgumentException ex) {
                throw HostGatherRefusal.host(
                        "authority",
                        66,
                        "the central forge's CA is not a file only root can change");
            }
            final NeedCredentials needs = new NeedCredentials(context);
            final CentralCredential selectedCentral = centralCredential(needs, chosen);
            centralNeed = selectedCentral.need();
            credential = selectedCentral.found() == null ? null : selectedCentral.found().id();
            if (selectedCentral.found() == null)
                throw missingCentral(selectedCentral.need(), null, null);
            // Each token is sent with the user name of its own forge, and both names are known
            // before a token is read or made: without them no text could be cleared of it.
            final String localUser;
            final String centralUser;
            try {
                localUser = HostForgeSettings.tokenUser(context, forgeConf);
                centralUser =
                        FollowCredential.userFor(
                                context,
                                java.util.Objects.requireNonNull(
                                        selectedCentral.found(), "a missing one is refused above"),
                                chosen.getFirst().central());
            } catch (CredentialRefusal ex) {
                throw HostGatherRefusal.host("settings", 69, String.valueOf(ex.getMessage()));
            }
            final VaultFile.Opener opened;
            if (state.opener().isPresent()) {
                opened = state.opener().get();
            } else {
                prompted = true;
                final var asked = context.openerAsking(false, err);
                if (asked.isEmpty())
                    throw new HostGatherRefusal(
                            69, "the vault is shut; run 'porelo vault unlock' first");
                opened = asked.get();
            }
            central =
                    new ForgeToken(
                            centralUser,
                            centralValue(
                                    needs,
                                    selectedCentral.need(),
                                    selectedCentral.found(),
                                    opened));
            config.refuseCredentials(central, ForgeToken.NONE);
            final StringWriter issuerErrors = new StringWriter();
            final HostForgeTokenCommand issuer = issuers.apply(context, asking);
            final HostGatherConfig selected = config;
            final ForgeToken centralToken = central;
            return FileLocks.holdingIfFree(
                            HostForgeTokenCommand.lock(context),
                            context.limits(),
                            () -> {
                                if (!open.getAsBoolean()) throw cancelled();
                                try (HostGatherToken received = new HostGatherToken()) {
                                    final int issued =
                                            new CommandLine(issuer)
                                                    .setErr(new PrintWriter(issuerErrors))
                                                    .setExecutionExceptionHandler(
                                                            (failure, line, result) -> {
                                                                line.getErr()
                                                                        .println(
                                                                                "porelo: the person's forge token could not be stored; inspect the vault and retry");
                                                                return 70;
                                                            })
                                                    .execute();
                                    received.take(issuer.issued());
                                    final ForgeToken token =
                                            new ForgeToken(localUser, received.value());
                                    if (issued != 0
                                            && (issued != 65 || token.secret().length == 0)) {
                                        final String words =
                                                HostGatherRefusal.redact(
                                                        issuerErrors.toString(),
                                                        centralToken,
                                                        token);
                                        err.print(
                                                words.isBlank()
                                                        ? "porelo: the person's forge token could not be made\n"
                                                        : words);
                                        throw new HostGatherRefusal(
                                                HostGatherRefusal.Kind.HOST_TOKEN,
                                                issued,
                                                "",
                                                Map.of());
                                    }
                                    if (issued == 65)
                                        err.println(
                                                "porelo: your vault took no new forge token; the"
                                                        + " person's credential at the host's forge"
                                                        + " works again after your next push or pull"
                                                        + " with your vault open");
                                    selected.refuseCredentials(centralToken, token);
                                    return new HostGatherFlow(
                                                    context.runner()
                                                                    instanceof
                                                                    org.fuin.porelo.core.process
                                                                            .ProcessCommandRunner
                                                            ? (asking
                                                                    ? new HostGatherRunner(
                                                                            context.limits())
                                                                    : new HostGatherRunner(
                                                                            java.time.Duration
                                                                                    .ofMinutes(10),
                                                                            open,
                                                                            context.limits()))
                                                            : context.runner(),
                                                    git,
                                                    Path.of(System.getProperty("java.io.tmpdir")),
                                                    context.limits())
                                            .transfer(
                                                    pull,
                                                    selected,
                                                    repositories,
                                                    token,
                                                    centralToken,
                                                    out,
                                                    err,
                                                    (repository, stage) -> {
                                                        if (!open.getAsBoolean()) throw cancelled();
                                                        progress.stage(repository, stage);
                                                    });
                                }
                            })
                    .orElseThrow(
                            () ->
                                    new HostGatherRefusal(
                                            HostGatherRefusal.Kind.HOST_TOKEN,
                                            69,
                                            "another forge token issuance or gathered transfer is running",
                                            Map.of("reason", "busy")));
        } catch (HostGatherRefusal ex) {
            final HostGatherRefusal safe = ex.redacted(central, ForgeToken.NONE);
            if (safe.kind() == HostGatherRefusal.Kind.CENTRAL_TOKEN_REFUSED) {
                if (centralNeed == null) {
                    throw new IllegalStateException(
                            "a refused central token was found without the need that found it");
                }
                final Map<String, Object> named = new java.util.LinkedHashMap<>();
                named.put("need", NeedMaps.asMap(centralNeed));
                if (credential != null) named.put("credential", credential);
                named.put("storeCommand", List.of());
                throw safe.withDetails(named);
            }
            throw safe;
        } catch (VaultException ex) {
            throw vaultShut(65, "the vault refused the central forge token; unlock it and retry");
        } catch (IOException ex) {
            throw HostGatherRefusal.host(
                    "configuration", 66, "the person's push configuration could not be read");
        } finally {
            Arrays.fill(central.secret(), '\0');
            if (prompted) context.forgetTyped();
            err.flush();
            out.flush();
        }
    }

    private record VaultState(java.util.Optional<VaultFile.Opener> opener) {}

    private VaultState vaultBeforePrograms(boolean asking) {
        if (!context.vault().exists())
            throw vaultShut("there is no vault; run 'porelo vault init' first");
        final var opened = opener.get();
        if (opened.isPresent()) {
            try {
                context.vault().read(opened.get());
                return new VaultState(opened);
            } catch (VaultException ex) {
                if ((!asking || !terminal.getAsBoolean()) || !context.vault().hasPassphrase())
                    throw ex;
                context.forgetTyped();
                final var forgotten =
                        new org.fuin.porelo.vault.KernelKeyring(
                                        context.paths().vault().vaultKeyringKey())
                                .forget();
                if (forgotten == org.fuin.porelo.vault.KernelKeyring.Forgotten.UNKNOWN)
                    throw new HostGatherRefusal(
                            69,
                            "the stale passphrase could not be forgotten; run 'porelo vault unlock --forget' and retry");
            }
        }
        if (context.vault().isHostVault())
            throw vaultShut(
                    "the host vault is shut; run 'porelo host unlock <host>' from your own computer first");
        if (!context.vault().hasPassphrase())
            throw vaultShut("the vault is shut; unlock it with an enrolled device");
        if ((!asking || !terminal.getAsBoolean()))
            throw vaultShut("the vault is shut; run 'porelo vault unlock' first");
        return new VaultState(java.util.Optional.empty());
    }

    /** What the central forge needs of the person, and the credential that answers it. */
    private record CentralCredential(CredentialNeed need, @Nullable Credential found) {}

    /**
     * Finds the credential the push to the central forge needs: the person's token for pushing at
     * the instance every selected repository's central address belongs to. Two credentials for the
     * selection are refused, as one token reaches the central.
     */
    private static CentralCredential centralCredential(
            final NeedCredentials needs, final List<HostGatherConfig.Repository> chosen) {
        CredentialNeed first = null;
        Credential found = null;
        for (final HostGatherConfig.Repository repository : chosen) {
            final CredentialNeed need;
            try {
                need = needs.gitNeed(repository.central(), "push");
            } catch (CredentialRefusal ex) {
                throw HostGatherRefusal.host("configuration", 66, String.valueOf(ex.getMessage()));
            }
            if (need == null)
                throw HostGatherRefusal.host(
                        "configuration",
                        66,
                        "the central address of '" + repository.name() + "' names no instance");
            final Credential answered;
            try {
                answered = needs.answerKinds(need, java.util.Set.of("token"));
            } catch (NoCredential none) {
                return new CentralCredential(need, null);
            } catch (CredentialRefusal ex) {
                throw HostGatherRefusal.host("configuration", 66, String.valueOf(ex.getMessage()));
            }
            if (found != null && !found.id().equals(answered.id()))
                throw HostGatherRefusal.host(
                        "configuration",
                        66,
                        "the selected repositories need more than one central credential: '"
                                + found.id()
                                + "' and '"
                                + answered.id()
                                + "'");
            if (first == null) first = need;
            found = answered;
        }
        return new CentralCredential(
                java.util.Objects.requireNonNull(first, "a selection names a repository"), found);
    }

    /** Reads the central token's value, or refuses by name what is missing. */
    private char[] centralValue(
            final NeedCredentials needs,
            final CredentialNeed need,
            final @Nullable Credential found,
            final VaultFile.Opener opened) {
        final Credential credential =
                java.util.Objects.requireNonNull(found, "a credential answers the need");
        String value;
        try {
            value = needs.value(credential, opened);
        } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
            value = null;
        }
        if (value == null || value.chars().anyMatch(each -> each < 32 || each == 127))
            throw missingCentral(need, credential, credential.id());
        return value.toCharArray();
    }

    private static HostGatherRefusal missingCentral(
            final CredentialNeed need,
            final @Nullable Credential found,
            final @Nullable String id) {
        final List<String> command = MissingCredential.declaration(need, found, id);
        final Map<String, Object> details = new java.util.LinkedHashMap<>();
        details.put("need", NeedMaps.asMap(need));
        if (id != null) details.put("credential", id);
        details.put("storeCommand", command);
        return new HostGatherRefusal(
                HostGatherRefusal.Kind.MISSING_CENTRAL_TOKEN,
                69,
                "no valid central token is held for "
                        + need.words()
                        + "; store it with '"
                        + String.join(" ", command)
                        + "'",
                details);
    }

    private Path program(String name) {
        try {
            return found.apply(name);
        } catch (UncheckedIOException | IllegalArgumentException ex) {
            throw HostGatherRefusal.host(
                    "program",
                    69,
                    name
                            + " is not a program root alone can change; install or repair its system package");
        }
    }

    private Path home(long caller) {
        final org.fuin.porelo.core.process.CommandResult result;
        try {
            result =
                    HostGatherRunner.system(
                            context,
                            Command.of(
                                            program("getent").toString(),
                                            "passwd",
                                            Long.toString(caller))
                                    .in(Path.of("/"))
                                    .withChosenEnvironment(
                                            java.util.Map.of(
                                                    "PATH", "/usr/sbin:/usr/bin", "LC_ALL", "C")));
        } catch (CommandException | HostGatherRefusal ex) {
            throw HostGatherRefusal.host(
                    "account", 69, "account " + caller + " is not in getent passwd");
        }
        final String[] fields = result.standardOutput().strip().split(":", -1);
        if (!result.successful()
                || fields.length != 7
                || !fields[2].equals(Long.toString(caller))
                || fields[0].isEmpty()
                || !fields[5].startsWith("/")
                || fields[5].equals("/")
                || result.standardOutput().lines().count() != 1)
            throw HostGatherRefusal.host(
                    "account", 69, "getent passwd gave no home directory for account " + caller);
        return Path.of(fields[5]);
    }

    private HostForgeSettings settings() {
        final HostForgeSettings read = HostForgeSettings.read(forgeConf, attributes);
        final String refused = HostForgeSettings.refusal(read, forgeConf, true);
        if (refused != null) throw HostGatherRefusal.host("settings", 69, refused);
        return java.util.Objects.requireNonNull(read, "absent forge settings are refused");
    }

    private HostGatherRefusal vaultShut(String words) {
        return vaultShut(69, words);
    }

    private HostGatherRefusal vaultShut(int code, String words) {
        try {
            // A host vault is never asked for a passphrase it does not keep.
            final boolean exists = context.vault().exists();
            final boolean host = exists && context.vault().isHostVault();
            return HostGatherRefusal.vaultShut(
                    code, words, shutRoute(exists, host, !host && context.vault().hasPassphrase()));
        } catch (VaultException ex) {
            return HostGatherRefusal.host("vault", code, words);
        }
    }

    /**
     * Returns how a shut vault is opened: one that does not exist is made first, a host vault is
     * opened from the person's own computer, any other by its passphrase when it has one, else only
     * with an enrolled device.
     *
     * @param exists Whether the vault exists.
     * @param hostVault Whether it is the host's vault.
     * @param passphrase Whether a passphrase opens it.
     * @return The route.
     */
    static HostGatherRefusal.Unlock shutRoute(
            final boolean exists, final boolean hostVault, final boolean passphrase) {
        if (!exists) {
            return HostGatherRefusal.Unlock.INIT;
        }
        if (hostVault) {
            return HostGatherRefusal.Unlock.HOST;
        }
        return passphrase ? HostGatherRefusal.Unlock.PASSPHRASE : HostGatherRefusal.Unlock.DEVICE;
    }

    private static HostGatherRefusal cancelled() {
        return new HostGatherRefusal(
                HostGatherRefusal.Kind.CANCELLED,
                1,
                "gathered transfer stopped; a started push may have reached central",
                Map.of());
    }
}
