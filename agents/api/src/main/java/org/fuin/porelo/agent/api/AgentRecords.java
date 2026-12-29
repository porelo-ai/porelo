package org.fuin.porelo.agent.api;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import org.fuin.porelo.contracts.adapter.agent.ArtifactOwner;
import org.fuin.porelo.contracts.adapter.agent.BuildCommandRequest;
import org.fuin.porelo.contracts.adapter.agent.ContainerSetupAnswer;
import org.fuin.porelo.contracts.adapter.agent.ContainerSetupRequest;
import org.fuin.porelo.contracts.adapter.agent.Definition;
import org.fuin.porelo.contracts.adapter.agent.Dialect;
import org.fuin.porelo.contracts.adapter.agent.EndedAnswer;
import org.fuin.porelo.contracts.adapter.agent.ExtractCredentialAnswer;
import org.fuin.porelo.contracts.adapter.agent.FindAnswer;
import org.fuin.porelo.contracts.adapter.agent.FindingWhat;
import org.fuin.porelo.contracts.adapter.agent.Grant;
import org.fuin.porelo.contracts.adapter.agent.HeadlessAnswer;
import org.fuin.porelo.contracts.adapter.agent.MessagePart;
import org.fuin.porelo.contracts.adapter.agent.Model;
import org.fuin.porelo.contracts.adapter.agent.Provider;
import org.fuin.porelo.contracts.adapter.agent.ProviderEndpoint;
import org.fuin.porelo.contracts.adapter.agent.ScreenRule;
import org.fuin.porelo.contracts.adapter.agent.SignInKind;
import org.fuin.porelo.contracts.adapter.agent.TokenCounts;
import org.fuin.porelo.contracts.adapter.agent.ToolEventsAnswer;
import org.fuin.porelo.contracts.adapter.agent.ToolKind;
import org.fuin.porelo.contracts.adapter.agent.ToolPhase;
import org.fuin.porelo.contracts.base.Fault;
import org.jspecify.annotations.Nullable;

/**
 * Turns the types an agent builds, which check what Porelo does not trust, into the contract's
 * records and back.
 *
 * <p>Both directions sit in this one class: an asymmetry between them is a member that Porelo reads
 * as absent while the agent believes it sent it, which produces behavior nobody declared.
 *
 * <p>A definition is refused as a whole, by the name of the member that is wrong and never by its
 * value. One finding, tool event or end that is out of shape is left out alone.
 */
final class AgentRecords {

    /** Where a definition that crossed the socket came from, as a refusal says it. */
    static final String ORIGIN = "the agent's own description";

    /** Where a definition lies in the answer that carries it. */
    private static final String ANSWERED = "definition.";

    private AgentRecords() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns the refusal of a definition whose members could not be read.
     *
     * @param faults What is wrong with it, at least one.
     * @return The refusal, naming the first member that is wrong and never its value.
     */
    static AgentException refused(final List<Fault> faults) {
        final Fault first = faults.getFirst();
        final String place = first.place();
        return new AgentException(
                ORIGIN
                        + ": "
                        + (place.startsWith(ANSWERED) ? place.substring(ANSWERED.length()) : place)
                        + switch (first.kind()) {
                            case MISSING -> " is missing";
                            case WRONG_TYPE -> " has a value of a wrong type";
                            case NO_SUCH_VALUE -> " has a value it cannot have";
                        });
    }

