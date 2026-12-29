package org.fuin.porelo.agent.api;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/**
 * Reads an {@code agent.yaml} into an {@link AgentDefinition}.
 *
 * <p>Loaded as plain maps and mapped by hand, for the same two reasons as the project reader:
 * binding onto records would need reflection metadata in a native image, and would let a definition
 * name any class on the classpath.
 */
public final class AgentDefinitionReader {

    private AgentDefinitionReader() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Reads a definition from a classpath resource.
     *
     * @param loader Loader of the agent's own module.
     * @param resource Resource path, for example {@code /agent/claude.yaml}.
     * @return The definition.
     * @throws AgentException If the resource is missing or unusable.
     */
    public static AgentDefinition fromResource(Class<?> loader, String resource) {
        try (InputStream in = loader.getResourceAsStream(resource)) {
            if (in == null) {
                throw new AgentException(
                        "No agent definition at " + resource + " in " + loader.getName());
            }
            return read(new InputStreamReader(in, StandardCharsets.UTF_8), resource);
        } catch (IOException ex) {
            throw new AgentException("Cannot read " + resource, ex);
        }
    }

    /**
     * Reads a definition.
     *
     * @param reader Source of the YAML.
     * @param origin Name used in error messages.
     * @return The definition.
     * @throws AgentException If the content does not describe a usable agent.
     */
    public static AgentDefinition read(Reader reader, String origin) {

        final LoaderOptions options = new LoaderOptions();
        options.setAllowDuplicateKeys(false);

        final Object loaded;
        try {
            loaded = new Yaml(new SafeConstructor(options)).load(reader);
        } catch (RuntimeException ex) {
            throw new AgentException("Cannot parse " + origin + ": " + ex.getMessage(), ex);
        }
        if (!(loaded instanceof Map<?, ?> root)) {
            throw new AgentException(origin + " is empty or is not a YAML mapping");
        }

        final Map<?, ?> git = section(root, "git_identity", origin);
        final Map<?, ?> headless = section(root, "headless", origin);
        final Map<?, ?> session = optionalSection(root, "session");
        final Map<?, ?> provider = optionalSection(root, "provider");
        final Map<?, ?> install = optionalSection(root, "install");

        final boolean supportsResume = flag(session, "supports_resume");

        return new AgentDefinition(
                required(root, "name", origin),
                text(root.get("label"), required(root, "name", origin)),
                required(root, "binary", origin),
                new GitIdentity(required(git, "name", origin), required(git, "email", origin)),
                new HeadlessFlags(
                        // Optional: an empty flag is how a definition says the prompt is
                        // positional, which several agents are.
                        text(optional(headless, "prompt_flag")),
                        optional(headless, "model_flag"),
                        optional(headless, "max_turns_flag"),
                        optional(headless, "verbose_flag"),
                        strings(headless.get("output_format_flags"))),
                supportsResume,
                optional(session, "resume_flag"),
                map(provider.get("token_env")),
                agentProvider(provider, origin),
                strings(root.get("allowed_domains")),
                strings(root.get("refused_domains")),
                optional(install, "version"),
                artifacts(install.get("artifacts"), origin),
                strings(install.get("as_root")),
                strings(install.get("as_agent")),
                packaged(install.get("packaged"), origin),
                optional(root, "config_dir"),
                // How this agent logs in, as arguments to its own binary. Null when the section is
                // absent, which is most agents: one whose credential is an API key has nothing to
                // log in to, and Porelo must not guess a verb - hardcoding one agent's would be
                // wrong for every other.
                //
                // An EMPTY list is not the same as absent. An agent whose login is "just run me"
                // declares 'arguments: []', and reading that as "cannot log in" would refuse the
                // commonest shape there is. A section with no 'arguments' key at all declares a
                // flow or grants and no login of its own: run as "just run me", the person signs in
                // and Porelo collects nothing.
                optionalSection(root, "login").get("arguments") != null
                        ? strings(optionalSection(root, "login").get("arguments"))
                        : null,
                // Where that login is described. Optional even when the section is there: an agent
                // may have a login and no page about it, and a missing link is better than one
                // somebody invented.
                root.get("login") == null
                        ? null
                        : optional(optionalSection(root, "login"), "documentation"),
                // What this agent needs to be told so that it stops asking permission for things
                // the container already prevents. Declared because the flag is the agent's own and
                // Porelo must not guess it - but never conditional: inside a task the answer is
                // always yes, which is what the box is for. An agent that needs nothing says
                // nothing and gets nothing added.
                strings(optionalSection(root, "sandboxed").get("arguments")),
                ready(session, origin),
                waiting(session, origin),
                sessionIds(session, origin),
                // How it takes standing instructions from a file: the agent's own flag, which
                // Porelo must not guess. Absent is the common case, and gets nothing added.
                strings(optionalSection(root, "instructions").get("arguments")),
                // What its screen shows at rest, so a message that names it may wake it; absent, it
                // is never typed into.
                session.get("at_rest") instanceof Map<?, ?> rest
                        ? new AtRest(strings(rest.get("shows")), strings(rest.get("lacks")))
                        : null,
                // Its own way to take a line of Porelo's; absent, the line is typed.
                session.get("wake_command") == null
                        ? null
                        : texts(session.get("wake_command"), origin, "session.wake_command"),
                // The OAuth apps it signs in to providers with, which 'porelo vault authorize'
                // grants for it.
                grants(optionalSection(root, "login").get("grants"), origin),
                optionalSection(root, "login").containsKey("flow")
                        ? LoginFlow.of(optionalSection(root, "login").get("flow"), origin)
                        : null,
                subagents(root, origin),
                openingFlag(session, origin),
                effort(root, origin),
                models(root, origin),
                commitTrailer(root, origin),
                usage(root, origin));
    }

