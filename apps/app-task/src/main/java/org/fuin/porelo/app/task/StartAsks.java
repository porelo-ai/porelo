package org.fuin.porelo.app.task;

import java.net.URI;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.contracts.daemon.common.ParameterValue;
import org.fuin.porelo.contracts.daemon.common.Place;
import org.fuin.porelo.contracts.daemon.common.ToolGrant;
import org.fuin.porelo.contracts.daemon.taskcontrol.CanStartRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * What a {@code Start} and a {@code CanStart} both ask, read alike: the task, its place and its
 * parts, so the check and the start name and refuse them the same way. A value of the contract's
 * type that a start cannot take is refused where the start judges it, by {@link #parts}, {@link
 * #fromLandedAsked}, {@link #goesOnInAsked} and {@link #placeAsked}.
 *
 * @param named The task's name, "" when the call named none.
 * @param projectNamed The project, "" when the call named none.
 * @param repositoryNamed The repository's key or full name, "" when the call named none.
 * @param chosenSources The repositories a new checkout is made of, in the call's order.
 * @param newCheckout Where the new checkout is made, or {@code null}.
 * @param everyRepository Whether the task reads every repository of its project.
 * @param noGate Whether the task works without a gate.
 * @param readOnly Whether the task only reads.
 * @param noAgent Whether the task runs no agent.
 * @param carriesCredentials Whether the call names at least one credential.
 * @param clearanceAsked The clearance, or {@code null}; a check names none.
 * @param values The values handed in, as the project reads them.
 * @param branchAsked The branch, or {@code null} when none or an empty one was sent.
 * @param projectServices Whether the task reaches the project's services, or {@code null}.
 * @param rights The task's rights, or {@code null}.
 * @param toolGrants What the task may call of each service, or {@code null}.
 * @param readLanded The landed work the task reads, not judged, or {@code null}.
 * @param fromLanded The landed work the task starts on, not judged, or {@code null}.
 * @param goesOnIn The pull request the task goes on in, not judged, or {@code null}.
 * @param place Where the task works, not judged, or {@code null}.
 */
public record StartAsks(
        String named,
        String projectNamed,
        String repositoryNamed,
        List<ChosenSource> chosenSources,
        @Nullable NewCheckout newCheckout,
        boolean everyRepository,
        boolean noGate,
        boolean readOnly,
        boolean noAgent,
        boolean carriesCredentials,
        @Nullable String clearanceAsked,
        Map<String, Parameters.Given> values,
        @Nullable String branchAsked,
        @Nullable Boolean projectServices,
        @Nullable Set<Right> rights,
        @Nullable Map<String, ToolRelease> toolGrants,
        @Nullable List<String> readLanded,
        @Nullable LandedBase fromLanded,
        @Nullable String goesOnIn,
        @Nullable Place place) {

    /** Members of an older Start, refused by name rather than ignored. */
    public static final List<String> GONE = List.of("role", "reads", "writeAs");

    /** A full commit, as the gate records one. */
    private static final Pattern COMMIT = Pattern.compile("[0-9a-f]{40}|[0-9a-f]{64}");

    /**
     * Refuses a member the contract's Start no longer has when a call sends it, as {@code null}
     * too, before any other: a caller that sends it expects a meaning the contract does not give
     * it.
     *
     * @param sent The names of the members the call sent.
     * @throws BadRequest Naming the first.
     */
    public static void refuseGone(final Set<String> sent) {
        for (final String member : GONE) {
            if (sent.contains(member)) {
                throw new BadRequest(member);
            }
        }
    }

    /**
     * Takes what a start asks.
     *
     * @param asked The start.
     * @return It.
     * @throws BadRequest Naming {@code sources} for an address that would be read as an option.
     */
    public static StartAsks of(final StartRequest asked) {
        return new StartAsks(
                StartNames.named(asked),
                StartNames.text(asked.project()),
                StartNames.repository(asked),
                sources(asked.sources()),
                checkout(asked.checkout()),
                StartNames.on(asked.allRepositories()),
                StartNames.on(asked.noGate()),
                StartNames.on(asked.readOnly()),
                StartNames.on(asked.noAgent()),
                names(asked.credentials()),
                asked.clearance(),
                values(asked.parameters()),
                StartNames.orNull(asked.branch()),
                asked.projectServices(),
                rights(asked.rights()),
                grants(asked.toolGrants()),
                asked.readLanded(),
                landed(asked.fromLanded()),
                asked.goesOnIn(),
                asked.place());
    }

    /**
     * Takes what a check of a start asks.
     *
     * @param asked The check.
     * @return It.
     * @throws BadRequest Naming {@code sources} for an address that would be read as an option.
     */
    public static StartAsks of(final CanStartRequest asked) {
        return new StartAsks(
                StartNames.text(asked.task()),
                StartNames.text(asked.project()),
                StartNames.text(asked.repository()),
                sources(asked.sources()),
                checkout(asked.checkout()),
                StartNames.on(asked.allRepositories()),
                StartNames.on(asked.noGate()),
                StartNames.on(asked.readOnly()),
                StartNames.on(asked.noAgent()),
                names(asked.credentials()),
                null,
                values(asked.parameters()),
                StartNames.orNull(asked.branch()),
                asked.projectServices(),
                rights(asked.rights()),
                grants(asked.toolGrants()),
                asked.readLanded(),
                landed(asked.fromLanded()),
                asked.goesOnIn(),
                asked.place());
    }

    /**
     * Refuses a check of a start without an agent that names what only an agent or a right uses, as
     * {@link StartAsked#noAgentRefusal} refuses the start.
     *
     * @param asked The check.
     * @throws BadRequest Naming the first such member, the effort before the others.
     */
    public static void refuseBesideNoAgent(final CanStartRequest asked) {
        if (!StartNames.on(asked.noAgent())) {
            return;
        }
        final List<org.fuin.porelo.contracts.daemon.common.Right> rights = asked.rights();
        final Map<String, @Nullable Object> onlyAnAgents = new LinkedHashMap<>();
        onlyAnAgents.put("effort", asked.effort());
        onlyAnAgents.put("agent", asked.agent());
        onlyAnAgents.put("provider", asked.provider());
        onlyAnAgents.put("credentialType", asked.credentialType());
        onlyAnAgents.put("credentials", asked.credentials());
        onlyAnAgents.put("rights", rights == null || rights.isEmpty() ? null : rights);
        final List<String> named = naming(onlyAnAgents);
        if (!named.isEmpty()) {
            throw new BadRequest(named.getFirst());
        }
    }

    /** The members that name something, in their order: false and an empty map name nothing. */
    static List<String> naming(final Map<String, @Nullable Object> members) {
        final List<String> named = new ArrayList<>();
        members.forEach(
                (name, sent) -> {
                    if (sent != null
                            && !Boolean.FALSE.equals(sent)
                            && !(sent instanceof Map<?, ?> map && map.isEmpty())) {
                        named.add(name);
                    }
                });
        return named;
    }

    private static boolean names(final @Nullable Map<String, String> credentials) {
        return credentials != null && !credentials.isEmpty();
    }

    /** The values handed in; a blank origin is the client's. */
    private static Map<String, Parameters.Given> values(
            final @Nullable Map<String, ParameterValue> sent) {
        final Map<String, Parameters.Given> values = new LinkedHashMap<>();
        if (sent != null) {
            sent.forEach(
                    (name, value) ->
                            values.put(
                                    name,
                                    new Parameters.Given(
                                            value.values(),
                                            value.origin().isBlank() ? "client" : value.origin())));
        }
        return values;
    }

    private static @Nullable Set<Right> rights(
            final @Nullable List<org.fuin.porelo.contracts.daemon.common.Right> sent) {
        if (sent == null) {
            return null;
        }
        final Set<Right> rights = EnumSet.noneOf(Right.class);
        for (final org.fuin.porelo.contracts.daemon.common.Right right : sent) {
            rights.add(Right.named(right.text()).orElseThrow(() -> new BadRequest("rights")));
        }
        return rights;
    }

    private static @Nullable Map<String, ToolRelease> grants(final @Nullable List<ToolGrant> sent) {
        if (sent == null) {
            return null;
        }
        final Map<String, ToolRelease> grants = new LinkedHashMap<>();
        for (final ToolGrant grant : sent) {
            final Map<String, Object> members = new LinkedHashMap<>(grant.toDocument());
            members.remove("service");
            try {
                if (grants.put(grant.service(), ToolRelease.of(members)) != null) {
                    throw new BadRequest("toolGrants");
                }
            } catch (IllegalArgumentException ex) {
                // A pattern that is no expression.
                throw new BadRequest("toolGrants");
            }
        }
        return grants;
    }

    private static @Nullable LandedBase landed(
            final org.fuin.porelo.contracts.daemon.taskcontrol.@Nullable LandedBase sent) {
        return sent == null
                ? null
                : new LandedBase(
                        sent.task(),
                        StartNames.orNull(sent.branch()),
                        StartNames.orNull(sent.commit()));
    }

    private static List<ChosenSource> sources(
            final @Nullable List<org.fuin.porelo.contracts.daemon.taskcontrol.ChosenSource> sent) {
        return sent == null
                ? List.of()
                : sent.stream()
                        .map(
                                source ->
                                        new ChosenSource(
                                                address("sources", source.address()),
                                                StartNames.orNull(source.branch()),
                                                StartNames.orNull(source.directory())))
                        .toList();
    }

    private static @Nullable NewCheckout checkout(
            final org.fuin.porelo.contracts.daemon.taskcontrol.@Nullable NewCheckout sent) {
        return sent == null ? null : new NewCheckout(StartNames.orNull(sent.folder()), sent.name());
    }

    /**
     * Returns a text that becomes an argument of another program.
     *
     * @param member The member it was sent in.
     * @param value It, or {@code null}.
     * @return It, "" for none.
     * @throws BadRequest When it would be read there as an option.
     */
    public static String address(final String member, final @Nullable String value) {
        final String text = StartNames.text(value);
        if (text.startsWith("-")) {
            throw new BadRequest(member);
        }
        return text;
    }

    /**
     * Returns the parts the call names.
     *
     * @return Each member named or absent, with its choice of workspace.
     * @throws BadRequest Naming landed work a launch cannot read.
     */
    public TaskParts.Asked parts() {
        return new TaskParts.Asked(
                // Named, and none: a start without an agent holds no right, which Start refuses
                // beside it before this.
                noAgent && rights == null ? EnumSet.noneOf(Right.class) : rights,
                reads(readLandedAsked(), fromLandedAsked()),
                projectServices,
                noGate,
                readOnly,
                everyRepository,
                noAgent,
                toolGrants);
    }

    private @Nullable List<String> readLandedAsked() {
        if (readLanded != null && TaskLaunch.unreadable(readLanded) != null) {
            throw new BadRequest("readLanded");
        }
        return readLanded;
    }

    /**
     * The tasks whose landed work a task reads: those named, and the one whose work it starts on,
     * so it can fetch what that one lands later.
     */
    private static @Nullable List<String> reads(
            final @Nullable List<String> readLanded, final @Nullable LandedBase fromLanded) {
        if (fromLanded == null || readLanded != null && readLanded.contains(fromLanded.task())) {
            return readLanded;
        }
        final List<String> all = new ArrayList<>(readLanded == null ? List.of() : readLanded);
        all.add(fromLanded.task());
        return List.copyOf(all);
    }

    /**
     * Returns the landed work the task starts on.
     *
     * @return It, or {@code null} when the call named none.
     * @throws BadRequest Naming {@code fromLanded} for a task's name or a commit that is none.
     */
    public @Nullable LandedBase fromLandedAsked() {
        if (fromLanded != null
                && (TaskLaunch.unreadable(List.of(fromLanded.task())) != null
                        || fromLanded.commit() != null
                                && !COMMIT.matcher(fromLanded.commit()).matches())) {
            throw new BadRequest("fromLanded");
        }
        return fromLanded;
    }

    /**
     * Returns the open pull request the task goes on in.
     *
     * @return Its address, or {@code null} when the call named none.
     * @throws BadRequest Naming {@code goesOnIn} for an address that is no pull request's.
     */
    public @Nullable String goesOnInAsked() {
        if (goesOnIn != null) {
            try {
                PullRequestRef.of(URI.create(goesOnIn));
            } catch (final IllegalArgumentException ex) {
                throw new BadRequest("goesOnIn");
            }
        }
        return goesOnIn;
    }

    /**
     * Returns the place the call names.
     *
     * @return It, or {@code null} when the call named none.
     * @throws BadRequest Naming {@code place} for one that sets none or several of its members.
     */
    public @Nullable Place placeAsked() {
        if (place != null
                && Stream.of(place.gatePush(), place.pullRequest(), place.ownPullRequest())
                                .filter(Objects::nonNull)
                                .count()
                        != 1) {
            throw new BadRequest("place");
        }
        return place;
    }
}
