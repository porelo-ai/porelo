package org.fuin.porelo.app.vault;

import java.io.IOException;
import java.io.PrintWriter;
import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.fuin.porelo.app.account.CredentialAdapters;
import org.fuin.porelo.app.account.CredentialConfirmation;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.ReviewAdapter;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialIds;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.SignInGrant;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.CredentialRegistry;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.vault.oauth.CodeGrant;
import org.fuin.porelo.vault.oauth.DeviceGrant;
import org.fuin.porelo.vault.oauth.TokenPurchase;
import org.jspecify.annotations.Nullable;

/**
 * Signs a person in at a forge instance and stores what the instance grants as a credential, with
 * the same device and browser grants a model provider's sign-in runs.
 *
 * <p>The instance's adapter says how it grants a token (the review service's optional function
 * {@code sign-in}); this runs that grant, shows the person the code or the address, asks the
 * adapter whose the token is (its optional function {@code account}), and stores the token as a
 * credential of the person at that instance, confirmed by that very answer. Nothing is stored when
 * the grant ends without a token, the instance does not say whose the token is, the account is not
 * the one named, or another credential answers the same need. The token is never printed.
 *
 * <p>Where the instance issues a refresh token, the credential records the client and the address
 * it is renewed at, and the refresh token is a part of its secret; {@link CredentialRenewal} renews
 * it where it is used. Where it issues none, the token is stored as it is, with its end if the
 * instance names one.
 */
final class CredentialSignIn {

    /** The exit code of a sign-in that Porelo's own checks refuse. */
    static final int REFUSED = 65;

    /** The exit code of a grant that ends without a token. */
    static final int NOT_GRANTED = 1;

    /** The exit code of a token that could not be kept. */
    static final int NOT_KEPT = 70;

    /** What stops a sign-in: its words for the person, and the exit code. */
    static final class Stop extends RuntimeException {

        private static final long serialVersionUID = 1L;

        private final int code;

        Stop(final int code, final String message) {
            super(message);
            this.code = code;
        }

        int code() {
            return code;
        }
    }

    /** What the instance's adapter is asked. */
    interface Forge {

        /**
         * Describes the installed adapters.
         *
         * @return Each adapter and what it serves.
         */
        List<ForgeAdapters.Described> described();

        /**
         * Asks an adapter how its instance grants a token.
         *
         * @param adapter The adapter.
         * @param address The instance's address.
         * @param clientId The client id the person's settings name for it, or {@code null}.
         * @return How it grants.
         */
        SignInGrant grant(String adapter, String address, @Nullable String clientId);
    }

    private final PoreloContext context;

    private final Forge forge;

    private final CredentialConfirmation.@Nullable AccountProbe accounts;

    private final org.fuin.porelo.forge.http.Http http;

    /**
     * Gives the declarations that check and store the record the adapters' descriptions they read;
     * as made, they read the installed adapters themselves. Another only in a test.
     */
    java.util.function.UnaryOperator<CredentialDeclarations> reading =
            java.util.function.UnaryOperator.identity();

    /**
     * Constructor for the machine's own adapters, accounts and certificates.
     *
     * @param context The machine.
     */
    CredentialSignIn(final PoreloContext context) {
        this(
                context,
                new Forge() {
                    @Override
                    public List<ForgeAdapters.Described> described() {
                        return CredentialDeclarations.describedAdapters(context);
                    }

                    @Override
                    public SignInGrant grant(
                            final String adapter,
                            final String address,
                            final @Nullable String clientId) {
                        return ReviewAdapter.asking(
                                context, adapter, reader -> reader.signIn(address, clientId));
                    }
                },
                null,
                VaultAuthorizing.http(context));
    }

    /**
     * Constructor with what it asks given, for a test.
     *
     * @param context The machine.
     * @param forge What the instance's adapter is asked.
     * @param accounts What says whose a token is; {@code null} for the instance's own adapter.
     * @param http How the instance's authorization server is reached.
     */
    CredentialSignIn(
            final PoreloContext context,
            final Forge forge,
            final CredentialConfirmation.@Nullable AccountProbe accounts,
            final org.fuin.porelo.forge.http.Http http) {
        this.context = context;
        this.forge = forge;
        this.accounts = accounts;
        this.http = http;
    }

