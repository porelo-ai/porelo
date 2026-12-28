package org.fuin.porelo.app.identity;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.regex.Pattern;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.ForgeServices;
import org.fuin.porelo.app.account.HostKeys;
import org.fuin.porelo.app.account.LocalGit;
import org.fuin.porelo.app.account.OrganizationAccess;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.account.PinnedHostSsh;
import org.fuin.porelo.app.account.ShellSeconds;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.ForgeDirectory;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.vault.AgentKey;
import org.fuin.porelo.vault.PersonCard;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/** Proposes a card from public facts without keeping it or asking a question. */
@picocli.CommandLine.Command(
        name = "propose",
        mixinStandardHelpOptions = true,
        exitCodeOnInvalidInput = 64,
        description = "Proposes your card from Git, your agent and the forge.")
public class IdentityProposeCommand implements Callable<Integer>, AccountContext.Aware {
    private static final String NO_VAULT =
            "there is no vault on this machine to hold a token for your forge, so no card is"
                    + " proposed. Sign in to your forge in the browser, read your login there, and"
                    + " name it with 'porelo identity create --login LOGIN --name NAME --key"
                    + " FINGERPRINT|PUBFILE'";

    @Option(
            names = "--forge",
            description = "The forge to ask; defaults to your organization's forge.")
    private @Nullable URI forge;

    @Option(names = "--json", description = "Answers the proposal as JSON.")
    private boolean json;

    @Spec private CommandSpec spec;
    private @Nullable AccountContext context;
    IdentityOrganization.Opener opener = IdentityOrganization::real;

    /** Asks the forge's directory; replaced by a test, which has no adapter. */
    @FunctionalInterface
    interface Directories {
        ForgeDirectory at(
                AccountContext machine,
                @Nullable OrganizationForge organization,
                ForgeAddress origin,
                @Nullable String token);
    }

    Directories directories = ForgeServices::directory;

    @Override
    public void setContext(final AccountContext context) {
        this.context = context;
    }

    @Override
    public Integer call() throws IOException {
        final AccountContext machine =
                Objects.requireNonNull(context, "the factory sets the context");
        if (!machine.hasVault()) {
            // Asked before anything else: neither git, the agent nor a forge is.
            return IdentityChange.refuse(
                    spec,
                    json,
                    new IdentityChange.Refused(
                            77, OrganizationQuestions.Refused.FORGE_TOKEN_NEEDED, NO_VAULT));
        }
        try {
            final Map<String, @Nullable Object> answer = propose(machine);
            final var out = spec.commandLine().getOut();
            if (json) {
                out.println(Json.write(AnswerText.printable(answer)));
            } else {
                answer.forEach(
                        (field, value) ->
                                out.println(
                                        field + " " + AnswerText.printable(String.valueOf(value))));
            }
            out.flush();
            return 0;
        } catch (IdentityChange.Refused ex) {
            return ex.code() == 64 ? unnamed() : IdentityChange.refuse(spec, json, ex);
        } catch (OrganizationQuestions.Refused ex) {
            return refused(
                    69, OrganizationQuestions.Refused.CANNOT_SAY, String.valueOf(ex.getMessage()));
        } catch (IllegalArgumentException ex) {
            return unnamed();
        }
    }

    private int unnamed() throws IOException {
        return refused(
                64, OrganizationQuestions.Refused.USAGE, "name a valid forge URL with --forge");
    }

    private int refused(final int exit, final String reason, final String words)
            throws IOException {
        return IdentityChange.refuse(spec, json, new IdentityChange.Refused(exit, reason, words));
    }

