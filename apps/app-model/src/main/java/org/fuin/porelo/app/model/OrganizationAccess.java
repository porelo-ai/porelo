package org.fuin.porelo.app.model;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.fuin.porelo.app.account.ForgeToken;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.organization.ForgeAddress;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.vault.VaultEntry;
import org.jspecify.annotations.Nullable;

/**
 * What this person holds for reaching their organization: one rule for a fetch, a push and the
 * forge's own questions, whichever command asks.
 *
 * <p><strong>The git of the organization runs with a chosen environment</strong>, so a lease must
 * carry the agent itself: over ssh, a person with no key in the vault has no other way to it.
 */
public final class OrganizationAccess {

    /** The git function an organization administration call needs. */
    static final String ADMIN = "admin";

    /** The variable naming the agent. */
    public static final String AGENT = "SSH_AUTH_SOCK";

    /** The most a token file may hold, in bytes; anything longer is no token. */
    private static final long FILE_LIMIT = 64 * 1024;

    private OrganizationAccess() {
        throw new UnsupportedOperationException("Utility class");
    }

    /** What names no credential entry: nothing was lent. */
    public static final String NO_ENTRY = "none";

    /**
     * Lends what this person holds for an address, and the agent their environment names.
     *
     * @param context The machine.
     * @return What a fetch or a push is lent, naming the entry it lent last.
     */
    public static Lending lent(final PoreloContext context) {
        return lent(context, context.environment().apply(AGENT));
    }

    /**
     * Lends what this person holds for an address, and this agent.
     *
     * @param context The machine.
     * @param socket The agent's socket, or {@code null} or empty for none.
     * @return What a fetch or a push is lent, naming the entry it lent last.
     */
    public static Lending lent(final PoreloContext context, final @Nullable String socket) {
        return new Lending(context, socket, () -> new NeedCredentials(context));
    }

    /**
     * Lends what this person holds for the organization as it was read, and this agent.
     *
     * @param context The machine.
     * @param socket The agent's socket, or {@code null} or empty for none.
     * @param organization The organization's address and adapter, as the caller read them.
     * @return What a fetch or a push is lent, naming the entry it lent last.
     */
    public static Lending lent(
            final PoreloContext context,
            final @Nullable String socket,
            final OrganizationForge organization) {
        return new Lending(
                context, socket, () -> new NeedCredentials(context).forOrganization(organization));
    }

    /**
     * What a fetch or a push is lent, and beside it the name of the credential entry it lent last:
     * the name alone, never the value, so a log can say which key or token was tried.
     */
    public static final class Lending implements FetchAccess {

        private final PoreloContext context;

        private final @Nullable String socket;

        private final java.util.function.Supplier<NeedCredentials> needs;

        private volatile String entry = NO_ENTRY;

        private Lending(
                final PoreloContext context,
                final @Nullable String socket,
                final java.util.function.Supplier<NeedCredentials> needs) {
            this.context = context;
            this.socket = socket;
            this.needs = needs;
        }

        /**
         * Returns the name of the credential entry the last lease lent.
         *
         * @return The entry's name, or {@link #NO_ENTRY} when nothing was lent yet.
         */
        public String entry() {
            return entry;
        }

        @Override
        public Lease lend(final String address) {
            final FollowCredential credential =
                    FollowCredential.open(context, address, "organization", needs);
            final String named = credential.entry();
            entry = named == null ? NO_ENTRY : named;
            return new FetchAccess.Lease() {
                @Override
                public Map<String, String> environment() {
                    final Map<String, String> environment =
                            new LinkedHashMap<>(credential.environment());
                    // Never a declared credential's value taken for the agent: a token declared in
                    // the agent's own variable is a token, not a socket.
                    if (socket != null
                            && !socket.isEmpty()
                            && !credential.secretsLent().contains(socket)) {
                        environment.putIfAbsent(AGENT, socket);
                    }
                    return environment;
                }

                @Override
                public List<String> arguments() {
                    return credential.arguments();
                }

                @Override
                public java.util.Set<String> lent() {
                    return credential.secretsLent();
                }

                @Override
                public void close() {
                    credential.close();
                }
            };
        }
    }