    /**
     * Signs in and stores the credential.
     *
     * @param instance The instance, as {@code ADAPTER@ADDRESS}.
     * @param id The credential's id, or {@code null} to name it {@code <login>-<host>}.
     * @param account The login the token must act as, or {@code null} for whoever signs in.
     * @param out Where the person is shown the code or the address.
     * @param err Where a wrong passphrase is said.
     * @return The credential stored.
     * @throws Stop When nothing was stored, with the words for the person.
     * @throws InterruptedException When interrupted while waiting for the person.
     */
    Credential run(
            final String instance,
            final @Nullable String id,
            final @Nullable String account,
            final PrintWriter out,
            final PrintWriter err)
            throws InterruptedException {
        final Credential.Instance where = instance(instance);
        final @Nullable String expected = expectedAccount(where, id, account);
        final Credential draft = draft(where, pending(id), expected, Map.of(), null);
        // Asked once: every check after it reads these descriptions.
        final List<ForgeAdapters.Described> described = forge.described();
        final SignInGrant grant = grantOf(where, described);
        refuseCollision(draft);
        if (context.openerAsking(false, err).isEmpty()) {
            throw new Stop(
                    REFUSED,
                    "this account's vault is shut or has not been made; unlock it with 'porelo vault"
                            + " unlock' (or make it with 'porelo vault init'), then sign in");
        }
        final DeviceGrant.Outcome outcome = granted(grant, where.adapter(), out);
        final String token =
                java.util.Objects.requireNonNull(outcome.accessToken(), "granted with a token");
        final @Nullable String refresh = outcome.refreshToken();
        final @Nullable Instant ends =
                outcome.expiresIn() == null ? null : Instant.now().plus(outcome.expiresIn());
        final Map<String, String> parameters = new LinkedHashMap<>();
        final Object secret;
        if (refresh != null) {
            parameters.put(
                    Credential.CLIENT_ID, java.util.Objects.requireNonNull(grant.clientId()));
            parameters.put(Credential.TOKEN_URL, grant.tokenUrl());
            final Map<String, String> parts = new LinkedHashMap<>();
            parts.put(CredentialSecrets.TOKEN, token);
            parts.put(CredentialSecrets.REFRESH_TOKEN, refresh);
            if (ends != null) {
                parts.put(CredentialSecrets.EXPIRES_AT, ends.toString());
            }
            secret = parts;
        } else {
            secret = token;
        }
        final @Nullable Instant lasts = refresh == null ? ends : null;
        final Credential asked = draft(where, pending(id), expected, parameters, lasts);
        try {
            final Credential.Account whose = whose(asked, secret);
            return stored(where, id, expected, parameters, lasts, secret, whose, described);
        } catch (final Stop ex) {
            // The grant is done: whatever stops now leaves a token alive at the instance.
            throw new Stop(ex.code(), ex.getMessage() + STAYS_VALID);
        }
    }

    /** What is added to every refusal after the instance granted a token. */
    private static final String STAYS_VALID =
            ". The token the instance granted stays valid there: revoke it among the instance's"
                    + " authorized apps if it is not wanted";

    /**
     * The login a sign-in must be made as: the one named, else the one a credential of the id named
     * holds, which only a sign-in at the same instance, holder and kind replaces.
     */
    private @Nullable String expectedAccount(
            final Credential.Instance where,
            final @Nullable String id,
            final @Nullable String named) {
        if (id == null) {
            return named;
        }
        for (final Credential each : existing()) {
            if (!each.id().equals(id)) {
                continue;
            }
            if (!each.instance().equals(where)
                    || !NeedCredentials.PERSON.equals(each.holder())
                    || !"token".equals(each.kind())) {
                throw new Stop(
                        REFUSED,
                        "the credential '"
                                + id
                                + "' is another instance's, holder's or kind's ("
                                + each.instance().adapter()
                                + "@"
                                + each.instance().address()
                                + ", "
                                + each.holder().kind().toLowerCase(java.util.Locale.ROOT)
                                + ", "
                                + each.kind()
                                + "), so a sign-in does not replace it; choose another --id");
            }
            if (named == null && each.account() != null) {
                return each.account().login();
            }
        }
        return named;
    }