    private Map<String, @Nullable Object> propose(final AccountContext machine)
            throws IdentityChange.Refused {
        URI address = forge;
        ForgeAddress configuredOrigin = null;
        final OrganizationForge organization = organization(machine);
        if (address == null && organization != null) {
            address = opener.open(machine, organization).forge();
            final ForgeAddress found = organization.address();
            if (found.forge().equals(address)) configuredOrigin = found;
        }
        if (address == null) {
            // No forge of Porelo's own to fall back on: the person names one.
            throw new IllegalArgumentException("no forge is named and the organization has none");
        }
        final ForgeAddress origin =
                configuredOrigin != null
                        ? configuredOrigin
                        : new ForgeAddress(
                                address + "/identity/proposal",
                                address,
                                "identity",
                                address.getPort());
        ForgeServices.requireSecure(origin.forge());
        final ForgeDirectory directory =
                directories.at(
                        machine,
                        organization,
                        origin,
                        OrganizationAccess.forgeToken(machine, organization, origin));
        final List<String> notes = new ArrayList<>();
        final List<String> missing = new ArrayList<>();
        final List<Map<String, Object>> ambiguous = new ArrayList<>();
        String login = directory.account().map(ForgeDirectory.Profile::login).orElse(null);
        String loginSource = "token";
        if (login != null && !PersonCard.isLogin(login)) {
            notes.add("The token's login is not a card login.");
            login = null;
        }
        if (login == null) {
            final String host =
                    HostKeys.Address.of(
                                    Objects.requireNonNull(
                                            address.getHost(), "a validated forge has a host"))
                            .host();
            final HostKeys.Address configuredSsh = HostKeys.Address.ofUpstream(origin.url());
            login =
                    sshLogin(
                            machine,
                            new HostKeys.Address(
                                    host,
                                    configuredSsh == null
                                            ? HostKeys.Address.SSH
                                            : configuredSsh.port()),
                            notes);
            loginSource = "ssh";
            if (login != null && !PersonCard.isLogin(login)) {
                notes.add("The SSH login is not a card login.");
                login = null;
            }
        }
        final List<AgentKey> served = IdentityFacts.served(machine).orElse(List.of());
        final String configured = config(machine, "user.signingkey");
        final String configuredKey = configuredKey(machine, configured, notes);
        String key = configuredKey;
        String keySource = "git-config";
        if (key == null && login != null) {
            for (final String source : List.of("forge-signing", "forge-authentication")) {
                final List<String> listed =
                        (source.equals("forge-signing")
                                        ? directory.signingKeys(login)
                                        : directory.authenticationKeys(login))
                                .orElse(List.of());
                final List<String> candidates =
                        served.stream()
                                .filter(IdentityFacts::ed25519)
                                .map(PersonCard::keyLine)
                                .filter(listed::contains)
                                .distinct()
                                .toList();
                if (candidates.size() > 1) {
                    ambiguous.add(
                            Map.of(
                                    "field",
                                    "key",
                                    "values",
                                    candidates.stream().map(PersonCard::fingerprint).toList()));
                    break;
                }
                if (candidates.size() == 1) {
                    key = candidates.getFirst();
                    keySource = source;
                    break;
                }
            }
        }
        final String gitName = config(machine, "user.name");
        final String gitEmail = config(machine, "user.email");
        final ForgeDirectory.Profile profile =
                login == null || gitName != null && gitEmail != null && !noreply(gitEmail)
                        ? null
                        : directory.profile(login).orElse(null);
        final String profileEmail = profile == null ? null : profile.email();
        final String name = gitName != null ? gitName : profile == null ? null : profile.name();
        String email = gitEmail;
        String emailSource = "git-config";
        if (email == null || noreply(email) && profileEmail != null && !noreply(profileEmail)) {
            email = profileEmail;
            emailSource = "forge-profile";
        }
        final String selected = key;
        final boolean inAgent =
                selected != null
                        && served.stream()
                                .filter(IdentityFacts::ed25519)
                                .map(PersonCard::keyLine)
                                .anyMatch(selected::equals);
        if (login == null) missing.add("login");
        if (name == null) missing.add("name");
        if (key == null) {
            missing.add("key");
            if (served.stream().anyMatch(each -> !IdentityFacts.ed25519(each))) {
                notes.add("The agent serves a key that is not Ed25519; a card cannot name it.");
            }
        }
        final Map<String, @Nullable Object> answer = new LinkedHashMap<>();
        answer.put("forge", address.toString());
        answer.put("login", value(login, loginSource));
        answer.put("name", value(name, gitName != null ? "git-config" : "forge-profile"));
        answer.put("email", value(email, emailSource));
        answer.put(
                "key",
                key == null
                        ? null
                        : Map.of(
                                "fingerprint",
                                PersonCard.fingerprint(key),
                                "key",
                                key,
                                "source",
                                keySource,
                                "in_agent",
                                inAgent));
        answer.put("missing", missing);
        answer.put("ambiguous", ambiguous);
        answer.put("notes", notes);
        final String path =
                configured == null
                                || configured.startsWith("key::")
                                || configured.startsWith("ssh-")
                        ? null
                        : configured;
        answer.put(
                "ssh_add",
                configuredKey != null && !inAgent
                        ? path == null ? "ssh-add" : sshAdd(machine, path)
                        : null);
        answer.put("ready", missing.isEmpty() && ambiguous.isEmpty() && inAgent);
        return answer;
    }

    /**
     * The organization when the forge asked is its own, with the adapter that serves it there; at
     * another forge a person named, its settings say nothing.
     */
    private @Nullable OrganizationForge organization(final AccountContext machine)
            throws IdentityChange.Refused {
        final OrganizationForge stated;
        try {
            stated = IdentityOrganization.stated(machine).orElse(null);
        } catch (IOException ex) {
            // Unreadable settings supply no forge.
            return null;
        } catch (IdentityChange.Refused ex) {
            if (forge == null) {
                throw ex;
            }
            // A forge a person named is asked whatever the settings hold.
            return null;
        }
        return stated == null || forge != null && !stated.at(forge.toString())
                ? null
                : IdentityOrganization.settled(machine, stated);
    }

    private static String sshAdd(final AccountContext machine, final String configured) {
        String path =
                configured.startsWith("~/")
                        ? machine.paths().xdg().home().resolve(configured.substring(2)).toString()
                        : configured;
        if (path.endsWith(".pub")) path = path.substring(0, path.length() - 4);
        return "ssh-add '" + path.replace("'", "'\\''") + "'";
    }