    /**
     * Returns a definition as the contract carries it.
     *
     * @param definition The definition.
     * @return The record.
     */
    static Definition definition(final AgentDefinition definition) {
        final HeadlessFlags headless = definition.headless();
        final AgentProvider provider = definition.provider();
        final AtRest atRest = definition.atRest();
        final ReadyMarker ready = definition.ready();
        final Waiting waiting = definition.waiting();
        final SessionIds sessionIds = definition.sessionIds();
        final UsageDeclaration usage = definition.usage();
        final LoginFlow loginFlow = definition.loginFlow();
        return Definition.builder()
                .name(definition.name())
                .label(definition.label())
                .binary(definition.binary())
                .gitIdentity(
                        new org.fuin.porelo.contracts.adapter.agent.GitIdentity(
                                definition.gitIdentity().name(), definition.gitIdentity().email()))
                .headless(
                        new org.fuin.porelo.contracts.adapter.agent.HeadlessFlags(
                                headless.promptFlag(),
                                headless.modelFlag(),
                                headless.maxTurnsFlag(),
                                headless.verboseFlag(),
                                headless.outputFormatFlags()))
                .supportsResume(definition.supportsResume())
                .resumeFlag(definition.resumeFlag())
                .openingFlag(definition.openingFlag())
                .tokenEnvironment(definition.tokenEnvironment())
                .packaged(
                        orNull(
                                each(
                                        definition.packaged(),
                                        tree ->
                                                new org.fuin.porelo.contracts.adapter.agent
                                                        .PackagedTree(
                                                        tree.source(), tree.target()))))
                .provider(provider == null ? null : provider(provider))
                .allowedDomains(definition.allowedDomains())
                .refusedDomains(definition.refusedDomains())
                .configDirectory(definition.configDirectory())
                .loginArguments(definition.loginArguments())
                .loginDocumentation(definition.loginDocumentation())
                .loginFlow(
                        loginFlow == null
                                ? null
                                : org.fuin.porelo.contracts.adapter.agent.LoginFlow.of(
                                        loginFlow.value()))
                .subagents(
                        org.fuin.porelo.contracts.adapter.agent.SubagentLimit.of(
                                definition.subagents().value()))
                .sandboxedArguments(definition.sandboxedArguments())
                .instructionArguments(definition.instructionArguments())
                .commitTrailerArguments(definition.commitTrailerArguments())
                .wakeCommand(definition.wakeCommand())
                .models(models(definition.models()))
                .effort(
                        definition.effort().values().isEmpty()
                                ? null
                                : new org.fuin.porelo.contracts.adapter.agent.Effort(
                                        definition.effort().arguments(),
                                        definition.effort().values()))
                .atRest(
                        atRest == null
                                ? null
                                : new org.fuin.porelo.contracts.adapter.agent.AtRest(
                                        atRest.shows(), atRest.lacks()))
                .grants(
                        orNull(
                                each(
                                        definition.grants(),
                                        grant ->
                                                new Grant(
                                                        grant.provider(),
                                                        grant.hosts(),
                                                        grant.owner()))))
                .readyMarker(ready == null ? null : ready.text())
                .readyWithinSeconds(ready == null ? null : longOrNull(ready.withinSeconds()))
                .waiting(waiting == null ? null : waiting(waiting))
                .sessionIds(sessionIds == null ? null : sessionIds(sessionIds))
                .version(definition.version())
                .artifacts(each(definition.artifacts(), AgentRecords::artifact))
                .installAsRoot(definition.installAsRoot())
                .installAsAgent(definition.installAsAgent())
                .usage(usage == null ? null : usage(usage))
                .build();
    }