    private Credential stored(
            final Credential.Instance where,
            final @Nullable String id,
            final @Nullable String expected,
            final Map<String, String> parameters,
            final @Nullable Instant lasts,
            final Object secret,
            final Credential.Account whose,
            final List<ForgeAdapters.Described> described) {
        try {
            final CredentialDeclarations declarations =
                    reading.apply(
                            new CredentialDeclarations(context, (credential, value) -> whose));
            // The record is checked against the declarations' own reading of the adapters; one the
            // sign-in was not granted by is never stored.
            if (!java.util.Objects.equals(
                    row(described, where.adapter()),
                    row(declarations.described(), where.adapter()))) {
                throw new Stop(
                        REFUSED,
                        "nothing was stored: the adapter '"
                                + where.adapter()
                                + "' changed while the instance granted the token; sign in again");
            }
            // The id is chosen under the registry's lock the store takes, so none that appears
            // meanwhile is taken twice.
            final CredentialDeclarations.Stored stored =
                    declarations
                            .records()
                            .underRegistryLock(
                                    () -> {
                                        final String named =
                                                id != null
                                                        ? id
                                                        : CredentialIds.fresh(
                                                                whose.login(),
                                                                host(where),
                                                                existing().stream()
                                                                        .map(Credential::id)
                                                                        .collect(
                                                                                Collectors
                                                                                        .toSet()));
                                        return declarations.store(
                                                draft(where, named, expected, parameters, lasts),
                                                secret,
                                                false);
                                    });
            if (!stored.recorded()) {
                throw new Stop(
                        REFUSED,
                        "nothing was stored: "
                                + stored.detail()
                                + (stored.storeCommand().isEmpty()
                                        ? ""
                                        : "; run first: "
                                                + String.join(" ", stored.storeCommand())));
            }
            return stored.record();
        } catch (final CredentialRefusal ex) {
            throw new Stop(REFUSED, "nothing was stored: " + ex.getMessage());
        } catch (final VaultException | IOException | java.io.UncheckedIOException ex) {
            throw new Stop(
                    NOT_KEPT, "the token was granted and could not be kept: " + ex.getMessage());
        }
    }

    /** The instance the person named, refused by name when it is none or is Porelo's own git. */
    private static Credential.Instance instance(final String given) {
        final Credential.Instance where;
        try {
            where = Credential.Instance.parse(given);
        } catch (final CredentialException ex) {
            throw new Stop(64, "--instance: " + ex.getMessage());
        }
        if ("git".equals(where.adapter())) {
            throw new Stop(
                    REFUSED,
                    "git signs nobody in; sign in at the forge's adapter, or store a token made in"
                            + " the forge's page with 'porelo credentials declare'");
        }
        return where;
    }

    /** The row of the adapter named, or {@code null} when none is. */
    private static ForgeAdapters.@Nullable Described row(
            final List<ForgeAdapters.Described> described, final String adapter) {
        return described.stream()
                .filter(each -> each.name().equals(adapter))
                .findFirst()
                .orElse(null);
    }