    /**
     * Reads {@code usage}: which requests porelo observes for usage and the rewrites that ask a
     * stream for it. Absent, the agent declares none.
     *
     * @param root The whole definition.
     * @param origin Where it was read from, for a refusal.
     * @return The declaration, or {@code null} when none is made.
     * @throws AgentException If the section is malformed.
     */
    static @Nullable UsageDeclaration usage(Map<?, ?> root, String origin) {
        if (root.get("usage") == null) {
            return null;
        }
        if (!(root.get("usage") instanceof Map<?, ?> section)) {
            throw new AgentException(origin + ": usage must be a mapping");
        }
        only(section, List.of("paths", "rewrite", "headers"), origin, "usage");
        final List<String> paths = texts(section.get("paths"), origin, "usage.paths");
        final List<UsageRewrite> rewrites = new ArrayList<>();
        final Object declared = section.get("rewrite");
        if (declared != null && !(declared instanceof List<?>)) {
            throw new AgentException(origin + ": usage.rewrite must be a list");
        }
        if (declared instanceof List<?> list) {
            for (final Object each : list) {
                if (!(each instanceof Map<?, ?> rule)) {
                    throw new AgentException(origin + ": a usage.rewrite entry must be a mapping");
                }
                only(rule, List.of("path_suffix", "when_stream", "set"), origin, "usage.rewrite");
                if (rule.get("when_stream") != null
                        && !(rule.get("when_stream") instanceof Boolean)) {
                    throw new AgentException(
                            origin + ": usage.rewrite.when_stream must be true or false");
                }
                if (!(rule.get("set") instanceof Map<?, ?> set)) {
                    throw new AgentException(origin + ": usage.rewrite.set must be a mapping");
                }
                final Map<String, Object> values = new LinkedHashMap<>();
                set.forEach(
                        (key, value) -> {
                            if (!(key instanceof String path) || value == null) {
                                throw new AgentException(
                                        origin
                                                + ": usage.rewrite.set names a path and gives it a"
                                                + " value");
                            }
                            values.put(path, value);
                        });
                try {
                    rewrites.add(
                            new UsageRewrite(
                                    required(rule, "path_suffix", origin),
                                    Boolean.TRUE.equals(rule.get("when_stream")),
                                    values));
                } catch (AgentException refused) {
                    throw new AgentException(origin + ": " + refused.getMessage());
                }
            }
        }
        try {
            return new UsageDeclaration(
                    paths,
                    rewrites,
                    section.get("headers") == null
                            ? List.of()
                            : texts(section.get("headers"), origin, "usage.headers"));
        } catch (AgentException refused) {
            throw new AgentException(origin + ": " + refused.getMessage());
        }
    }