    /**
     * Reads a definition an agent sent, with the checks a definition of a file passes.
     *
     * @param sent The record.
     * @return The definition; what may be absent and is has its default.
     * @throws AgentException If a member is out of shape, naming it.
     */
    static AgentDefinition definition(final Definition sent) {
        final var headless = sent.headless();
        final var atRest = sent.atRest();
        final var effort = sent.effort();
        final var waiting = sent.waiting();
        final var sessionIds = sent.sessionIds();
        final var usage = sent.usage();
        return new AgentDefinition(
                sent.name(),
                sent.label(),
                sent.binary(),
                new GitIdentity(sent.gitIdentity().name(), sent.gitIdentity().email()),
                new HeadlessFlags(
                        Objects.requireNonNullElse(headless.promptFlag(), ""),
                        headless.modelFlag(),
                        headless.maxTurnsFlag(),
                        headless.verboseFlag(),
                        orEmpty(headless.outputFormatFlags())),
                Boolean.TRUE.equals(sent.supportsResume()),
                sent.resumeFlag(),
                orEmpty(sent.tokenEnvironment()),
                provider(sent.provider()),
                orEmpty(sent.allowedDomains()),
                orEmpty(sent.refusedDomains()),
                sent.version(),
                each(orEmpty(sent.artifacts()), AgentRecords::artifact),
                orEmpty(sent.installAsRoot()),
                orEmpty(sent.installAsAgent()),
                each(
                        orEmpty(sent.packaged()),
                        tree -> new PackagedTree(tree.source(), tree.target())),
                sent.configDirectory(),
                sent.loginArguments(),
                sent.loginDocumentation(),
                orEmpty(sent.sandboxedArguments()),
                sent.readyMarker() == null
                        ? null
                        : new ReadyMarker(
                                sent.readyMarker(),
                                intOrNull(sent.readyWithinSeconds(), "readyWithinSeconds")),
                waiting == null ? null : waiting(waiting),
                sessionIds == null
                        ? null
                        : new SessionIds(
                                fields(sessionIds.record()),
                                sessionIds.key(),
                                sessionIds.directory(),
                                sessionIds.suffix(),
                                fields(sessionIds.fileRecord()),
                                sessionIds.fileKey()),
                orEmpty(sent.instructionArguments()),
                atRest == null
                        ? null
                        : new AtRest(orEmpty(atRest.shows()), orEmpty(atRest.lacks())),
                sent.wakeCommand(),
                each(
                        orEmpty(sent.grants()),
                        grant -> new AgentGrant(grant.provider(), grant.hosts(), grant.owner())),
                sent.loginFlow() == null ? null : LoginFlow.of(sent.loginFlow().text(), ORIGIN),
                // Absent from an adapter that declares none, which can hold only none.
                sent.subagents() == null
                        ? SubagentLimit.OFF
                        : SubagentLimit.of(sent.subagents().text(), ORIGIN),
                sent.openingFlag() == null
                        ? null
                        : AgentDefinitionReader.openingFlag(
                                sent.openingFlag(), "openingFlag", ORIGIN),
                effort == null
                        ? Effort.NONE
                        : new Effort(orEmpty(effort.arguments()), orEmpty(effort.values())),
                models(sent.models()),
                sent.commitTrailerArguments(),
                usage == null ? null : usage(usage));
    }

    private static Provider provider(final AgentProvider provider) {
        final Map<String, Dialect> dialects = new LinkedHashMap<>();
        provider.dialects()
                .forEach(
                        (name, dialect) ->
                                dialects.put(
                                        name,
                                        new Dialect(
                                                Objects.requireNonNull(
                                                        dialect.baseUrlEnvironment(),
                                                        "a dialect names its variable"),
                                                dialect.addsPath())));
        return new Provider(
                provider.dialect(),
                provider.defaultProvider(),
                switch (provider.endpoint()) {
                    case URL -> ProviderEndpoint.URL;
                },
                provider.socketEnvironment(),
                provider.baseUrlEnvironment(),
                provider.addsPath(),
                dialects.isEmpty() ? null : dialects,
                orNull(provider.knows()));
    }

    /** What an agent says about providers, absent when it cannot be redirected. */
    private static @Nullable AgentProvider provider(final @Nullable Provider sent) {
        if (sent == null || sent.dialect() == null) {
            return null;
        }
        final Map<String, AgentProvider.Dialect> dialects = new LinkedHashMap<>();
        orEmpty(sent.dialects())
                .forEach(
                        (name, dialect) ->
                                dialects.put(
                                        name,
                                        new AgentProvider.Dialect(
                                                dialect.baseUrlEnvironment(),
                                                Boolean.TRUE.equals(dialect.addsPath()))));
        return new AgentProvider(
                sent.dialect(),
                sent.default_(),
                ProviderRoute.Endpoint.of(
                        sent.endpoint() == null ? null : sent.endpoint().text(), ORIGIN),
                sent.socketEnvironment(),
                sent.baseUrlEnvironment(),
                Boolean.TRUE.equals(sent.addsPath()),
                dialects,
                orEmpty(sent.knows()));
    }

