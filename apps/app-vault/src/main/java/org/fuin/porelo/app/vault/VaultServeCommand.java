package org.fuin.porelo.app.vault;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.account.ProjectSource;
import org.fuin.porelo.app.account.RecordLending;
import org.fuin.porelo.app.account.RecordLoan;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.ProviderViews;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.app.kernel.CredentialHeaders;
import org.fuin.porelo.app.model.CredentialLifetime;
import org.fuin.porelo.app.model.LoginCredentials;
import org.fuin.porelo.app.model.ProviderCredentials;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskInventory;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.supervisor.McpGrantJudge;
import org.fuin.porelo.supervisor.SameAccount;
import org.fuin.porelo.supervisor.SupervisorException;
import org.fuin.porelo.supervisor.TokenExchange;
import org.fuin.porelo.supervisor.VaultProxy;
import org.fuin.porelo.vault.PhantomToken;
import org.fuin.porelo.vault.TokenBroker;
import org.fuin.porelo.vault.VaultException;
import org.fuin.porelo.wire.Sidecar;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Serves the vault proxy for one task, on a port of this host's loopback.
 *
 * <p><strong>This process mints the phantom token, not the caller.</strong> The token and the real
 * credential then live in the same place, which is what lets the credential be read per request and
 * never handed to anyone else - including the {@code task start} process that started this one. The
 * minted value is written to {@code --token-file} for the task to inject into the container.
 *
 * <p>Minting also fails fast: {@link TokenBroker#mint} refuses a scope the vault cannot honor, so a
 * missing credential is reported here, before the container starts, rather than surfacing inside
 * the agent as a provider authentication error.
 */
@Command(
        name = "serve",
        mixinStandardHelpOptions = true,
        description = "Serves the credential proxy for one task on a loopback port.")
public class VaultServeCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    private static final String SIDECAR = "sidecar.json";

    @Option(names = "--agent", description = "Agent name recorded with task usage.")
    private @Nullable String agent;

    @Option(names = "--provider-name", description = "Provider of the primary credential.")
    private @Nullable String providerName;

    @Option(
            names = "--provider",
            paramLabel = "<credential>=<name>",
            description = "Provider of another credential; repeatable.")
    private Map<String, String> providers = new java.util.LinkedHashMap<>();

    @Option(
            names = "--usage-file",
            description = "Private JSONL record of this task's generation usage.")
    private @Nullable Path usageFile;

    @Option(
            names = "--port",
            paramLabel = "<n>",
            required = true,
            description =
                    "Port on 127.0.0.1 to listen on; only this account's connections are served."
                            + " Zero picks a free one.")
    private int port;

    @Option(
            names = "--credential",
            paramLabel = "<name>",
            required = true,
            description = "Vault entry to swap in - the provider's name.")
    private String credential;

    @Option(
            names = "--task",
            paramLabel = "<name>",
            description = "Task the token is for. Default: ${DEFAULT-VALUE}")
    private String task = "shell";

    @Option(
            names = "--upstream",
            paramLabel = "<url>",
            required = true,
            description = "Real API endpoint requests are reissued to.")
    private String upstream;

    @Option(
            names = "--auth-header",
            paramLabel = "<name>",
            description = "Header the real credential goes in. Default: ${DEFAULT-VALUE}")
    private String authHeader = "Authorization";

    @Option(
            names = "--auth-prefix",
            paramLabel = "<text>",
            description = "Text before the credential, for example 'Bearer '.")
    private String authPrefix = "";

    @Option(
            names = "--auth-query",
            paramLabel = "<name>",
            description =
                    "Query parameter the key goes in, for a service that takes it in the URL. Then no header carries it.")
    private @Nullable String authQuery;

    @Option(
            names = "--route",
            paramLabel = "<credential>=<upstream>|<header>|<prefix>|<query>",
            description =
                    "Another credential this task holds, and where its requests go: its destination, the"
                            + " header its key goes in, the text before it, and the URL parameter instead of the header"
                            + " (empty for none). Repeatable. Each gets its own token, written to --route-tokens.")
    private Map<String, String> routeSpecs = new java.util.LinkedHashMap<>();

    @Option(
            names = "--task-key",
            paramLabel = "<credential>=<entry>",
            description =
                    "A route's key read from the task's own vault entry, not from a credential a person"
                            + " stored: the key of a task's porelo-mcp. Repeatable.")
    private Map<String, String> taskKeys = new java.util.LinkedHashMap<>();

    @Option(
            names = "--loan",
            paramLabel = "<credential>=<loan>",
            description =
                    "The --credential or --route of this name is lent from a person's credential record"
                            + " for reading alone: the record's id and checksum, its adapter and origin, the service and"
                            + " function it is lent for and where its token goes, separated by '|'. The record is"
                            + " checked before every request. Repeatable.")
    private Map<String, String> loanSpecs = new java.util.LinkedHashMap<>();

    @Option(
            names = "--mcp-server",
            paramLabel = "<name>",
            description =
                    "The --credential or --route of this name is an MCP server outside of Porelo: its"
                            + " messages are read and its calls written to --mcp-journal. With an empty"
                            + " header and no URL parameter it takes no key, and none is attached."
                            + " Repeatable.")
    private java.util.List<String> mcpServers = new java.util.ArrayList<>();

    @Option(
            names = "--mcp-journal",
            paramLabel = "<file>",
            description = "JSONL journal of the tool lists and calls of each --mcp-server.")
    private @Nullable Path mcpJournal;

    @Option(
            names = "--container",
            paramLabel = "<name>",
            description =
                    "The task's container, the name its calls are recorded under. Its start recorded"
                            + " what the task was granted of each --mcp-server; a server without a"
                            + " grant there grants nothing.")
    private @Nullable String container;

    @Option(
            names = "--credential-header",
            paramLabel = "<header>=<setting>",
            description =
                    "A header set on the credential's requests beside its key, filled from that setting of"
                            + " the stored credential. Repeatable. A credential without the setting is refused.")
    private Map<String, String> credentialHeaders = new java.util.LinkedHashMap<>();

    @Option(
            names = "--route-tokens",
            paramLabel = "<dir>",
            description =
                    "Where each --route's token is written, as <credential>.token, owner-only.")
    private @Nullable Path routeTokens;

    @Option(
            names = "--token-file",
            paramLabel = "<file>",
            required = true,
            description = "Writes the minted phantom token here, owner-only.")
    private Path tokenFile;

    @Option(
            names = "--reuse-token",
            description =
                    "Adopts the tokens already in --token-file and --route-tokens instead of"
                            + " minting new ones, for a task being resumed. The files stay as they"
                            + " are; one that is missing or empty ends this.")
    private boolean reuseToken;

    @Option(
            names = "--pid-file",
            paramLabel = "<file>",
            required = true,
            description = "Writes this process's id here, so the poststop hook can reap it.")
    private Path pidFile;

    @Option(
            names = "--hours",
            paramLabel = "<n>",
            description = "How long the token is accepted. Default: ${DEFAULT-VALUE}")
    private int hours = 8;

    @Option(
            names = "--seconds",
            paramLabel = "<n>",
            description = "Stop after this long. Zero means run until killed.")
    private int seconds;

    /** Said without the address, since standard error is the task's {@code vault.log}. */
    private static final String HOLDS_USER_INFORMATION =
            ": the address holds a user name or password, so nothing is served to it; correct the"
                    + " file that declares it and start a new task";

    private PoreloContext context = PoreloContext.UNSET;

    java.util.function.Supplier<org.fuin.porelo.forge.http.Http> tokenHttp =
            () -> VaultAuthorizing.http(context);

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    /**
     * Fills each {@code --credential-header} from the stored credential's settings.
     *
     * <p>Refused rather than sent without: a provider that asks for a header answers a request
     * lacking it as if the credential were wrong.
     *
     * @param entry The credential, or {@code null} when the vault holds none.
     * @param headers Filled with each header and its value.
     * @return What is missing, or {@code null} when every header has its value.
     */
    private @Nullable String headerValues(
            org.fuin.porelo.vault.@Nullable VaultEntry entry, Map<String, String> headers) {
        final String lacking = CredentialHeaders.lacking(entry, credentialHeaders);
        if (lacking != null) {
            return "holds no usable '"
                    + lacking
                    + "'; sign in again with 'porelo vault login <agent>'";
        }
        credentialHeaders.forEach(
                (header, setting) ->
                        headers.put(
                                header,
                                java.util.Objects.requireNonNull(
                                        java.util.Objects.requireNonNull(entry, "checked above")
                                                .settings()
                                                .get(setting),
                                        "checked above")));
        return null;
    }

    /**
     * Reads the record a {@code --credential} names, when it names one, and its secret as bound to
     * the record's present fields.
     *
     * @param name The credential's name: a record's secret name, or a vault entry's.
     * @param err Where a refusal is said.
     * @return The record and its secret, or {@code null} when the name is no record's or none is
     *     readable, which is then said.
     */
    private ProviderCredentials.@Nullable Held recorded(final String name, final PrintWriter err) {
        if (!name.startsWith(VaultNames.CREDENTIAL_PREFIX)) {
            return null;
        }
        final String id = name.substring(VaultNames.CREDENTIAL_PREFIX.length());
        final ProviderCredentials credentials = new ProviderCredentials(context);
        final org.fuin.porelo.core.credential.Credential record =
                context.credentialRegistry().all().stream()
                        .filter(each -> each.id().equals(id))
                        .findFirst()
                        .orElse(null);
        final java.util.Optional<ProviderViews.Lent> lent =
                record == null ? java.util.Optional.empty() : credentials.lend(record);
        if (record != null) {
            final org.fuin.porelo.agent.api.ProviderDirectory.Found declared =
                    context.declaredProviders();
            final String refusal = declared.refusal(record.instance().adapter());
            if (refusal != null) {
                err.println("porelo: credential '" + name + "' is not lent: " + refusal);
                err.flush();
                return null;
            }
            final org.fuin.porelo.agent.api.ProviderDefinition provider =
                    declared.providers().get(record.instance().adapter());
            if (provider == null && providerName == null) {
                // A person's sign-in at a forge can write there: without its loan nothing here says
                // that the task may only read with it.
                err.println(
                        "porelo: credential '"
                                + name
                                + "' belongs to no model provider and nothing says what it is lent"
                                + " for, so it is not lent; start a new task");
                err.flush();
                return null;
            }
            if (provider != null && !ProviderViews.of(provider, record)) {
                err.println(
                        "porelo: credential '"
                                + name
                                + "' is not the credential of provider '"
                                + provider.name()
                                + "' at its upstream, so it is not lent for it");
                err.flush();
                return null;
            }
        }
        if (record != null
                && lent.isEmpty()
                && record.source() == org.fuin.porelo.core.credential.Credential.Source.VAULT
                && context.vault().exists()
                && context.opener().isEmpty()) {
            err.println(
                    "porelo: credential '"
                            + name
                            + "' cannot be read: the vault is locked; run '"
                            + context.vault().unlockCommand()
                            + "'");
            err.flush();
            return null;
        }
        if (record == null || lent.isEmpty()) {
            err.println(
                    "porelo: credential '"
                            + name
                            + "' holds no secret as its record stands; store it again or sign in");
            err.flush();
            return null;
        }
        return new ProviderCredentials.Held(record, ProviderViews.view(record, lent.get()));
    }

    /**
     * Reads every token a resumed task holds, the agent's first. One that is gone is never minted
     * anew: the container keeps the old one, which this broker would then refuse.
     *
     * @param routes The routes' names.
     * @param err Where a token that is missing is said, by its credential's name and file.
     * @return The tokens by file, or {@code null} when one is missing.
     */
    private @Nullable Map<Path, String> heldTokens(
            final java.util.Set<String> routes, final PrintWriter err) {
        final Map<Path, String> names = new java.util.LinkedHashMap<>();
        names.put(tokenFile, credential);
        routes.forEach(name -> names.put(routeTokenFile(name), name));
        final Map<Path, String> held = new java.util.LinkedHashMap<>();
        for (final Map.Entry<Path, String> each : names.entrySet()) {
            final String value = read(each.getKey());
            if (value == null) {
                err.println(
                        "porelo: the token of "
                                + each.getValue()
                                + " is missing in "
                                + each.getKey()
                                + ", and the task still holds the old one");
                err.flush();
                return null;
            }
            held.put(each.getKey(), value);
        }
        return held;
    }

    @Override
    public Integer call() throws Exception {

        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        if (port < 0 || port > 65535) {
            err.println("porelo: --port takes a port number, 0 to 65535");
            err.flush();
            return 2;
        }

        final Map<String, String> credentials = new java.util.LinkedHashMap<>();
        final PhantomToken token;
        final TokenBroker broker;
        final Map<String, VaultProxy.Route> routes = new java.util.LinkedHashMap<>();
        final Map<String, PhantomToken> routeTokenValues = new java.util.LinkedHashMap<>();
        final Map<String, String> headers = new java.util.LinkedHashMap<>();
        final Path runtime = context.paths().xdg().runtime();
        final Map<String, McpGrantJudge> judges;
        final Map<String, RecordLoan> loans;
        final VaultProxy.@Nullable Route lentPrimary;
        try {
            judges = judges();
            loans = loans();
            if (org.fuin.porelo.agent.api.UserInformation.in(upstream)) {
                throw new IllegalArgumentException("--upstream" + HOLDS_USER_INFORMATION);
            }
            // The agent's own destination may be an endpoint on this host too, when a task holds
            // no agent credential: held to the same directory as a route.
            if (org.fuin.porelo.supervisor.UnixUpstream.is(upstream)) {
                org.fuin.porelo.supervisor.UnixUpstream.checked(upstream, runtime);
            }
            routeSpecs.forEach(
                    (name, spec) -> {
                        // The name becomes its token file under --route-tokens.
                        if (!org.fuin.porelo.core.project.CredentialName.allowed(name)) {
                            throw new IllegalArgumentException(
                                    "the route name is no credential name: lower-case letters,"
                                            + " digits, '_' and '-'");
                        }
                        final boolean outside = mcpServers.contains(name);
                        final VaultProxy.Route destination =
                                route(name, spec, runtime, judges.get(name));
                        if (outside) {
                            routes.put(name, destination);
                            return;
                        }
                        final RecordLoan loan = loans.get(name);
                        if (loan != null) {
                            routes.put(name, reading(name, loan, destination));
                            return;
                        }
                        final String provider = providers.get(name);
                        final VaultProxy.Route routed =
                                new VaultProxy.Route(
                                        destination.upstream(),
                                        destination.authHeader(),
                                        destination.authPrefix(),
                                        destination.authQuery(),
                                        destination.headers(),
                                        provider);
                        routes.put(name, taskKeys.containsKey(name) ? routed.ownMcp(name) : routed);
                    });
            for (final String name : mcpServers) {
                if (!name.equals(credential) && !routes.containsKey(name)) {
                    throw new IllegalArgumentException(
                            "an --mcp-server names neither the --credential nor a --route");
                }
            }
            for (final String name : loans.keySet()) {
                if (!name.equals(credential) && !routes.containsKey(name)) {
                    throw new IllegalArgumentException(
                            "a --loan names neither the --credential nor a --route");
                }
            }
            if (loans.containsKey(credential)) {
                lentPrimary =
                        reading(
                                credential,
                                java.util.Objects.requireNonNull(loans.get(credential)),
                                new VaultProxy.Route(upstream, authHeader, authPrefix, authQuery));
            } else {
                lentPrimary = null;
            }
            if (!mcpServers.isEmpty() && mcpJournal == null) {
                throw new IllegalArgumentException("--mcp-server needs --mcp-journal");
            }
        } catch (IllegalArgumentException
                | IllegalStateException
                | org.fuin.porelo.core.credential.CredentialException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 2;
        }
        if (!routes.isEmpty() && routeTokens == null) {
            err.println(
                    "porelo: --route needs --route-tokens, the directory its tokens are written to");
            err.flush();
            return 2;
        }
        // Before the first credential is read: this process holds them all, and a core dump of it,
        // or a debugger of the same user attached, is a copy of each. Process-wide, and kept for
        // its life.
        org.fuin.porelo.core.hardening.ProcessHardening.disableDumping();
        // Before the vault is read, so nothing is minted for a task that cannot be served.
        final Map<Path, String> adopted = reuseToken ? heldTokens(routes.keySet(), err) : Map.of();
        if (adopted == null) {
            return 2;
        }
        // What the proxy routes: the --credential too where its messages are read, or where the
        // task may only read with it.
        final Map<String, VaultProxy.Route> routed = new java.util.LinkedHashMap<>(routes);
        final McpGrantJudge judge = judges.get(credential);
        if (judge != null) {
            routed.put(
                    credential,
                    VaultProxy.Route.mcp(
                            credential, upstream, authHeader, authPrefix, authQuery, judge));
        } else if (taskKeys.containsKey(credential)) {
            routed.put(
                    credential,
                    new VaultProxy.Route(upstream, authHeader, authPrefix, authQuery)
                            .ownMcp(credential));
        } else if (lentPrimary != null) {
            routed.put(credential, lentPrimary);
        }
        final java.util.Set<String> keyless =
                routed.entrySet().stream()
                        .filter(each -> each.getValue().kind() == VaultProxy.Route.Kind.MCP)
                        .filter(each -> each.getValue().authHeader().isBlank())
                        .filter(each -> each.getValue().authQuery() == null)
                        .map(Map.Entry::getKey)
                        .collect(java.util.stream.Collectors.toUnmodifiableSet());
        final Map<String, org.fuin.porelo.vault.oauth.TokenSource> purchases =
                new java.util.LinkedHashMap<>();
        final java.util.Set<String> ungranted = new java.util.LinkedHashSet<>();
        try {
            final Map<String, org.fuin.porelo.vault.VaultEntry> entries =
                    new java.util.LinkedHashMap<>(context.namedCredentials().orElseGet(Map::of));
            // An entry of the same name as a server without a key is another thing, never read.
            entries.keySet().removeAll(keyless);
            // So is one named as the task names a loan: only the loan's own record is lent.
            entries.keySet().removeAll(loans.keySet());
            entries.forEach((key, entry) -> credentials.put(key, entry.value()));
            // So the broker gives it a token; the exchange attaches nothing for it.
            keyless.forEach(name -> credentials.put(name, ""));
            final RecordLending lending = RecordLending.of(context);
            loans.forEach(
                    (name, loan) -> {
                        credentials.put(name, "");
                        purchases.put(name, () -> lent(lending, loan));
                    });
            // A provider's credential is named by its record: its secret is read only as bound to
            // the record's present fields, and is served under the record's name.
            if (!mcpServers.contains(credential)
                    && !loans.containsKey(credential)
                    && context.declaredProviders().isProvider(credential)) {
                err.println(
                        "porelo: '"
                                + credential
                                + "' is a provider, whose credential is a record: serve it as"
                                + " --credential credential/<id>");
                err.flush();
                return 2;
            }
            final RecordsState written = RecordsState.of(context);
            final ProviderCredentials.@Nullable Held recorded = recorded(credential, err);
            if (credential.startsWith(VaultNames.CREDENTIAL_PREFIX) && recorded == null) {
                return 2;
            }
            if (recorded != null) {
                entries.put(credential, recorded.view());
                credentials.put(credential, recorded.view().value());
            }
            if (!taskKeys.isEmpty()) {
                // A task's own entries are hidden from the credentials, so read apart, and only
                // when a route names one.
                final org.fuin.porelo.vault.VaultFile.Opener opener =
                        context.opener()
                                .orElseThrow(
                                        () ->
                                                new VaultException(
                                                        "the vault is locked, so a task's own key"
                                                                + " cannot be read"));
                final String unkeyed =
                        taskKeys(taskKeys, context.vault().read(opener), credentials);
                if (unkeyed != null) {
                    err.println("porelo: " + unkeyed);
                    err.flush();
                    return 2;
                }
            }
            final String lacking = headerValues(entries.get(credential), headers);
            if (lacking != null) {
                err.println("porelo: credential '" + credential + "' " + lacking);
                err.flush();
                return 2;
            }
            // A credential that has to be bought: the broker buys the token here, on the host, and
            // keeps it in memory. What it holds is the client secret, which never leaves this
            // process.
            for (final String name :
                    java.util.stream.Stream.concat(
                                    java.util.stream.Stream.of(credential),
                                    routes.keySet().stream())
                            .toList()) {
                final org.fuin.porelo.vault.VaultEntry entry = entries.get(name);
                if (entry != null && org.fuin.porelo.vault.oauth.Grants.isGrant(entry.type())) {
                    // Grants are hidden from the credentials; this is the one view of them.
                    final org.fuin.porelo.vault.VaultEntry held =
                            context.readableGrants().map(grants -> grants.get(name)).orElse(null);
                    if (held != null && CredentialLifetime.HELD.equals(held.type())) {
                        // A grant whose token never expires: attached as it is, as a key would be,
                        // and never as the entry's own value, which is the client's.
                        credentials.put(name, held.value());
                        continue;
                    }
                    // A grant a person gave once: spent with its refresh token, kept hidden beside
                    // it.
                    final org.fuin.porelo.vault.oauth.TokenSource granted;
                    try {
                        granted = granted(name, entry, err);
                    } catch (IllegalArgumentException ex) {
                        err.println("porelo: credential '" + name + "': " + ex.getMessage());
                        err.flush();
                        return 2;
                    }
                    if (granted != null) {
                        purchases.put(name, granted);
                    } else {
                        ungranted.add(name);
                    }
                    continue;
                }
                if (entry != null
                        && recorded != null
                        && name.equals(credential)
                        && !LoginCredentials.renewable(entry)) {
                    // Nothing here renews it: used until its end, or until another is stored.
                    purchases.put(
                            name,
                            new RecordAsStored(
                                    context,
                                    recorded,
                                    written,
                                    context.vault().unlockCommand(),
                                    java.time.Clock.systemUTC(),
                                    context.limits()));
                    continue;
                }
                if (entry != null && recorded != null && name.equals(credential)) {
                    // An agent's own sign-in, made in a throwaway container and so Porelo's alone:
                    // renewed here, on the host, from the refresh token kept in the record's
                    // secret, when its access token nears its end.
                    if (context.opener().isPresent()) {
                        purchases.put(
                                name,
                                new RecordRenewal(
                                        context,
                                        recorded,
                                        tokenHttp.get(),
                                        java.time.Clock.systemUTC(),
                                        err,
                                        context.limits()));
                    }
                    continue;
                }
                if (entry != null
                        && org.fuin.porelo.vault.oauth.TokenPurchase.KIND.equals(entry.type())) {
                    try {
                        purchases.put(
                                name,
                                new org.fuin.porelo.vault.oauth.TokenPurchase(
                                                org.fuin.porelo.vault.oauth.TokenPurchase.Client.of(
                                                        entry.value(), entry.settings()),
                                                org.fuin.porelo.app.model.EntryService.reached(
                                                        context, name, tokenHttp.get()),
                                                java.time.Clock.systemUTC())
                                        .limitedBy(context.limits()));
                    } catch (IllegalArgumentException ex) {
                        err.println("porelo: credential '" + name + "': " + ex.getMessage());
                        err.flush();
                        return 2;
                    }
                }
            }
            broker = new TokenBroker(() -> credentials);
            // A resumed task holds a token from before, in a container environment that cannot be
            // changed. Minting a new one would look to the agent exactly like a bad credential.
            final String existing = adopted.get(tokenFile);
            token =
                    existing == null
                            ? broker.mint(credential, task, Duration.ofHours(hours))
                            : broker.adopt(existing, credential, task, Duration.ofHours(hours));
            for (final String name : routes.keySet()) {
                final String before = adopted.get(routeTokenFile(name));
                routeTokenValues.put(
                        name,
                        before == null
                                ? broker.mint(name, task, Duration.ofHours(hours))
                                : broker.adopt(before, name, task, Duration.ofHours(hours)));
            }
        } catch (VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }

        // What opening the vault used is garbage now - Argon2id's 64 MiB above all - and a helper
        // that lives as long as its task kept it: 180 MB per task. Collected once, before the proxy
        // serves.
        System.gc();
        final java.util.function.Consumer<String> requests =
                line -> {
                    out.println("request   " + line);
                    out.flush();
                };
        try (UsageAdapter adapter =
                        usageFile == null
                                ? UsageAdapter.open(context, null, err)
                                : UsageAdapter.open(context, agent, err);
                VaultProxy proxy =
                        new VaultProxy(
                                new VaultProxy.Port(port, account(err)),
                                upstream,
                                exchange(
                                        broker,
                                        token,
                                        credentials,
                                        purchases,
                                        ungranted,
                                        keyless,
                                        this::sent,
                                        (scope, state) -> {
                                            final String project =
                                                    new TaskInventory(context).projectOf(task);
                                            AuthorizationsNeeded.raise(
                                                    context,
                                                    scope,
                                                    task,
                                                    project == null ? "" : project,
                                                    state);
                                        }),
                                authHeader,
                                authPrefix,
                                authQuery,
                                headers,
                                routed,
                                requests,
                                org.fuin.porelo.core.net.TrustedCertificates.file(
                                        context.paths().xdg()),
                                usageFile == null
                                        ? null
                                        : new VaultProxy.Usage(
                                                usageFile,
                                                agent,
                                                providerName,
                                                credential,
                                                adapter.declaration(),
                                                adapter.reader(),
                                                context.paths().tasks().usageLimits()),
                                context.limits(),
                                mcpJournal == null
                                        ? null
                                        : new org.fuin.porelo.supervisor.McpJournal(
                                                mcpJournal, java.time.Clock.systemUTC(), requests),
                                org.fuin.porelo.core.process.ServedTask.observer(),
                                org.fuin.porelo.supervisor.McpSpans.of(
                                        container == null ? "" : container,
                                        org.fuin.porelo.core.process.ServedTask.trace()));
                // Closed by a signal too, not only on return: its last answers are still read.
                Teardown closing = Teardown.arm(ending(proxy::close, adapter))) {

            if (!recordedThenPublished(
                    pidFile,
                    () -> {
                        if (reuseToken) {
                            // The task holds these: a write cut off would lose them.
                            return;
                        }
                        // The routes' tokens before the agent's own: the agent's is what a caller
                        // waits for.
                        routeTokenValues.forEach(
                                (name, route) ->
                                        writeOwnerOnly(routeTokenFile(name), route.value(), err));
                        writeOwnerOnly(tokenFile, token.value(), err);
                    },
                    err)) {
                return 70;
            }

            out.println("port      127.0.0.1:" + proxy.port());
            out.println("upstream  " + upstream);
            out.println("scope     " + credential + "/" + task);
            out.println(authQuery == null ? "header    " + authHeader : "query     " + authQuery);
            // The token itself is not printed. It goes in a 0600 file instead, because this
            // process's output is redirected to a log that outlives the task.
            out.println("token     not shown");
            routes.forEach(
                    (name, route) -> out.println("route     " + name + " -> " + route.upstream()));
            out.flush();

            final Thread serving = Thread.ofPlatform().start(proxy);
            if (seconds > 0) {
                serving.join(Duration.ofSeconds(seconds));
            } else {
                serving.join();
            }
            if (!serving.isAlive() && !proxy.closed()) {
                err.println("porelo: a listener failed, so the task's credential proxy ends");
                err.flush();
                return 70;
            }
        } catch (SupervisorException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
        return 0;
    }

    /**
     * Reads each {@code --loan}.
     *
     * @return The loans, by the credential's name.
     * @throws org.fuin.porelo.core.credential.CredentialRefusal When one is not recorded whole.
     */
    private Map<String, RecordLoan> loans() {
        final Map<String, RecordLoan> loans = new java.util.LinkedHashMap<>();
        loanSpecs.forEach((name, written) -> loans.put(name, RecordLoan.read(written)));
        return loans;
    }

    /**
     * Returns the route of a loan, which lets reading requests alone through.
     *
     * @param name The credential's name.
     * @param loan The loan.
     * @param given Where the command sends its requests.
     * @return The route.
     * @throws IllegalArgumentException If that is not the loan's own destination.
     */
    static VaultProxy.Route reading(
            final String name, final RecordLoan loan, final VaultProxy.Route given) {
        final VaultProxy.Route lent =
                VaultProxy.Route.reading(loan.destination(), "Authorization", "Bearer ");
        if (!lent.upstream().equals(given.upstream())
                || !lent.authHeader().equals(given.authHeader())
                || !lent.authPrefix().equals(given.authPrefix())
                || given.authQuery() != null) {
            throw new IllegalArgumentException(
                    "the credential '" + name + "' is lent for another destination");
        }
        return lent;
    }

    /** Asks for a loan's token before one request; what refuses it is said to the task. */
    private static String lent(final RecordLending lending, final RecordLoan loan)
            throws org.fuin.porelo.vault.oauth.TokenPurchase.Refused {
        try {
            return lending.token(loan);
        } catch (final org.fuin.porelo.core.credential.CredentialException | VaultException ex) {
            throw new org.fuin.porelo.vault.oauth.TokenPurchase.Refused(
                    String.valueOf(ex.getMessage()), ex);
        }
    }

    /** The check of who connects to the port, each refusal said in the broker's log. */
    static SameAccount account(PrintWriter err) {
        return SameAccount.ofThisProcess(
                SameAccount.saying(
                        line -> {
                            err.println(line);
                            err.flush();
                        }));
    }

    /**
     * Returns what ends the serving: the proxy first, since its last answers are still read by the
     * adapter, and the telemetry last, which sends the spans both ended.
     *
     * @param proxy Closes the proxy.
     * @param adapter The adapter that reads the answers' usage.
     * @return What to run when this process ends, by a signal too.
     */
    static Runnable ending(Runnable proxy, UsageAdapter adapter) {
        return org.fuin.porelo.core.process.ServedTask.ending(
                () -> {
                    try {
                        proxy.run();
                    } finally {
                        adapter.close();
                    }
                });
    }

    /**
     * Builds the exchange, naming the three outcomes the proxy answers differently.
     *
     * <p>The broker cannot distinguish "token unknown" from "credential gone", because both come
     * back as an empty optional - so the vault is consulted separately to decide which happened.
     * Getting this wrong would tell an operator to restart a task when the real fix is to unlock
     * the vault.
     */
    private static TokenExchange exchange(
            TokenBroker broker,
            PhantomToken token,
            Map<String, String> credentials,
            Map<String, org.fuin.porelo.vault.oauth.TokenSource> purchases,
            java.util.Set<String> ungranted,
            java.util.Set<String> keyless,
            java.util.function.Function<org.fuin.porelo.vault.VaultEntry, TokenExchange.Result>
                    recorded,
            java.util.function.BiConsumer<String, String> needed) {

        // The grant names the credential its token was scoped to, which is what picks the route. A
        // credential that has to be bought is attached as the token bought with it, never as the
        // secret it was bought with.
        return presented ->
                broker.exchange(presented, Instant.now())
                        .<TokenExchange.Result>map(
                                real -> {
                                    final String scope =
                                            broker.issued(presented)
                                                    .map(PhantomToken::scope)
                                                    .orElse(null);
                                    if (scope != null && keyless.contains(scope)) {
                                        return new TokenExchange.Granted(null, scope);
                                    }
                                    if (scope != null && ungranted.contains(scope)) {
                                        // Said as a question, with what answers it, never as a
                                        // wrong key - and asked of a person.
                                        needed.accept(scope, AuthorizationsNeeded.NEVER);
                                        return new TokenExchange.Unavailable(
                                                "nobody has granted '"
                                                        + scope
                                                        + "' yet; a person"
                                                        + " authorizes it once with 'porelo vault authorize "
                                                        + scope
                                                        + "'");
                                    }
                                    final org.fuin.porelo.vault.oauth.TokenSource purchase =
                                            scope == null ? null : purchases.get(scope);
                                    if (purchase == null) {
                                        return new TokenExchange.Granted(real, scope);
                                    }
                                    try {
                                        if (purchase instanceof RecordSource source) {
                                            return recorded.apply(source.entry());
                                        }
                                        return new TokenExchange.Granted(purchase.current(), scope);
                                    } catch (org.fuin.porelo.vault.oauth.TokenPurchase.Ended ex) {
                                        // The grant ended at the service: a person authorizes
                                        // again, and is asked to.
                                        needed.accept(scope, AuthorizationsNeeded.ENDED);
                                        return new TokenExchange.Unavailable(
                                                java.util.Objects.requireNonNullElse(
                                                        ex.getMessage(),
                                                        "the grant is no longer valid"));
                                    } catch (org.fuin.porelo.vault.oauth.TokenPurchase.Refused ex) {
                                        // Said as the authorization server's, not as a wrong key or
                                        // an expired task token.
                                        return new TokenExchange.Unavailable(
                                                java.util.Objects.requireNonNullElse(
                                                        ex.getMessage(),
                                                        "the authorization server did not sell a token"));
                                    }
                                })
                        .orElseGet(
                                () -> {
                                    if (token.matches(presented)
                                            && !credentials.containsKey(token.scope())) {
                                        return new TokenExchange.Unavailable(
                                                "the vault no longer holds a credential for this task");
                                    }
                                    // A token this broker issued that is no longer valid ran out of
                                    // time; anything else was never ours. The agent cannot tell
                                    // those apart, so the proxy does.
                                    return broker.issued(presented)
                                            .filter(issued -> !issued.validAt(Instant.now()))
                                            .<TokenExchange.Result>map(
                                                    issued ->
                                                            new TokenExchange.Expired(
                                                                    issued.expiresAt()))
                                            .orElseGet(TokenExchange.Rejected::new);
                                });
    }

    /** Grants the task's own record with the headers of the same reading, or says what it lacks. */
    private TokenExchange.Result sent(final org.fuin.porelo.vault.VaultEntry read) {
        final Map<String, String> headers = new java.util.LinkedHashMap<>();
        final String lacking = headerValues(read, headers);
        return lacking == null
                ? new TokenExchange.Granted(read.value(), credential, headers)
                : new TokenExchange.Unavailable("credential '" + credential + "' " + lacking);
    }

    /**
     * Returns the purchase for a grant a person gave, or {@code null} when nobody has granted it.
     *
     * @param name The credential.
     * @param entry Its entry: the client and its endpoints.
     * @param err Where a problem is said.
     * @return The purchase, or {@code null}.
     */
    org.fuin.porelo.vault.oauth.@Nullable TokenSource granted(
            String name, org.fuin.porelo.vault.VaultEntry entry, PrintWriter err) {
        final java.util.Optional<org.fuin.porelo.vault.VaultFile.Opener> opener = context.opener();
        if (opener.isEmpty()) {
            return null;
        }
        final org.fuin.porelo.vault.VaultEntry grant =
                context.vault().read(opener.get()).get(TaskSecrets.GRANT_PREFIX + name);
        if (grant == null) {
            return null;
        }
        org.fuin.porelo.vault.oauth.Grants.service(entry.type(), entry.value(), entry.settings());
        return new LoginRenewal(
                name,
                entry,
                context.vault(),
                context::requireOpener,
                org.fuin.porelo.app.model.EntryService.reached(context, name, tokenHttp.get()),
                java.time.Clock.systemUTC(),
                err,
                context.limits());
    }

    private Path routeTokenFile(String name) {
        return java.util.Objects.requireNonNull(routeTokens, "--route-tokens")
                .resolve(name + ".token");
    }

    static @Nullable String read(Path file) {
        try {
            final String value = java.nio.file.Files.readString(file).strip();
            return value.isEmpty() ? null : value;
        } catch (java.io.IOException ex) {
            return null;
        }
    }

    /**
     * Puts each {@code --task-key} route's key among the credentials, from the task's own entry it
     * names.
     *
     * @param wanted Route to entry, as given.
     * @param all Everything the vault holds, a task's own entries included.
     * @param credentials Filled with each route's key.
     * @return {@code null} when every key is there, otherwise what is wrong.
     */
    public static @Nullable String taskKeys(
            Map<String, String> wanted,
            Map<String, org.fuin.porelo.vault.VaultEntry> all,
            Map<String, String> credentials) {
        for (final Map.Entry<String, String> key : wanted.entrySet()) {
            // Only a task's own: a person's credential named here would be handed to any route.
            if (!key.getValue().startsWith(VaultNames.TASK_PREFIX)) {
                return "--task-key "
                        + key.getKey()
                        + " names '"
                        + key.getValue()
                        + "', which is no task's own entry";
            }
            final org.fuin.porelo.vault.VaultEntry entry = all.get(key.getValue());
            if (entry == null) {
                return "the vault holds no key for the route '" + key.getKey() + "'";
            }
            credentials.put(key.getKey(), entry.value());
        }
        return null;
    }

    /**
     * Returns what each MCP server's messages are held to: the grant the task's start recorded,
     * read once, so nothing the task reaches later changes it, and what the project file releases
     * at each message.
     *
     * @return A judge for each {@code --mcp-server}; one the record does not name grants nothing.
     * @throws IllegalArgumentException If there is a server and no container was given.
     * @throws IllegalStateException If the record does not read.
     */
    private Map<String, McpGrantJudge> judges() {
        if (mcpServers.isEmpty()) {
            return Map.of();
        }
        if (container == null) {
            throw new IllegalArgumentException("--mcp-server needs --container");
        }
        final TaskParts parts = RunPlace.recordedParts(context, container);
        final Map<String, ToolRelease> grants = parts == null ? Map.of() : parts.grants();
        final Map<String, McpGrantJudge> judges = new java.util.LinkedHashMap<>();
        for (final String name : mcpServers) {
            final String task = container;
            judges.put(
                    name,
                    new McpGrantJudge(
                            grants.getOrDefault(name, ToolRelease.NOTHING),
                            () -> released(task, name)));
        }
        return judges;
    }

    /**
     * Reads what the project file of a task releases of an MCP server now.
     *
     * @return It, or {@code null} when the project is not known or its file cannot be read.
     */
    private @Nullable ToolRelease released(final String task, final String server) {
        try {
            final Path state = context.paths().tasks().containerState(task).resolve(SIDECAR);
            final Sidecar sidecar =
                    Sidecar.readFrom(
                            Files.exists(state)
                                    ? state
                                    : context.paths().tasks().taskRecord(task).resolve(SIDECAR));
            return ProjectReader.releases(ProjectSource.require(context, sidecar.project()))
                    .releases()
                    .getOrDefault(server, ToolRelease.NOTHING);
        } catch (final IOException | RuntimeException ex) {
            final PrintWriter err = spec.commandLine().getErr();
            err.println(
                    "porelo: the project file cannot be read, so the MCP server "
                            + server
                            + " is refused to the task");
            err.flush();
            return null;
        }
    }

    /**
     * Reads one {@code --route}: {@code <upstream>|<header>|<prefix>|<query>}, the last two
     * possibly empty.
     *
     * @param name The credential.
     * @param spec What was given for it.
     * @param runtime The person's runtime directory, {@code $XDG_RUNTIME_DIR/porelo}, the only
     *     place a {@code unix:} destination may be.
     * @param judge What an MCP server outside of Porelo is held to, which may have no header;
     *     {@code null} for any other destination.
     * @return The route.
     * @throws IllegalArgumentException If it is not four fields with an https destination, or a
     *     {@code unix:} one in the runtime directory, and a header, or the destination holds user
     *     information. No part of what was given is repeated.
     */
    static VaultProxy.Route route(
            String name, String spec, Path runtime, @Nullable McpGrantJudge judge) {
        final boolean mcp = judge != null;
        final String[] fields = spec.split("\\|", -1);
        if (fields.length != 4 || fields[0].isBlank() || !mcp && fields[1].isBlank()) {
            throw new IllegalArgumentException(
                    "--route " + name + " takes four fields: <upstream>|<header>|<prefix>|<query>");
        }
        if (org.fuin.porelo.agent.api.UserInformation.in(fields[0])) {
            throw new IllegalArgumentException("--route " + name + HOLDS_USER_INFORMATION);
        }
        if (!mcp && org.fuin.porelo.supervisor.UnixUpstream.is(fields[0])) {
            // An endpoint on this host: only a socket in the person's own runtime directory.
            org.fuin.porelo.supervisor.UnixUpstream.checked(fields[0], runtime);
        } else if (!fields[0].startsWith("https://")) {
            throw new IllegalArgumentException(
                    "--route " + name + ": the destination must be https");
        }
        final String query = fields[3].isEmpty() ? null : fields[3];
        return judge != null
                ? VaultProxy.Route.mcp(name, fields[0], fields[1], fields[2], query, judge)
                : new VaultProxy.Route(fields[0], fields[1], fields[2], query);
    }

    /**
     * Records this process's pid, and only then publishes its tokens.
     *
     * <p>A start waits for the token and takes the broker for up once it is there: written before
     * the pid, a start that failed in between found no pid to stop it by and left the broker
     * holding the credential. A broker that cannot record its pid publishes nothing.
     *
     * @param pidFile Where the pid goes.
     * @param publish Writes the tokens.
     * @param err Where a pid that could not be written is said.
     * @return Whether the pid was recorded and the tokens published.
     */
    static boolean recordedThenPublished(Path pidFile, Runnable publish, PrintWriter err) {
        try {
            org.fuin.porelo.wire.HelperPid.record(pidFile);
        } catch (java.io.IOException ex) {
            err.println("porelo: cannot write " + pidFile + ": " + ex.getMessage());
            err.flush();
            return false;
        }
        publish.run();
        return true;
    }

    static void writeOwnerOnly(Path file, String content, PrintWriter err) {
        if (file == null) {
            return;
        }
        try {
            java.nio.file.Files.writeString(file, content, java.nio.charset.StandardCharsets.UTF_8);
            java.nio.file.Files.setPosixFilePermissions(
                    file,
                    java.util.Set.of(
                            java.nio.file.attribute.PosixFilePermission.OWNER_READ,
                            java.nio.file.attribute.PosixFilePermission.OWNER_WRITE));
        } catch (java.io.IOException ex) {
            err.println("porelo: cannot write " + file + ": " + ex.getMessage());
            err.flush();
        }
    }

    @Spec private CommandSpec spec;
}