    private static @Nullable Map<String, String> value(
            final @Nullable String value, final String source) {
        return value == null ? null : Map.of("value", value, "source", source);
    }

    private static boolean noreply(final String email) {
        return email.toLowerCase(java.util.Locale.ROOT).contains("noreply");
    }

    private static @Nullable String config(final AccountContext machine, final String field) {
        Command command = LocalGit.config(field);
        final Map<String, String> environment = new LinkedHashMap<>();
        for (final String name :
                List.of("GIT_CONFIG_GLOBAL", "GIT_CONFIG_NOSYSTEM", "GIT_CONFIG_SYSTEM")) {
            final String value = machine.environment().apply(name);
            if (value != null) environment.put(name, value);
        }
        command = command.withEnvironment(environment);
        try {
            final CommandResult result = machine.runner().run(command);
            return result.successful() && !result.trimmedOutput().isBlank()
                    ? result.trimmedOutput()
                    : null;
        } catch (CommandException ex) {
            return null;
        }
    }

    /** How long the ssh login probe runs at most, at the machines factor 1.0. */
    private static final java.time.Duration SSH_PROBE = java.time.Duration.ofSeconds(12);

    /** How long that probe's ssh has to connect, at the machines factor 1.0. */
    private static final java.time.Duration SSH_CONNECT = java.time.Duration.ofSeconds(5);

    private static @Nullable String sshLogin(
            final AccountContext machine,
            final HostKeys.Address address,
            final List<String> notes) {
        final var arguments = new ArrayList<>(List.of(PinnedHostSsh.program()));
        arguments.addAll(PinnedHostSsh.options(HostKeys.knownHostsFile(machine.paths().xdg())));
        arguments.addAll(
                List.of(
                        "-T",
                        "-o",
                        "ConnectTimeout="
                                + ShellSeconds.whole(machine.limits().machines(SSH_CONNECT))));
        if (address.port() != HostKeys.Address.SSH) {
            arguments.addAll(List.of("-p", Integer.toString(address.port())));
        }
        arguments.add("git@" + address.host());
        final Command command =
                Command.of(arguments)
                        .withChosenEnvironment(PinnedHostSsh.environment(machine.environment()))
                        .withTimeout(machine.limits().machines(SSH_PROBE));
        try {
            final CommandResult result = machine.runner().run(command);
            final String said = result.standardOutput() + result.standardError();
            if (HostKeys.refusedTheHost(said)) {
                final boolean changed = HostKeys.changed(said);
                notes.add(
                        "The SSH host key for "
                                + address.name()
                                + (changed ? " changed" : " is not trusted")
                                + "; compare it with the forge's administrator"
                                + (changed
                                        ? "."
                                        : " before confirming it with 'porelo credentials trust-host "
                                                + address.name()
                                                + "'."));
                return null;
            }
            if (result.exitCode() != 0 && result.exitCode() != 1) return null;
            final var match = Pattern.compile("Hi (?:there, )?([^!\\s]+)!").matcher(said);
            return match.find() ? match.group(1) : null;
        } catch (CommandException ex) {
            if (ex.outOfMemory()) {
                notes.add("The login at " + address.name() + " was not read: " + ex.getMessage());
            }
            return null;
        }
    }

    private static @Nullable String configuredKey(
            final AccountContext machine,
            final @Nullable String configured,
            final List<String> notes) {
        if (configured == null) return null;
        String line = configured.startsWith("key::") ? configured.substring(5) : configured;
        if (!configured.startsWith("key::")
                && !line.startsWith("ssh-")
                && !line.startsWith("ecdsa-")) {
            Path path =
                    Path.of(
                            line.startsWith("~/")
                                    ? machine.paths()
                                            .xdg()
                                            .home()
                                            .resolve(line.substring(2))
                                            .toString()
                                    : line);
            if (!line.endsWith(".pub")) path = Path.of(path + ".pub");
            try {
                // A link may lead to a private key, which is never read.
                if (Files.isSymbolicLink(path)) {
                    notes.add("The Git signing key's file is a link, which is not followed.");
                    return null;
                }
                if (!Files.isRegularFile(path) || Files.size(path) > 16384) return null;
                line = Files.readString(path).strip();
            } catch (IOException ex) {
                return null;
            }
        }
        final String[] words = line.split("\\s+");
        try {
            if (words.length < 2) {
                notes.add("The Git signing key is not a valid Ed25519 public key.");
                return null;
            }
            if (!words[0].equals("ssh-ed25519")) {
                notes.add("The Git signing key is not an Ed25519 public key.");
                return null;
            }
            final String publicKey = words[0] + " " + words[1];
            PersonCard.fingerprint(publicKey);
            return publicKey;
        } catch (IllegalArgumentException | org.fuin.porelo.vault.CardException ex) {
            notes.add("The Git signing key is not a valid Ed25519 public key.");
            return null;
        }
    }
}