    private static @Nullable Map<String, List<Model>> models(final AgentModels models) {
        final Map<String, List<Model>> sent = new LinkedHashMap<>();
        models.providers()
                .forEach(
                        (provider, list) ->
                                sent.put(
                                        provider,
                                        each(list, model -> new Model(model.id(), model.name()))));
        return sent.isEmpty() ? null : sent;
    }

    /** The models as the file's reader checks them. */
    private static AgentModels models(final @Nullable Map<String, List<Model>> sent) {
        if (sent == null) {
            return AgentModels.NONE;
        }
        final Map<String, Object> section = new LinkedHashMap<>();
        sent.forEach(
                (provider, list) ->
                        section.put(
                                provider,
                                each(
                                        list,
                                        model -> Map.of("id", model.id(), "name", model.name()))));
        return AgentDefinitionReader.models(Map.of("models", section), ORIGIN);
    }

    private static org.fuin.porelo.contracts.adapter.agent.Waiting waiting(final Waiting waiting) {
        final Waiting.LastMessage last = waiting.lastMessage();
        final Waiting.Part part = last == null ? null : last.part();
        return new org.fuin.porelo.contracts.adapter.agent.Waiting(
                each(waiting.screen(), AgentRecords::rule),
                each(waiting.notItsScreen(), AgentRecords::rule),
                last == null
                        ? null
                        : new org.fuin.porelo.contracts.adapter.agent.LastMessage(
                                fields(last.record()),
                                last.text(),
                                part == null
                                        ? null
                                        : new MessagePart(fields(part.record()), part.text())));
    }

    private static Waiting waiting(final org.fuin.porelo.contracts.adapter.agent.Waiting sent) {
        final var last = sent.lastMessage();
        final MessagePart part = last == null ? null : last.part();
        return new Waiting(
                each(orEmpty(sent.screen()), rule -> rule(rule, "waiting.screen.inLastLines")),
                each(
                        orEmpty(sent.notItsScreen()),
                        rule -> rule(rule, "waiting.notItsScreen.inLastLines")),
                last == null
                        ? null
                        : new Waiting.LastMessage(
                                last.record(),
                                last.text(),
                                part == null
                                        ? null
                                        : new Waiting.Part(part.record(), part.text())));
    }

    private static ScreenRule rule(final Waiting.Rule rule) {
        return new ScreenRule(rule.contains(), longOrNull(rule.lastLines()), rule.waitingFor());
    }

    private static Waiting.Rule rule(final ScreenRule sent, final String place) {
        return new Waiting.Rule(sent.contains(), intOrNull(sent.inLastLines(), place), sent.for_());
    }

    private static org.fuin.porelo.contracts.adapter.agent.SessionIds sessionIds(
            final SessionIds ids) {
        final boolean inFile = !ids.fileRecord().isEmpty();
        return new org.fuin.porelo.contracts.adapter.agent.SessionIds(
                fields(ids.record()),
                ids.key(),
                ids.directory(),
                ids.suffix(),
                inFile ? fields(ids.fileRecord()) : null,
                inFile ? ids.fileKey() : null);
    }

    private static org.fuin.porelo.contracts.adapter.agent.InstallArtifact artifact(
            final InstallArtifact artifact) {
        return new org.fuin.porelo.contracts.adapter.agent.InstallArtifact(
                artifact.url(),
                artifact.sha256(),
                artifact.target(),
                artifact.mode(),
                artifact.unverified(),
                artifact.reason(),
                artifact.license(),
                switch (artifact.owner()) {
                    case ROOT -> ArtifactOwner.ROOT;
                    case AGENT -> ArtifactOwner.AGENT;
                });
    }