    private static final java.util.regex.Pattern SCP_FORM =
            java.util.regex.Pattern.compile("git@(?<host>[^:/@]+):.+");

    private static final java.util.regex.Pattern SSH_FORM =
            java.util.regex.Pattern.compile("ssh://git@(?<host>[^:/@]+)(?<port>:[0-9]+)?/.+");

    private static final java.util.regex.Pattern HTTPS_FORM =
            java.util.regex.Pattern.compile("https://(?<host>[^:/@]+)/(?<path>[^?#]+)");

    private static final java.util.regex.Pattern ASCII_HOST =
            java.util.regex.Pattern.compile("[A-Za-z0-9.-]+");

    private static boolean sameHost(final String one, final String other) {
        return ASCII_HOST.matcher(one).matches()
                && one.toLowerCase(java.util.Locale.ROOT)
                        .equals(other.toLowerCase(java.util.Locale.ROOT));
    }

    /**
     * Returns a project repository's address in the organization's own form, for its forge.
     *
     * @param organization The organization's address, as organization.yml names it.
     * @param filed The address the organization files for the project.
     * @return The ssh form of {@code filed} when the organization is named over ssh on its host,
     *     else {@code filed}.
     */
    public static String reached(final String organization, final String filed) {
        final java.util.regex.Matcher project = HTTPS_FORM.matcher(filed);
        if (!project.matches()) {
            return filed;
        }
        final String host = project.group("host");
        final String path = project.group("path");
        // Hosts of ASCII alone, compared as ASCII: equalsIgnoreCase takes 'ı' for 'i', which IDNA
        // keeps
        // apart, so a lookalike host would be reached as the organization's own.
        if (!ASCII_HOST.matcher(host).matches()) {
            return filed;
        }
        final java.util.regex.Matcher scp = SCP_FORM.matcher(organization);
        if (scp.matches() && sameHost(scp.group("host"), host)) {
            return "git@" + scp.group("host") + ":" + path;
        }
        final java.util.regex.Matcher ssh = SSH_FORM.matcher(organization);
        if (ssh.matches() && sameHost(ssh.group("host"), host)) {
            final String port = ssh.group("port");
            return "ssh://git@" + ssh.group("host") + (port == null ? "" : port) + "/" + path;
        }
        return filed;
    }

    /**
     * Finds the token the forge is asked with: declared for the https address, where it is sent,
     * however the repository is cloned, or held in the vault under the forge's name.
     *
     * @param context The machine.
     * @param address The organization's address.
     * @return The token, or {@code null} for none, unset, unreadable or blank.
     */
    public static @Nullable String forgeToken(
            final PoreloContext context, final ForgeAddress address) {
        final ForgeToken found = forgeTokenNamed(context, address);
        return found == null ? null : found.token();
    }

    /**
     * The token the forge is asked with, and the name of the credential entry that holds it.
     *
     * @param entry The credential's id, which names its entry.
     * @param token The token.
     */
    public record ForgeToken(String entry, String token) {

        /** Names the entry, never the token. */
        @Override
        public String toString() {
            return "ForgeToken[entry=" + entry + "]";
        }
    }

    /**
     * Finds the token {@link #forgeToken(PoreloContext, ForgeAddress)} finds, with the name of the
     * entry that holds it.
     *
     * @param context The machine.
     * @param address The organization's address.
     * @return The token and its entry's name, or {@code null} for none, unset, unreadable or blank.
     */
    public static @Nullable ForgeToken forgeTokenNamed(
            final PoreloContext context, final ForgeAddress address) {
        return forgeTokenNamed(context, new NeedCredentials(context), address);
    }

    /**
     * Finds the token the organization's forge is asked with, for the adapter it names.
     *
     * @param context The machine.
     * @param organization The organization's address and adapter, as the caller read them.
     * @return The token and its entry's name, or {@code null} for none, unset, unreadable or blank.
     */
    public static @Nullable ForgeToken forgeTokenNamed(
            final PoreloContext context, final OrganizationForge organization) {
        return forgeTokenNamed(
                context,
                new NeedCredentials(context).forOrganization(organization),
                organization.address());
    }