    /**
     * Reads {@code commit_trailer.arguments}: the command that prints the trailer lines the agent's
     * commits carry. Absent, the agent adds none.
     *
     * @param root The whole definition.
     * @param origin Where it was read from, for a refusal.
     * @return The command, or {@code null} when none is declared.
     * @throws AgentException If the section or its list is malformed.
     */
    private static @Nullable List<String> commitTrailer(Map<?, ?> root, String origin) {
        if (root.get("commit_trailer") == null) {
            return null;
        }
        if (!(root.get("commit_trailer") instanceof Map<?, ?> section)) {
            throw new AgentException(origin + ": commit_trailer must be a mapping");
        }
        only(section, List.of("arguments"), origin, "commit_trailer");
        if (section.get("arguments") == null) {
            return null;
        }
        return texts(section.get("arguments"), origin, "commit_trailer.arguments");
    }

    /**
     * Reads the agent's provider model lists from a file or its own description.
     *
     * @param root The definition.
     * @param origin Where it was read, for the refusal.
     * @return Its models, or {@link AgentModels#NONE} when absent.
     * @throws AgentException If a section or member is malformed.
     */
    static AgentModels models(Map<?, ?> root, String origin) {
        if (!root.containsKey("models")) {
            return AgentModels.NONE;
        }
        if (!(root.get("models") instanceof Map<?, ?> section)) {
            throw new AgentException(origin + ": models must be a mapping");
        }
        if (section.isEmpty()) {
            throw new AgentException(
                    origin + ": models names no provider; leave the section out for none");
        }
        final Map<String, List<AgentModels.Model>> providers = new LinkedHashMap<>();
        for (final var provider : section.entrySet()) {
            final String where = "models." + provider.getKey();
            if (!(provider.getKey() instanceof String name)
                    || !name.matches("[a-z0-9][a-z0-9-]{0,30}")) {
                throw new AgentException(origin + ": " + where + " is not a provider name");
            }
            if (!(provider.getValue() instanceof List<?> list)) {
                throw new AgentException(origin + ": " + where + " must be a non-empty list");
            }
            final List<AgentModels.Model> models = new ArrayList<>();
            for (final Object item : list) {
                if (!(item instanceof Map<?, ?> model)) {
                    throw new AgentException(origin + ": " + where + " model must be a mapping");
                }
                only(model, List.of("id", "name"), origin, where);
                models.add(
                        new AgentModels.Model(
                                modelText(model, "id", origin, where),
                                modelText(model, "name", origin, where)));
            }
            providers.put(name, models);
        }
        try {
            return new AgentModels(providers);
        } catch (AgentException refused) {
            throw new AgentException(origin + ": " + refused.getMessage());
        }
    }

    private static String modelText(Map<?, ?> model, String key, String origin, String where) {
        if (!(model.get(key) instanceof String text)) {
            throw new AgentException(
                    origin
                            + ": "
                            + where
                            + "."
                            + key
                            + " must be text; quote non-text YAML values");
        }
        return text;
    }

    /**
     * Reads {@code effort}: how the agent takes a reasoning effort, and which values. Absent, it
     * takes none.
     *
     * @param root The whole definition.
     * @param origin Where it was read, for the refusal.
     * @return What it declares, or {@link Effort#NONE}.
     * @throws AgentException If the section is malformed.
     */
    static Effort effort(Map<?, ?> root, String origin) {
        if (root.get("effort") == null) {
            return Effort.NONE;
        }
        if (!(root.get("effort") instanceof Map<?, ?> section)) {
            throw new AgentException(origin + ": effort must be a mapping");
        }
        only(section, List.of("arguments", "values"), origin, "effort");
        final List<String> arguments = texts(section.get("arguments"), origin, "effort.arguments");
        final List<String> values = texts(section.get("values"), origin, "effort.values");
        if (arguments.isEmpty() || values.isEmpty()) {
            throw new AgentException(
                    origin + ": effort needs both arguments and values, or no effort section");
        }
        try {
            return new Effort(arguments, values);
        } catch (AgentException refused) {
            throw new AgentException(origin + ": " + refused.getMessage());
        }
    }