    private static InstallArtifact artifact(
            final org.fuin.porelo.contracts.adapter.agent.InstallArtifact sent) {
        return new InstallArtifact(
                sent.url(),
                sent.sha256(),
                sent.target(),
                sent.mode(),
                Boolean.TRUE.equals(sent.unverified()),
                sent.reason(),
                sent.license(),
                InstallArtifact.Owner.of(sent.owner() == null ? null : sent.owner().text()));
    }

    private static org.fuin.porelo.contracts.adapter.agent.UsageDeclaration usage(
            final UsageDeclaration usage) {
        return new org.fuin.porelo.contracts.adapter.agent.UsageDeclaration(
                usage.paths(),
                each(
                        usage.rewrite(),
                        rewrite ->
                                new org.fuin.porelo.contracts.adapter.agent.UsageRewrite(
                                        rewrite.pathSuffix(),
                                        rewrite.whenStream(),
                                        fields(rewrite.set()))),
                usage.headers());
    }

    private static UsageDeclaration usage(
            final org.fuin.porelo.contracts.adapter.agent.UsageDeclaration sent) {
        final List<UsageRewrite> rewrites = new ArrayList<>();
        for (final var rewrite : orEmpty(sent.rewrite())) {
            final Map<String, Object> set = new LinkedHashMap<>();
            for (final Map.Entry<String, @Nullable Object> each : rewrite.set().entrySet()) {
                final Object value = each.getValue();
                if (value == null) {
                    throw new AgentException(
                            ORIGIN + ": usage.rewrite.set names a path and gives it a value");
                }
                set.put(each.getKey(), value);
            }
            rewrites.add(
                    new UsageRewrite(
                            rewrite.pathSuffix(), Boolean.TRUE.equals(rewrite.whenStream()), set));
        }
        return new UsageDeclaration(sent.paths(), rewrites, orEmpty(sent.headers()));
    }

    /**
     * Returns how a run ended as the contract carries it.
     *
     * @param ended The end, or {@code null} for a line that is none.
     * @return The answer.
     */
    static EndedAnswer ended(final @Nullable AgentEnd ended) {
        return new EndedAnswer(
                ended == null
                        ? null
                        : new org.fuin.porelo.contracts.adapter.agent.AgentEnd(
                                ended.finished(),
                                ended.error(),
                                ended.source(),
                                longOrNull(ended.status())));
    }

    /**
     * Reads how a run ended.
     *
     * @param sent The answer.
     * @return The end; {@code null} for a line that is none, and for an end whose status no number
     *     of a status can be.
     */
    static @Nullable AgentEnd ended(final EndedAnswer sent) {
        final var ended = sent.ended();
        if (ended == null || !fitsAnInt(ended.status())) {
            return null;
        }
        final Long status = ended.status();
        return new AgentEnd(
                ended.finished(),
                Objects.requireNonNullElse(ended.error(), ""),
                Objects.requireNonNullElse(ended.source(), AgentEnd.AGENT),
                status == null ? null : status.intValue());
    }

    /**
     * Returns tool events as the contract carries them.
     *
     * @param events The events.
     * @return The answer.
     */
    static ToolEventsAnswer toolEvents(final List<ToolEvent> events) {
        return new ToolEventsAnswer(each(events, AgentRecords::toolEvent));
    }

    private static org.fuin.porelo.contracts.adapter.agent.ToolEvent toolEvent(
            final ToolEvent event) {
        final ToolEvent.Usage usage = event.usage();
        return new org.fuin.porelo.contracts.adapter.agent.ToolEvent(
                event.line(),
                event.id(),
                switch (event.phase()) {
                    case START -> ToolPhase.START;
                    case END -> ToolPhase.END;
                },
                event.tool(),
                ToolKind.of(event.kind().wire()),
                event.command(),
                event.background(),
                event.jobId(),
                event.at(),
                event.name(),
                event.parent(),
                event.durationMs(),
                usage == null
                        ? null
                        : new TokenCounts(
                                usage.input(),
                                usage.cacheRead(),
                                usage.cacheWrite(),
                                usage.output(),
                                usage.reasoning()));
    }