    /** How the instance grants a token, after every check that needs no sign-in to be made. */
    private SignInGrant grantOf(
            final Credential.Instance where, final List<ForgeAdapters.Described> described) {
        final ForgeAdapters.@Nullable Described row =
                described.stream()
                        .filter(each -> each.name().equals(where.adapter()))
                        .findFirst()
                        .orElse(null);
        if (row == null || row.description() == null) {
            throw new Stop(
                    REFUSED,
                    "no installed adapter is named '" + where.adapter() + "'; " + paste(where));
        }
        if (!row.description().serves("review", "sign-in")) {
            throw new Stop(
                    REFUSED,
                    "the adapter '"
                            + where.adapter()
                            + "' serves no sign-in, so a token is made in the forge's page and"
                            + " pasted: "
                            + paste(where));
        }
        try {
            CredentialAdapters.validate(
                    row.description(), draft(where, pending(null), null, Map.of(), null));
        } catch (final CredentialRefusal ex) {
            throw new Stop(REFUSED, String.valueOf(ex.getMessage()));
        }
        final @Nullable String configured = context.account().signInClients().get(where.address());
        final SignInGrant grant;
        try {
            grant = forge.grant(where.adapter(), where.address(), configured);
        } catch (final ForgeReviewRefused ex) {
            throw new Stop(
                    REFUSED,
                    "the instance at "
                            + where.address()
                            + " did not say how it grants a token ("
                            + ex.getMessage()
                            + ")");
        } catch (final BuildReaderException ex) {
            throw new Stop(
                    REFUSED,
                    "the adapter '"
                            + where.adapter()
                            + "' could not say how "
                            + where.address()
                            + " grants a token: "
                            + ex.getMessage());
        }
        if (grant.clientId() == null) {
            throw new Stop(
                    REFUSED,
                    "no client id is set for "
                            + where.address()
                            + ": an administrator registers an app there once, and its client id"
                            + " goes into the setting sign_in.clients of config.yml in"
                            + " $XDG_CONFIG_HOME/porelo, as '"
                            + where.address()
                            + ": <client id>'");
        }
        return atTheInstance(where, grant);
    }

    /**
     * Refuses a grant whose addresses lie anywhere but at the instance: a forge's authorization and
     * token addresses share its scheme, host and, where it names one, port. Only an instance on
     * this machine's loopback may point at the loopback.
     */
    private static SignInGrant atTheInstance(
            final Credential.Instance where, final SignInGrant grant) {
        final URI instance = URI.create(where.address());
        for (final String address : List.of(grant.authorizationUrl(), grant.tokenUrl())) {
            final URI given = URI.create(address);
            final boolean fits =
                    loopback(instance.getHost())
                            ? loopback(given.getHost())
                            : instance.getScheme().equalsIgnoreCase(given.getScheme())
                                    && String.valueOf(instance.getHost())
                                            .equalsIgnoreCase(given.getHost())
                                    && (instance.getPort() < 0
                                            || instance.getPort() == given.getPort());
            if (!fits) {
                throw new Stop(
                        REFUSED,
                        "the adapter '"
                                + where.adapter()
                                + "' answered "
                                + address
                                + " for the instance "
                                + where.address()
                                + ", which is not at that instance; nothing was started");
            }
        }
        return grant;
    }

    private static boolean loopback(final @Nullable String host) {
        return "127.0.0.1".equals(host)
                || "[::1]".equals(host)
                || "::1".equals(host)
                || "localhost".equals(host);
    }

    private static String paste(final Credential.Instance where) {
        return "make a token in the forge's page and store it with 'porelo credentials declare --id"
                + " <id> --instance "
                + where.adapter()
                + "@"
                + where.address()
                + " --holder PERSON --kind token' (the token on standard input)";
    }

    /** Refuses at once what the store would refuse after the person had signed in for nothing. */
    private void refuseCollision(final Credential draft) {
        for (final Credential each : existing()) {
            if (!each.id().equals(draft.id()) && draft.collides(each)) {
                throw new Stop(
                        REFUSED,
                        "the credential '"
                                + each.id()
                                + "' answers the same need; forget it with 'porelo credentials"
                                + " forget "
                                + each.id()
                                + "', or sign in again with --id "
                                + each.id()
                                + " to replace it");
            }
        }
    }

    private List<Credential> existing() {
        return CredentialRegistry.read(context.paths().vault().credentialRegistry()).all();
    }