    /**
     * Reads {@code subagents}: what the adapter can enforce of the subagents a task allows.
     *
     * <p>Absent is a definition from before it was declared, read as able to hold only none. YAML
     * reads an unquoted {@code off} as {@code false}, which is taken as the same declaration.
     *
     * @param root The whole definition.
     * @param origin Where it was read from, for a refusal.
     * @return What it declares.
     */
    private static SubagentLimit subagents(final Map<?, ?> root, final String origin) {
        if (!root.containsKey("subagents")) {
            return SubagentLimit.OFF;
        }
        final Object value = root.get("subagents");
        return Boolean.FALSE.equals(value) ? SubagentLimit.OFF : SubagentLimit.of(value, origin);
    }

    /**
     * Reads {@code session.opening_flag}: {@code ""} for an opening text taken positionally, or the
     * one argument it follows, which begins with {@code -}.
     *
     * @param session The session section.
     * @param origin Where it was read from, for a refusal.
     * @return The flag, or {@code null} when none is declared.
     */
    private static @Nullable String openingFlag(final Map<?, ?> session, final String origin) {
        if (!session.containsKey("opening_flag")) {
            return null;
        }
        return openingFlag(session.get("opening_flag"), "session.opening_flag", origin);
    }

    /**
     * Takes a declared opening flag, from a file or from an agent's own description.
     *
     * @param value What was declared.
     * @param key The name it was declared under, for a refusal.
     * @param origin Where it was read from, for a refusal.
     * @return The flag: {@code ""}, or one flag beginning with {@code -}.
     */
    static String openingFlag(final @Nullable Object value, final String key, final String origin) {
        if (value instanceof String flag
                && (flag.isEmpty()
                        || flag.startsWith("-")
                                && flag.length() > 1
                                && flag.chars()
                                        .noneMatch(c -> Character.isWhitespace(c) || c == 0))) {
            return flag;
        }
        throw new AgentException(
                origin
                        + ": "
                        + key
                        + " must be \"\" for a positional opening text, or one flag beginning with '-'");
    }