    /**
     * Reads the tool events of a batch of lines.
     *
     * @param sent The answer.
     * @param lines How many lines were asked about.
     * @return The events that name a line of the batch and count nothing below 0, in their order.
     */
    static List<ToolEvent> toolEvents(final ToolEventsAnswer sent, final int lines) {
        final List<ToolEvent> events = new ArrayList<>();
        for (final var event : orEmpty(sent.events())) {
            final TokenCounts usage = event.usage();
            if (event.line() < 0
                    || event.line() >= lines
                    || negative(event.durationMs())
                    || usage != null && negative(usage)) {
                continue;
            }
            events.add(
                    new ToolEvent(
                            (int) event.line(),
                            event.id(),
                            switch (event.phase()) {
                                case START -> ToolEvent.Phase.START;
                                case END -> ToolEvent.Phase.END;
                            },
                            Objects.requireNonNullElse(event.tool(), ""),
                            ToolEvent.Kind.of(event.kind() == null ? null : event.kind().text()),
                            event.command(),
                            Boolean.TRUE.equals(event.background()),
                            event.jobId(),
                            event.at(),
                            event.name(),
                            event.parent(),
                            event.durationMs(),
                            usage == null
                                    ? null
                                    : new ToolEvent.Usage(
                                            usage.input(),
                                            usage.cacheRead(),
                                            usage.cacheWrite(),
                                            usage.output(),
                                            usage.reasoning())));
        }
        return List.copyOf(events);
    }

    private static boolean negative(final TokenCounts usage) {
        return negative(usage.input())
                || negative(usage.cacheRead())
                || negative(usage.cacheWrite())
                || negative(usage.output())
                || negative(usage.reasoning());
    }

    private static boolean negative(final @Nullable Long count) {
        return count != null && count < 0;
    }

    /**
     * Returns findings as the contract carries them.
     *
     * @param findings The findings.
     * @return The answer.
     */
    static FindAnswer findings(final List<Finding> findings) {
        return new FindAnswer(each(findings, AgentRecords::finding));
    }

    private static org.fuin.porelo.contracts.adapter.agent.Finding finding(final Finding finding) {
        final Finding.SignedIn signedIn = finding.signedIn();
        final Finding.Kind kind = finding.kind();
        return new org.fuin.porelo.contracts.adapter.agent.Finding(
                switch (finding.what()) {
                    case CONFIGURATION -> FindingWhat.CONFIGURATION;
                    case SIGN_IN -> FindingWhat.SIGN_IN;
                },
                finding.path(),
                signedIn == null
                        ? null
                        : org.fuin.porelo.contracts.adapter.agent.SignedIn.of(signedIn.name()),
                finding.importable(),
                finding.provider(),
                kind == null ? null : SignInKind.of(kind.name()));
    }

    /**
     * Reads what an agent finds of itself. Of a member the contract does not have nothing is kept:
     * a finding never carries a credential's value.
     *
     * @param sent The answer.
     * @return The findings whose path is usable, in their order.
     */
    static List<Finding> findings(final FindAnswer sent) {
        final List<Finding> findings = new ArrayList<>();
        for (final var finding : orEmpty(sent.findings())) {
            final String path = finding.path();
            if (path != null && !usablePath(path)) {
                continue;
            }
            final String provider = finding.provider();
            final Finding.What what =
                    switch (finding.what()) {
                        case CONFIGURATION -> Finding.What.CONFIGURATION;
                        case SIGN_IN -> Finding.What.SIGN_IN;
                    };
            findings.add(
                    new Finding(
                            what,
                            path,
                            what == Finding.What.SIGN_IN ? signedIn(finding.signedIn()) : null,
                            finding.importable(),
                            provider == null || provider.isBlank() ? null : provider,
                            kind(finding.kind())));
        }
        return List.copyOf(findings);
    }