    /** Runs the grant: the person is shown the code or the address, and decides. */
    private DeviceGrant.Outcome granted(
            final SignInGrant grant, final String adapter, final PrintWriter out)
            throws InterruptedException {
        final org.fuin.porelo.vault.oauth.OAuthHttp service =
                new org.fuin.porelo.vault.oauth.OAuthHttp(http, adapter);
        final VaultAuthorizing.Flow flow;
        try {
            final Map<String, String> settings = new LinkedHashMap<>();
            settings.put("client_id", java.util.Objects.requireNonNull(grant.clientId()));
            settings.put("token_url", grant.tokenUrl());
            settings.put("scopes", grant.scopes());
            if (grant.kind() == SignInGrant.Kind.DEVICE) {
                settings.put("device_authorization_url", grant.authorizationUrl());
                flow =
                        VaultAuthorizing.device(
                                context, DeviceGrant.Client.of("", settings), service);
            } else {
                settings.put("authorization_url", grant.authorizationUrl());
                flow =
                        VaultAuthorizing.browser(
                                context, CodeGrant.Client.of("-", settings), service);
            }
        } catch (final IllegalArgumentException ex) {
            throw new Stop(REFUSED, "the instance's sign-in cannot be used: " + ex.getMessage());
        }
        try {
            final VaultAuthorizing.Shown started = flow.start();
            final DeviceGrant.Outcome outcome =
                    flow.await(() -> VaultAuthorizing.show(started, out));
            return switch (outcome.state()) {
                case "granted" -> {
                    if (outcome.accessToken() == null) {
                        throw new Stop(
                                NOT_GRANTED, "the instance granted no token; nothing was stored");
                    }
                    yield outcome;
                }
                case "refused" ->
                        throw new Stop(
                                NOT_GRANTED,
                                "the sign-in was refused at the instance"
                                        + (outcome.said().isEmpty() ? "" : "; " + outcome.said())
                                        + "; nothing was stored");
                default ->
                        throw new Stop(
                                NOT_GRANTED,
                                "nobody decided in time; nothing was stored, sign in again when you"
                                        + " can");
            };
        } catch (final TokenPurchase.Refused ex) {
            throw new Stop(NOT_GRANTED, ex.getMessage() + "; nothing was stored");
        }
    }

    /**
     * Asks whose the token is, and refuses what the instance cannot confirm or what is not the
     * account named.
     */
    private Credential.Account whose(final Credential asked, final Object secret) {
        final CredentialConfirmation.AccountProbe probe =
                accounts != null
                        ? accounts
                        : reading.apply(new CredentialDeclarations(context)).confirmation()::asked;
        final Credential.@Nullable Account answer;
        try {
            answer = probe.ask(asked, CredentialSecrets.bind(asked, secret));
        } catch (final CredentialRefusal ex) {
            throw new Stop(
                    REFUSED,
                    "the instance refused the new token; nothing was stored ("
                            + ex.getMessage()
                            + ")");
        }
        if (answer == null) {
            throw new Stop(
                    REFUSED,
                    "the instance did not say whose the new token is, so nothing was stored; its"
                            + " adapter may not serve 'account', or the instance could not be"
                            + " reached");
        }
        if (asked.account() != null && !asked.account().login().equalsIgnoreCase(answer.login())) {
            throw new Stop(
                    REFUSED,
                    "the sign-in was made as '"
                            + answer.login()
                            + "', not as '"
                            + asked.account().login()
                            + "'; nothing was stored. The token stays valid at the instance: revoke"
                            + " it among the instance's authorized apps if it is not wanted");
        }
        return answer;
    }

    private static String host(final Credential.Instance where) {
        return String.valueOf(URI.create(where.address()).getHost());
    }

    private static String pending(final @Nullable String id) {
        return id == null ? "sign-in-pending" : id;
    }

    private static Credential draft(
            final Credential.Instance where,
            final String id,
            final @Nullable String account,
            final Map<String, String> parameters,
            final @Nullable Instant expires) {
        return new Credential(
                id,
                where,
                null,
                NeedCredentials.PERSON,
                account == null ? null : new Credential.Account(null, account),
                "token",
                parameters,
                Map.of(),
                Credential.Source.VAULT,
                null,
                expires == null ? null : expires.toString(),
                false);
    }
}