    /**
     * Reads {@code login.grants}: per provider, the client id by host and whose app it is.
     *
     * @param value The section, or {@code null}.
     * @param origin Where it was read from, for a refusal.
     * @return The grants, in the order declared.
     */
    private static List<AgentGrant> grants(final @Nullable Object value, final String origin) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof Map<?, ?> byProvider)) {
            throw new AgentException(
                    origin + ": login.grants must be a mapping of provider to its grant");
        }
        final List<AgentGrant> grants = new java.util.ArrayList<>();
        byProvider.forEach(
                (provider, grant) -> {
                    if (!(grant instanceof Map<?, ?> section)
                            || !(section.get("hosts") instanceof Map<?, ?> hosts)) {
                        throw new AgentException(
                                origin
                                        + ": the grant for '"
                                        + provider
                                        + "' needs 'hosts', the client id by"
                                        + " host");
                    }
                    final Map<String, String> ids = new java.util.LinkedHashMap<>();
                    hosts.forEach((host, id) -> ids.put(String.valueOf(host), String.valueOf(id)));
                    grants.add(
                            new AgentGrant(
                                    String.valueOf(provider), ids, optional(section, "owner")));
                });
        return List.copyOf(grants);
    }

    /**
     * Reads where the agent names its session: {@code session.session_id}.
     *
     * @param session The {@code session} block, empty when there is none.
     * @param origin Name used in error messages.
     * @return The declaration, or {@code null} when none is made.
     */
    private static @Nullable SessionIds sessionIds(Map<?, ?> session, String origin) {
        final Object declared = session.get("session_id");
        if (declared == null) {
            return null;
        }
        if (!(declared instanceof Map<?, ?> ids)) {
            throw new AgentException(origin + ": 'session.session_id' is a mapping");
        }
        only(
                ids,
                List.of("record", "key", "directory", "suffix", "file_record", "file_key"),
                origin,
                "session.session_id");
        try {
            return new SessionIds(
                    fields(ids.get("record")),
                    optional(ids, "key"),
                    optional(ids, "directory"),
                    optional(ids, "suffix"),
                    fields(ids.get("file_record")),
                    optional(ids, "file_key"));
        } catch (AgentException ex) {
            throw new AgentException(origin + ": " + ex.getMessage(), ex);
        }
    }

    /**
     * Reads what waiting for a person looks like in this agent's output: {@code session.waiting}.
     *
     * <p>Absent is an answer of its own, as for the ready marker: an agent that cannot tell
     * declares nothing, and Porelo then says it cannot tell rather than that the agent is not
     * waiting. Every key is named, so a misspelt one is refused rather than read as a rule that
     * never matches.
     *
     * @param session The {@code session} block, empty when there is none.
     * @param origin Name used in error messages.
     * @return The declaration, or {@code null} when none is made.
     */
    private static @Nullable Waiting waiting(Map<?, ?> session, String origin) {
        final Object declared = session.get("waiting");
        if (declared == null) {
            return null;
        }
        if (!(declared instanceof Map<?, ?> waiting)) {
            throw new AgentException(origin + ": 'session.waiting' is a mapping");
        }
        only(
                waiting,
                List.of("screen", "not_its_screen", "last_message"),
                origin,
                "session.waiting");
        try {
            final Map<?, ?> last = optionalSection(waiting, "last_message");
            Waiting.LastMessage lastMessage = null;
            if (waiting.get("last_message") != null) {
                only(
                        last,
                        List.of("record", "text", "part"),
                        origin,
                        "session.waiting.last_message");
                Waiting.Part part = null;
                if (last.get("part") != null) {
                    final Map<?, ?> partOf = optionalSection(last, "part");
                    only(
                            partOf,
                            List.of("record", "text"),
                            origin,
                            "session.waiting.last_message.part");
                    part =
                            new Waiting.Part(
                                    fields(partOf.get("record")), required(partOf, "text", origin));
                }
                lastMessage =
                        new Waiting.LastMessage(
                                fields(last.get("record")), required(last, "text", origin), part);
            }
            return new Waiting(
                    rules(waiting.get("screen"), origin),
                    rules(waiting.get("not_its_screen"), origin),
                    lastMessage);
        } catch (AgentException ex) {
            // A record's own refusal does not know which file it came from; say it.
            final String said = String.valueOf(ex.getMessage());
            throw said.startsWith(origin) ? ex : new AgentException(origin + ": " + said, ex);
        }
    }

    private static List<Waiting.Rule> rules(@Nullable Object declared, String origin) {
        if (declared == null) {
            return List.of();
        }
        if (!(declared instanceof List<?> list)) {
            throw new AgentException(origin + ": waiting rules are a list");
        }
        final List<Waiting.Rule> rules = new ArrayList<>();
        for (final Object each : list) {
            if (!(each instanceof Map<?, ?> rule)) {
                throw new AgentException(
                        origin + ": a waiting rule is a mapping, not '" + each + "'");
            }
            only(rule, List.of("contains", "in_last_lines", "for"), origin, "a waiting rule");
            final Object lines = rule.get("in_last_lines");
            if (lines != null && !(lines instanceof Integer)) {
                throw new AgentException(
                        origin + ": 'in_last_lines' is a number of lines, not '" + lines + "'");
            }
            rules.add(
                    new Waiting.Rule(
                            required(rule, "contains", origin),
                            (Integer) lines,
                            optional(rule, "for")));
        }
        return rules;
    }

    private static void only(Map<?, ?> section, List<String> keys, String origin, String where) {
        for (final Object key : section.keySet()) {
            if (!keys.contains(String.valueOf(key))) {
                throw new AgentException(
                        origin + ": " + where + " takes " + keys + ", not '" + key + "'");
            }
        }
    }

    /**
     * Reads what the agent shows once it has reached work: {@code session.ready_marker}, and how
     * long that may take, {@code session.ready_within_seconds}.
     *
     * <p>Absent is an answer of its own: an agent whose ready screen has no stable text declares
     * nothing, and a check of it then says it cannot tell rather than passing.
     *
     * @param session The {@code session} block, empty when there is none.
     * @param origin Name used in error messages.
     * @return The marker, or {@code null} when none is declared.
     */
    private static @Nullable ReadyMarker ready(Map<?, ?> session, String origin) {
        final String text = optional(session, "ready_marker");
        final Object within = session.get("ready_within_seconds");
        if (text == null || text.isBlank()) {
            if (within != null) {
                throw new AgentException(
                        origin
                                + ": 'ready_within_seconds' bounds a 'ready_marker', and none is declared");
            }
            return null;
        }
        if (within != null && !(within instanceof Integer)) {
            throw new AgentException(
                    origin
                            + ": 'ready_within_seconds' is a number of seconds, not '"
                            + within
                            + "'");
        }
        return new ReadyMarker(text, (Integer) within);
    }

    /**
     * Reads the {@code provider} block.
     *
     * <p>Absent for an agent that cannot be redirected at a proxy. That is a real case rather than
     * an error - it means the agent has to be given its credential directly, which is a decision
     * the operator makes with {@code --credential-type direct}, not something this reader can fix.
     *
     * <p>What is <em>not</em> here any more is the provider's own half: upstream, header, prefix
     * and path. Those are declared once, in the provider's own file, and an agent that restated
     * them would be free to disagree with the agent next to it about the same provider.
     *
     * @param provider The provider block.
     * @param origin Where the definition came from, for error messages.
     * @return What the agent says about providers, or {@code null} when it declares none.
     */
    @Nullable
    private static AgentProvider agentProvider(Map<?, ?> provider, String origin) {
        if (provider.isEmpty()) {
            return null;
        }
        final String dialect = optional(provider, "dialect");
        if (dialect == null) {
            // A block with only 'token_env' describes an agent that takes its credential directly
            // and is not brokered at all - a real case, not a mistake. But a block that says how to
            // point the agent somewhere and then omits the dialect is a mistake, and a silent one,
            // so it is named.
            for (final String key :
                    List.of(
                            "endpoint",
                            "socket_env",
                            "base_url_env",
                            "adds_path",
                            "default",
                            "dialects",
                            "knows")) {
                if (provider.get(key) != null) {
                    throw new AgentException(
                            origin
                                    + ": 'provider."
                                    + key
                                    + "' is set, so the"
                                    + " block must also name the 'dialect' the agent speaks, or 'native'");
                }
            }
            return null;
        }
        final String baseUrl = optional(provider, "base_url_env");
        return new AgentProvider(
                dialect,
                optional(provider, "default"),
                ProviderRoute.Endpoint.of(optional(provider, "endpoint"), origin),
                optional(provider, "socket_env"),
                baseUrl,
                addsPath(provider.get("adds_path"), baseUrl, origin),
                dialects(provider.get("dialects"), dialect, baseUrl, origin),
                knows(provider.get("knows"), origin));
    }

    /**
     * Reads {@code provider.knows}: the providers a {@code native} agent recognizes by name.
     *
     * <p>A list only. A single word is refused rather than read as one name, so that a word with a
     * meaning of its own can be given one later without an agent having relied on it as a name.
     *
     * @param declared The value, or {@code null} when absent.
     * @param origin Where the definition came from, for error messages.
     * @return The names, empty when absent.
     */
    private static List<String> knows(final @Nullable Object declared, final String origin) {
        if (declared == null) {
            return List.of();
        }
        if (!(declared instanceof List<?> names)) {
            throw new AgentException(
                    origin + ": 'provider.knows' must be a list of provider names");
        }
        final List<String> result = new ArrayList<>();
        for (final Object name : names) {
            if (!(name instanceof String text) || text.isBlank()) {
                throw new AgentException(
                        origin + ": 'provider.knows' lists '" + name + "', which is not a name");
            }
            result.add(text);
        }
        return List.copyOf(result);
    }

    private static Map<String, AgentProvider.Dialect> dialects(
            final @Nullable Object declared,
            final String ownDialect,
            final @Nullable String ownBaseUrl,
            final String origin) {
        if (declared == null) {
            return Map.of();
        }
        if (!(declared instanceof Map<?, ?> map)) {
            throw new AgentException(origin + ": 'provider.dialects' must be a mapping");
        }
        final Map<String, AgentProvider.Dialect> result = new LinkedHashMap<>();
        final Map<String, String> variables = new LinkedHashMap<>();
        if (ownBaseUrl != null && !ownBaseUrl.isBlank()) {
            variables.put(ownBaseUrl, ownDialect);
        }
        for (final Map.Entry<?, ?> entry : map.entrySet()) {
            final String name = String.valueOf(entry.getKey());
            if (name.isBlank()) {
                throw new AgentException(
                        origin + ": 'provider.dialects' key must be a non-empty string");
            }
            if (name.equals(ownDialect)) {
                throw new AgentException(
                        origin
                                + ": 'provider.dialects' lists '"
                                + name
                                + "' again, which is already 'provider.dialect'");
            }
            if (!(entry.getValue() instanceof Map<?, ?> settings)) {
                throw new AgentException(
                        origin + ": 'provider.dialects." + name + "' must be a mapping");
            }
            final String baseUrl =
                    required(
                            settings, "base_url_env", origin + " (provider.dialects." + name + ")");
            final String previous = variables.put(baseUrl, name);
            if (previous != null) {
                throw new AgentException(
                        origin
                                + ": 'base_url_env' '"
                                + baseUrl
                                + "' is named for two dialects ('"
                                + previous
                                + "' and '"
                                + name
                                + "')");
            }
            result.put(
                    name,
                    new AgentProvider.Dialect(
                            baseUrl, addsPath(settings.get("adds_path"), baseUrl, origin)));
        }
        return java.util.Collections.unmodifiableMap(result);
    }

    private static boolean addsPath(
            final @Nullable Object declared, final @Nullable String baseUrl, final String origin) {
        if (declared == null) {
            return false;
        }
        if (!(declared instanceof Boolean adds)) {
            throw new AgentException(
                    origin + ": 'provider.adds_path' is a boolean, not '" + declared + "'");
        }
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new AgentException(
                    origin + ": 'provider.adds_path' needs 'provider.base_url_env' beside it");
        }
        return adds;
    }

    private static String text(@Nullable String value) {
        return value == null ? "" : value;
    }

    private static List<PackagedTree> packaged(@Nullable Object value, String origin) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new AgentException(origin + ": 'install.packaged' must be a list");
        }
        final List<PackagedTree> result = new ArrayList<>();
        for (final Object element : list) {
            if (!(element instanceof Map<?, ?> entry)) {
                throw new AgentException(origin + ": each 'install.packaged' entry must be a map");
            }
            result.add(
                    new PackagedTree(
                            required(entry, "source", origin), required(entry, "target", origin)));
        }
        return List.copyOf(result);
    }

    private static List<InstallArtifact> artifacts(@Nullable Object value, String origin) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> list)) {
            throw new AgentException(origin + ": 'install.artifacts' must be a list");
        }
        final List<InstallArtifact> result = new ArrayList<>();
        for (final Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw new AgentException(origin + ": each install artifact must be a mapping");
            }
            result.add(
                    new InstallArtifact(
                            required(map, "url", origin),
                            optional(map, "sha256"),
                            required(map, "target", origin),
                            mode(map.get("mode"), origin),
                            Boolean.TRUE.equals(map.get("unverified")),
                            optional(map, "reason"),
                            optional(map, "license"),
                            InstallArtifact.Owner.of(optional(map, "owner"))));
        }
        return List.copyOf(result);
    }

    /**
     * Reads an artifact's mode, which must be written as a string.
     *
     * <p>{@code mode: 0644} is the number 420 to YAML, and the file was installed as 0420; {@code
     * 0755} became 493 and was refused in words that did not say why.
     */
    private static String mode(final @Nullable Object mode, final String origin) {
        if (mode == null) {
            return "0755";
        }
        if (!(mode instanceof String said)) {
            throw new AgentException(
                    origin
                            + ": an install artifact's mode must be a string, as in mode: '0644' -"
                            + " written as a number YAML reads it in octal, and "
                            + mode
                            + " is not what was meant");
        }
        return said;
    }

    private static Map<?, ?> section(Map<?, ?> root, String name, String origin) {
        final Object value = root.get(name);
        if (!(value instanceof Map<?, ?> map)) {
            throw new AgentException(origin + " has no '" + name + "' section");
        }
        return map;
    }

    private static Map<?, ?> optionalSection(Map<?, ?> root, String name) {
        return root.get(name) instanceof Map<?, ?> map ? map : Map.of();
    }

    private static String required(Map<?, ?> section, String key, String origin) {
        final Object value = section.get(key);
        if (value == null || String.valueOf(value).isBlank()) {
            throw new AgentException(origin + ": '" + key + "' is required");
        }
        return String.valueOf(value);
    }

    @Nullable
    private static String optional(Map<?, ?> section, String key) {
        final Object value = section.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static String text(@Nullable Object value, String fallback) {
        return value == null ? fallback : String.valueOf(value);
    }

    private static boolean flag(Map<?, ?> section, String key) {
        return Boolean.TRUE.equals(section.get(key));
    }

    /**
     * Reads a list whose every item must be text as the file wrote it. YAML reads a bare {@code
     * off}, {@code on}, {@code yes} or {@code no} as a boolean, and a bare number as a number;
     * taken as text, {@code off} would become {@code false}. Such an item is refused, naming the
     * quotes.
     */
    private static List<String> texts(@Nullable Object value, String origin, String where) {
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> items)) {
            throw new AgentException(origin + ": " + where + " must be a list");
        }
        final List<String> texts = new java.util.ArrayList<>();
        for (final Object item : items) {
            if (!(item instanceof String text)) {
                throw new AgentException(
                        origin
                                + ": "
                                + where
                                + " holds "
                                + item
                                + ", which YAML read as no text; quote it (\"off\", \"on\")");
            }
            texts.add(text);
        }
        return List.copyOf(texts);
    }

    private static List<String> strings(@Nullable Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof String single) {
            // A YAML block scalar is one string holding several lines. Splitting it here means an
            // install fragment can be written as a readable block rather than a list of lines.
            return single.lines()
                    .filter(line -> !line.isBlank())
                    .map(String::stripTrailing)
                    .toList();
        }
        if (!(value instanceof List<?> list)) {
            throw new AgentException(
                    "Expected a list but found " + value.getClass().getSimpleName());
        }
        final List<String> result = new ArrayList<>();
        list.forEach(item -> result.add(String.valueOf(item)));
        return List.copyOf(result);
    }

    /** A record match's fields with their values as YAML typed them, for the match to check. */
    private static Map<String, @Nullable Object> fields(@Nullable Object value) {
        if (value == null) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> source)) {
            throw new AgentException(
                    "Expected a mapping but found " + value.getClass().getSimpleName());
        }
        final Map<String, @Nullable Object> result = new LinkedHashMap<>();
        source.forEach((key, item) -> result.put(String.valueOf(key), item));
        return result;
    }

    private static Map<String, String> map(@Nullable Object value) {
        if (value == null) {
            return Map.of();
        }
        if (!(value instanceof Map<?, ?> source)) {
            throw new AgentException(
                    "Expected a mapping but found " + value.getClass().getSimpleName());
        }
        final Map<String, String> result = new LinkedHashMap<>();
        source.forEach((key, item) -> result.put(String.valueOf(key), String.valueOf(item)));
        return Map.copyOf(result);
    }
}