    private static Finding.SignedIn signedIn(
            final org.fuin.porelo.contracts.adapter.agent.@Nullable SignedIn sent) {
        return switch (sent) {
            case SIGNED_IN -> Finding.SignedIn.SIGNED_IN;
            case NOT_SIGNED_IN -> Finding.SignedIn.NOT_SIGNED_IN;
            case CANNOT_SAY -> Finding.SignedIn.CANNOT_SAY;
            case null -> Finding.SignedIn.CANNOT_SAY;
        };
    }

    private static Finding.@Nullable Kind kind(final @Nullable SignInKind sent) {
        return switch (sent) {
            case SUBSCRIPTION -> Finding.Kind.SUBSCRIPTION;
            case API_KEY -> Finding.Kind.API_KEY;
            case null -> null;
        };
    }

    /**
     * Whether a path may be shown and compared: absolute, at most {@link Finding#LONGEST_PATH}
     * bytes, without a control character and without a parent segment.
     */
    private static boolean usablePath(final String path) {
        return path.startsWith("/")
                && path.getBytes(StandardCharsets.UTF_8).length <= Finding.LONGEST_PATH
                && path.chars().noneMatch(Character::isISOControl)
                && !Arrays.asList(path.split("/")).contains("..");
    }

    /**
     * Returns a credential as the contract carries it.
     *
     * @param credential The credential, or empty when there is none.
     * @return The answer.
     */
    static ExtractCredentialAnswer credential(final Optional<Credential> credential) {
        return credential
                .map(
                        found ->
                                new ExtractCredentialAnswer(
                                        true,
                                        found.type(),
                                        found.secret(),
                                        found.attributes(),
                                        found.provider()))
                .orElseGet(() -> new ExtractCredentialAnswer(false, null, null, null, null));
    }

    /**
     * Reads a credential.
     *
     * @param sent The answer.
     * @return The credential, or empty when the agent found none.
     * @throws AgentException If the agent says it found one and gives no type or no secret.
     */
    static Optional<Credential> credential(final ExtractCredentialAnswer sent) {
        if (!sent.found()) {
            return Optional.empty();
        }
        final String type = sent.type();
        final String secret = sent.secret();
        if (type == null || secret == null) {
            throw new AgentException("this agent found a credential and gave no type or no secret");
        }
        return Optional.of(
                new Credential(type, secret, orEmpty(sent.attributes()), sent.provider()));
    }

    /**
     * Returns what an agent is told about a task as the contract carries it.
     *
     * @param context The context.
     * @return The request.
     */
    static ContainerSetupRequest request(final SetupContext context) {
        return new ContainerSetupRequest(
                context.token(),
                context.credentialType(),
                context.workspace(),
                context.endpoint(),
                context.provider(),
                (long) context.subagents(),
                each(
                        context.mcpServers(),
                        server ->
                                new org.fuin.porelo.contracts.adapter.agent.McpServer(
                                        server.name(), server.address(), server.token())));
    }

    /**
     * Reads the outside MCP servers a task reaches.
     *
     * @param sent The servers, or {@code null} from a Porelo that names none.
     * @return The servers.
     */
    static List<McpServer> mcpServers(
            final @Nullable List<org.fuin.porelo.contracts.adapter.agent.McpServer> sent) {
        return sent == null
                ? List.of()
                : each(
                        sent,
                        server -> new McpServer(server.name(), server.address(), server.token()));
    }

    /**
     * Returns the files a container needs as the contract carries them.
     *
     * @param files The files.
     * @return The answer.
     */
    static ContainerSetupAnswer files(final List<ContainerFile> files) {
        return new ContainerSetupAnswer(
                each(
                        files,
                        file ->
                                new org.fuin.porelo.contracts.adapter.agent.ContainerFile(
                                        file.path(), file.content(), file.ownerOnly())));
    }

    /**
     * Reads the files a container needs.
     *
     * @param sent The answer.
     * @return The files.
     */
    static List<ContainerFile> files(final ContainerSetupAnswer sent) {
        return each(
                sent.files(),
                file -> new ContainerFile(file.path(), file.content(), file.ownerOnly()));
    }