    /**
     * The token of {@link #forgeTokenNamed(PoreloContext, OrganizationForge)}, without its name.
     *
     * @param context The machine.
     * @param organization The organization's address and adapter, as the caller read them.
     * @return The token, or {@code null} for none, unset, unreadable or blank.
     */
    public static @Nullable String forgeToken(
            final PoreloContext context, final OrganizationForge organization) {
        final ForgeToken found = forgeTokenNamed(context, organization);
        return found == null ? null : found.token();
    }

    /**
     * Finds the token a forge is asked with, the organization's or another's.
     *
     * @param context The machine.
     * @param organization The organization as the caller read it, or {@code null} for none.
     * @param address The address at the forge asked.
     * @return The token, or {@code null} for none, unset, unreadable or blank.
     */
    public static @Nullable String forgeToken(
            final PoreloContext context,
            final @Nullable OrganizationForge organization,
            final ForgeAddress address) {
        final ForgeToken found =
                forgeTokenNamed(
                        context,
                        new NeedCredentials(context).forOrganization(organization),
                        address);
        return found == null ? null : found.token();
    }

    private static @Nullable ForgeToken forgeTokenNamed(
            final PoreloContext context, final NeedCredentials needs, final ForgeAddress address) {
        return forgeTokenNamed(
                found -> {
                    try {
                        return needs.secretOf(found);
                    } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
                        // An ended sign-in lends no token, as an unreadable secret does not.
                        return null;
                    }
                },
                url -> needs.git(url, "fetch"),
                context.environment(),
                address);
    }

    /**
     * The token of {@link #forgeToken(PoreloContext, ForgeAddress)}, from what answers git's need
     * at the address. An address that names a port is another server than the one the forge's name
     * stands for: only a token declared for that host and port goes there.
     *
     * @param secrets A vault credential's secret, checked against its record, or {@code null}.
     * @param declared The credential that answers git's need at an address, or {@code null}.
     * @param environment The person's environment.
     * @param address The organization's address.
     * @return The token, or {@code null}.
     */
    public static @Nullable String forgeToken(
            final java.util.function.Function<Credential, @Nullable VaultEntry> secrets,
            final java.util.function.Function<String, @Nullable Credential> declared,
            final UnaryOperator<String> environment,
            final ForgeAddress address) {
        final ForgeToken found = forgeTokenNamed(secrets, declared, environment, address);
        return found == null ? null : found.token();
    }

    /**
     * The token of {@link #forgeToken(java.util.function.Function, java.util.function.Function,
     * UnaryOperator, ForgeAddress)}, with the name of the entry that holds it.
     *
     * @param secrets A vault credential's secret, checked against its record, or {@code null}.
     * @param declared The credential that answers git's need at an address, or {@code null}.
     * @param environment The person's environment.
     * @param address The organization's address.
     * @return The token and its entry's name, or {@code null}.
     */
    public static @Nullable ForgeToken forgeTokenNamed(
            final java.util.function.Function<Credential, @Nullable VaultEntry> secrets,
            final java.util.function.Function<String, @Nullable Credential> declared,
            final UnaryOperator<String> environment,
            final ForgeAddress address) {
        final Credential found = declared.apply(https(address));
        final String token = tokenOf(found, secrets, environment, address);
        return found == null || token == null ? null : new ForgeToken(found.id(), token);
    }

    /** The id a token for the organization's forge is declared under, unless it is taken. */
    private static final String FORGE_TOKEN_ID = "central-forge";

    /**
     * Returns the command that stores a token {@link #forgeToken(PoreloContext, OrganizationForge)}
     * finds from then on, typed as it stands and the token given on standard input. A declared
     * token that answers and does not serve is replaced under its id; a login, or a token of
     * another port, is kept, and the new token is declared for the repository alone, where it wins.
     *
     * @param context The machine.
     * @param organization The organization's address and adapter, as the caller read them.
     * @return The step: the command, which makes the vault first where this account has none, or
     *     what to change where no token can win beside the credential that is there.
     */
    public static TokenStep forgeTokenStep(
            final PoreloContext context, final OrganizationForge organization) {
        final NeedCredentials needs = new NeedCredentials(context).forOrganization(organization);
        final ForgeAddress address = organization.address();
        final Credential held = needs.git(https(address), "fetch");
        final Credential declared;
        if (held == null) {
            declared =
                    vaultToken(
                            freeId(needs),
                            Credential.Instance.at("git", address.forge() + "/"),
                            null,
                            null);
        } else if (isTokenFor(held, address)) {
            declared = vaultToken(held.id(), held.instance(), held.exception(), held.account());
        } else {
            if (narrowestFor(held, address)) {
                return new TokenStep(
                        false,
                        "no token can be declared beside '"
                                + held.id()
                                + "', which is for git's fetch at this repository alone: declare '"
                                + held.id()
                                + "' again without --service, then ask again");
            }
            final Credential.Instance here =
                    Credential.Instance.at(held.instance().adapter(), https(address));
            declared =
                    vaultToken(
                            freeId(needs),
                            here,
                            // Beside a login for the repository itself only a narrower one wins.
                            here.equals(held.instance())
                                    ? new Credential.Scope("git", List.of("fetch"))
                                    : held.exception(),
                            null);
        }
        final String declare = CredentialDeclarations.storeCommandFor(declared);
        final CredentialDeclarations.Check would =
                new CredentialDeclarations(context).wouldDeclare(declared);
        return new TokenStep(
                true,
                would.outcome() == CredentialDeclarations.Outcome.NO_VAULT
                        ? would.storeCommand() + " && " + declare
                        : declare);
    }

    /** Whether nothing narrower can be declared: for git's fetch by name, at the repository. */
    private static boolean narrowestFor(final Credential held, final ForgeAddress address) {
        final Credential.Scope scope = held.exception();
        final Credential.Instance here =
                Credential.Instance.at(held.instance().adapter(), https(address));
        final String path = held.instance().path();
        return scope != null
                && !scope.functions().isEmpty()
                && held.instance().address().equals(here.address())
                && path != null
                && path.replaceAll("/+$", "").equals(here.path());
    }

    /**
     * What makes the forge's token there to be found.
     *
     * @param command Whether {@code text} is a command, run as it stands with the token on standard
     *     input.
     * @param text The command, or what to change first.
     */
    public record TokenStep(boolean command, String text) {}

    /** An id no declared credential has, so that storing under it replaces none. */
    private static String freeId(final NeedCredentials needs) {
        String id = FORGE_TOKEN_ID;
        for (int next = 2; needs.holds(id); next++) {
            id = FORGE_TOKEN_ID + "-" + next;
        }
        return id;
    }

    private static Credential vaultToken(
            final String id,
            final Credential.Instance instance,
            final Credential.@Nullable Scope scope,
            final Credential.@Nullable Account account) {
        return new Credential(
                id,
                instance,
                scope,
                NeedCredentials.PERSON,
                account,
                "token",
                Map.of(),
                Map.of(),
                Credential.Source.VAULT,
                null,
                null,
                false);
    }

    /**
     * Finds the token an organization owner declared for administering the organization at its
     * forge: making repositories, deploy keys and memberships. Only a credential whose scope names
     * git's {@code admin} function answers: a sign-in token, or one declared for fetching and
     * pushing, never does.
     *
     * @param context The machine.
     * @param address The organization's address.
     * @return The token, or {@code null} for none; {@link #adminMissing} says what to do then.
     */
    public static @Nullable String adminToken(
            final PoreloContext context, final ForgeAddress address) {
        return adminToken(new NeedCredentials(context), context.environment(), address);
    }

    /**
     * The token of {@link #adminToken(PoreloContext, ForgeAddress)}, for the adapter the
     * organization names.
     *
     * @param context The machine.
     * @param organization The organization's address and adapter, as the caller read them.
     * @return The token, or {@code null} for none.
     */
    public static @Nullable String adminToken(
            final PoreloContext context, final OrganizationForge organization) {
        return adminToken(
                new NeedCredentials(context).forOrganization(organization),
                context.environment(),
                organization.address());
    }

    /**
     * The token of {@link #adminToken(PoreloContext, ForgeAddress)}, found through the given
     * credential lookup.
     *
     * @param needs Where the credentials are found.
     * @param environment The person's environment.
     * @param address The organization's address.
     * @return The token, or {@code null}.
     */
    public static @Nullable String adminToken(
            final NeedCredentials needs,
            final UnaryOperator<String> environment,
            final ForgeAddress address) {
        return adminToken(
                found -> {
                    try {
                        return needs.secretOf(found);
                    } catch (org.fuin.porelo.core.credential.CredentialRefusal ex) {
                        return null;
                    }
                },
                url -> needs.gitNaming(url, ADMIN),
                environment,
                address);
    }

    /**
     * The token of {@link #adminToken(PoreloContext, ForgeAddress)}, from what answers git's admin
     * need at the address.
     *
     * @param secrets A vault credential's secret, checked against its record, or {@code null}.
     * @param declared The credential that answers git's admin need at an address, or {@code null}.
     * @param environment The person's environment.
     * @param address The organization's address.
     * @return The token, or {@code null}.
     */
    public static @Nullable String adminToken(
            final java.util.function.Function<Credential, @Nullable VaultEntry> secrets,
            final java.util.function.Function<String, @Nullable Credential> declared,
            final UnaryOperator<String> environment,
            final ForgeAddress address) {
        final Credential found = declared.apply(https(address));
        final Credential.@Nullable Scope scope = found == null ? null : found.exception();
        if (scope == null || !"git".equals(scope.service()) || !scope.functions().contains(ADMIN)) {
            return null;
        }
        return tokenOf(found, secrets, environment, address);
    }

    /**
     * The organization forge's adapter and what each call to it is lent: the instance's address as
     * the credential names it and the token. Never shown with the token.
     *
     * @param adapter The adapter's name, which finds it in the adapter directories.
     * @param access The instance's address and the token lent for each call.
     */
    public record ForgeReach(String adapter, org.fuin.porelo.build.api.ForgeAccess access) {}

    /**
     * Finds how the organization's forge is asked through its adapter, with the token {@link
     * #forgeToken(PoreloContext, ForgeAddress)} selects.
     *
     * @param context The machine.
     * @param organization The organization's address and adapter, as the caller read them.
     * @return The adapter and its access, or {@code null} when no token can be lent.
     * @throws org.fuin.porelo.core.credential.CredentialRefusal When no adapter, or more than one,
     *     answers for the forge's own instance, or the one that answers is at another address.
     */
    public static @Nullable ForgeReach forgeReach(
            final PoreloContext context, final OrganizationForge organization) {
        final NeedCredentials needs = new NeedCredentials(context).forOrganization(organization);
        final ForgeToken token = forgeTokenNamed(context, needs, organization.address());
        return reach(needs, organization.address(), token == null ? null : token.token());
    }

    /**
     * Finds how the organization's forge is asked to administer it through its adapter, with the
     * token {@link #adminToken(PoreloContext, ForgeAddress)} selects.
     *
     * @param context The machine.
     * @param organization The organization's address and adapter, as the caller read them.
     * @return The adapter and its access, or {@code null} when no admin token is declared.
     * @throws org.fuin.porelo.core.credential.CredentialRefusal When no adapter, or more than one,
     *     answers for the forge's own instance, or the one that answers is at another address.
     */
    public static @Nullable ForgeReach adminReach(
            final PoreloContext context, final OrganizationForge organization) {
        final NeedCredentials needs = new NeedCredentials(context).forOrganization(organization);
        return reach(
                needs,
                organization.address(),
                adminToken(needs, context.environment(), organization.address()));
    }

    /**
     * The adapter of the forge's own instance, {@code https://<host>[:<port>]/} exactly: one at
     * another address, or two that answer for it, are refused, so the token goes to no other host.
     *
     * @param needs Where the instances are found.
     * @param address The organization's address.
     * @param token The token selected, or {@code null} for none.
     * @return The adapter and its access, or {@code null} when there is no token.
     */
    static @Nullable ForgeReach reach(
            final NeedCredentials needs, final ForgeAddress address, final @Nullable String token) {
        if (token == null) {
            return null;
        }
        final String origin = instance(address);
        final org.fuin.porelo.core.project.ServiceInstance instance =
                needs.forgeInstance(java.net.URI.create(origin));
        if (!origin.equals(instance.address().toLowerCase(java.util.Locale.ROOT))) {
            throw new org.fuin.porelo.core.credential.CredentialRefusal(
                    "INSTANCE_UNKNOWN",
                    "the forge adapter that answers for " + origin + " is at another address");
        }
        return new ForgeReach(
                instance.adapter(), new org.fuin.porelo.build.api.ForgeAccess(origin, token));
    }

    /**
     * Returns the instance address of the organization's forge: its https origin, host and port.
     *
     * @param address The organization's address.
     * @return {@code https://<host>[:<port>]/}, in lower case.
     */
    public static String instance(final ForgeAddress address) {
        final java.net.URI forge = address.forge();
        // https means 443 when it names no port: one instance, written one way.
        return NeedCredentials.origin(
                java.net.URI.create(
                        "https://"
                                + forge.getHost()
                                + (forge.getPort() == -1 || forge.getPort() == 443
                                        ? ""
                                        : ":" + forge.getPort())
                                + "/"));
    }

    /**
     * Says that no admin token is declared for the organization's forge, and how to declare one.
     *
     * @param address The organization's address.
     * @return The reason, naming the line that declares the token.
     */
    public static String adminMissing(final ForgeAddress address) {
        return "this needs an organization owner's admin token for "
                + address.forge()
                + ", and none is declared (a sign-in token or one for fetching and pushing is not"
                + " one); declare it, the token on standard input: porelo credentials declare --id"
                + " <id> --instance git@"
                + address.forge()
                + "/ --holder PERSON --service git:admin --kind token";
    }

    private static @Nullable String tokenOf(
            final @Nullable Credential found,
            final java.util.function.Function<Credential, @Nullable VaultEntry> secrets,
            final UnaryOperator<String> environment,
            final ForgeAddress address) {
        if (found == null || !isTokenFor(found, address)) {
            return null;
        }
        if (found.source() == Credential.Source.ENVIRONMENT) {
            return blankless(environment.apply(found.location()));
        }
        if (found.source() == Credential.Source.FILE) {
            return blankless(file(Path.of(java.util.Objects.requireNonNull(found.location()))));
        }
        final VaultEntry entry =
                found.source() == Credential.Source.VAULT ? secrets.apply(found) : null;
        return entry == null ? null : blankless(entry.value());
    }

    /** Whether a record is a token, and for the port the address names when it names one. */
    private static boolean isTokenFor(final Credential found, final ForgeAddress address) {
        return "token".equals(found.kind())
                && (address.port() < 0 || namesPort(found.prefix(), address));
    }

    private static @Nullable String blankless(final @Nullable String value) {
        return value == null || value.isBlank() ? null : value.strip();
    }

    private static String https(final ForgeAddress address) {
        final String url = address.url().replaceAll("/+$", "");
        final String repository = url.substring(url.lastIndexOf('/') + 1);
        return address.forge() + "/" + address.organization() + "/" + repository;
    }

    private static @Nullable String file(final Path path) {
        try {
            if (!Files.isRegularFile(path) || Files.size(path) > FILE_LIMIT) {
                return null;
            }
            return Files.readString(path, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            return null;
        }
    }

    /** Whether a declared match names the address's host and port, not the host alone. */
    private static boolean namesPort(final String match, final ForgeAddress address) {
        final int scheme = match.indexOf("://");
        if (scheme < 0) {
            return false;
        }
        final String rest = match.substring(scheme + 3);
        final int slash = rest.indexOf('/');
        final String authority = slash < 0 ? rest : rest.substring(0, slash);
        return authority.equalsIgnoreCase(address.forge().getHost() + ":" + address.port());
    }
}