    /**
     * Returns what to run as the contract carries it.
     *
     * @param request What to run.
     * @return The request, an absent value left out. The number of subagents is always sent, 0 too,
     *     so an adapter acts on the task's number and never on a default.
     */
    static BuildCommandRequest request(final RunRequest request) {
        return new BuildCommandRequest(
                request.prompt(),
                request.model(),
                longOrNull(request.maxTurns()),
                request.resumeSession(),
                request.verbose(),
                request.machineReadable(),
                (long) request.subagents());
    }

    /**
     * Returns the flags of an unattended run as the contract carries them.
     *
     * @param flags The flags.
     * @return The answer.
     */
    static HeadlessAnswer headless(final HeadlessFlags flags) {
        return new HeadlessAnswer(
                flags.promptFlag(),
                flags.modelFlag(),
                flags.maxTurnsFlag(),
                flags.verboseFlag(),
                flags.outputFormatFlags());
    }

    /**
     * Returns an answer's usage as the contract carries it.
     *
     * @param usage The usage.
     * @return The record.
     */
    static org.fuin.porelo.contracts.adapter.agent.Usage usage(final AnswerUsage usage) {
        return new org.fuin.porelo.contracts.adapter.agent.Usage(
                usage.format(),
                usage.modelAsked(),
                usage.modelAnswered(),
                usage.input(),
                usage.cacheRead(),
                usage.cacheWrite(),
                usage.output(),
                usage.reasoning(),
                usage.reported(),
                usage.tools(),
                usage.reportedCost(),
                usage.finishReason(),
                usage.complete(),
                usage.error(),
                usage.limitReached(),
                usage.limitResets());
    }

    /**
     * Reads an answer's usage.
     *
     * @param sent The record.
     * @return The usage.
     * @throws IllegalArgumentException If a member is out of its bounds, naming it.
     */
    static AnswerUsage usage(final org.fuin.porelo.contracts.adapter.agent.Usage sent) {
        return new AnswerUsage(
                sent.format(),
                sent.modelAsked(),
                sent.modelAnswered(),
                sent.input(),
                sent.cacheRead(),
                sent.cacheWrite(),
                sent.output(),
                sent.reasoning(),
                sent.reported(),
                sent.tools(),
                sent.reportedCost(),
                sent.finishReason(),
                sent.complete(),
                sent.error(),
                sent.limitReached(),
                sent.limitResets());
    }

    /** A free object's members, as the JSON typed them. */
    private static Map<String, @Nullable Object> fields(final @Nullable Map<String, ?> given) {
        final Map<String, @Nullable Object> fields = new LinkedHashMap<>();
        if (given != null) {
            fields.putAll(given);
        }
        return fields;
    }

    private static @Nullable Long longOrNull(final @Nullable Integer value) {
        return value == null ? null : Long.valueOf(value);
    }

    private static boolean fitsAnInt(final @Nullable Long value) {
        return value == null || value == value.intValue();
    }

    private static @Nullable Integer intOrNull(final @Nullable Long value, final String place) {
        if (!fitsAnInt(value)) {
            throw new AgentException(ORIGIN + ": " + place + " is past what it can hold");
        }
        return value == null ? null : Integer.valueOf(value.intValue());
    }

    private static <A, B> List<B> each(
            final List<A> list, final Function<? super A, ? extends B> turned) {
        final List<B> result = new ArrayList<>();
        for (final A each : list) {
            result.add(turned.apply(each));
        }
        return List.copyOf(result);
    }

    private static <T> @Nullable List<T> orNull(final List<T> list) {
        return list.isEmpty() ? null : list;
    }

    private static <T> List<T> orEmpty(final @Nullable List<T> list) {
        return list == null ? List.of() : list;
    }

    private static <V> Map<String, V> orEmpty(final @Nullable Map<String, V> map) {
        return map == null ? Map.of() : map;
    }
}
