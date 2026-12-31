package org.fuin.porelo.app.task;

import static org.fuin.porelo.app.task.StartNames.on;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.agent.api.SubagentLimit;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.kernel.ConversationName;
import org.fuin.porelo.app.model.RunLimit;
import org.fuin.porelo.app.taskstate.HostDirectories;
import org.fuin.porelo.contracts.daemon.taskcontrol.Mode;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.core.project.ShortName;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Start} asks, judged: the one input a start's launch request is built from.
 * Taking it refuses a value its member can never have; one the start refuses in its own words, or
 * only where it uses it, is judged by the method that gives it.
 */
public final class StartAsked {

    private final StartRequest request;

    private final StartAsks asks;

    private StartAsked(final StartRequest request, final StartAsks asks) {
        this.request = request;
        this.asks = asks;
    }

    /**
     * Takes a start.
     *
     * @param request What the call sent.
     * @return It.
     * @throws BadRequest Naming a whole number that is no int, or an address that would be read as
     *     an option, or a directory of this machine that is no absolute path the container runtime
     *     takes.
     */
    public static StartAsked of(final StartRequest request) {
        whole("tokenHours", request.tokenHours());
        StartAsks.address("upstream", request.upstream());
        whole("maxTurns", request.maxTurns());
        final String directory = request.hostDirectory();
        if (directory != null
                && (!directory.startsWith("/") || HostDirectories.unmountable(directory))) {
            throw new BadRequest("hostDirectory");
        }
        return new StartAsked(request, StartAsks.of(request));
    }

    /** A whole number the machine counts with, refused rather than cut when it is too large. */
    private static @Nullable Integer whole(final String member, final @Nullable Long sent) {
        if (sent == null) {
            return null;
        }
        if (sent < Integer.MIN_VALUE || sent > Integer.MAX_VALUE) {
            throw new BadRequest(member);
        }
        return sent.intValue();
    }

    /**
     * Returns the task, its place and its parts, as a check of the start reads them too.
     *
     * @return They.
     */
    public StartAsks asks() {
        return asks;
    }

    /**
     * Returns the mode the start names.
     *
     * @return It, or {@code null} when it named none.
     */
    public @Nullable TaskMode mode() {
        final Mode mode = request.mode();
        return mode == null
                ? null
                : switch (mode) {
                    case SHELL -> TaskMode.SHELL;
                    case AGENT -> TaskMode.AGENT;
                    case UNATTENDED -> TaskMode.UNATTENDED;
                };
    }

    /**
     * Returns why the start is wrong use, in the words the command line says it with, before
     * anything is asked or made: its short spelling, a start without an agent that names what only
     * an agent takes, a session at once outside mode AGENT, its subagents, its minutes, a stock key
     * it cannot draw, a conversation's name that is none, and an upstream whose password cannot be
     * told apart, in that order.
     *
     * @return The refusal, or {@code null} when it is none.
     * @throws BadRequest Naming {@code callerKey} for one no listing could give back as given,
     *     {@code display} for one no person could be shown, or {@code certificateMeantToEnd}
     *     without a key certified ahead.
     */
    public @Nullable String wrongUse() {
        readableNameGiven();
        certificateMeantToEnd();
        String wrongUse =
                ShortName.refusal(request.short_()).map(reason -> "short: " + reason).orElse(null);
        if (wrongUse == null) wrongUse = noAgentRefusal();
        if (wrongUse == null) wrongUse = openSessionRefusal();
        if (wrongUse == null) wrongUse = subagentsRefusal();
        if (wrongUse == null) wrongUse = minutesRefusal();
        if (wrongUse == null) wrongUse = certifiedAheadRefusal();
        if (wrongUse == null) wrongUse = conversationRefusal();
        if (wrongUse == null) wrongUse = LaunchRequest.upstreamRefusal(request.upstream());
        return wrongUse;
    }

    /**
     * Returns why a start without an agent is wrong use, or {@code null} when it is none: such a
     * start names nothing only an agent or a right uses, and its mode is SHELL or none.
     *
     * @return The refusal, or {@code null}.
     */
    public @Nullable String noAgentRefusal() {
        if (!asks.noAgent()) {
            return null;
        }
        final Map<String, @Nullable Object> onlyAnAgents = new LinkedHashMap<>();
        onlyAnAgents.put("agent", request.agent());
        onlyAnAgents.put("provider", request.provider());
        onlyAnAgents.put("credentialType", request.credentialType());
        onlyAnAgents.put("prompt", request.prompt());
        onlyAnAgents.put("model", request.model());
        onlyAnAgents.put("effort", request.effort());
        onlyAnAgents.put("subagents", request.subagents());
        onlyAnAgents.put("credentials", request.credentials());
        onlyAnAgents.put("waitForSignIn", request.waitForSignIn());
        onlyAnAgents.put("maxTurns", request.maxTurns());
        onlyAnAgents.put("result", request.result());
        onlyAnAgents.put("tokenHours", request.tokenHours());
        final List<String> named = new ArrayList<>();
        onlyAnAgents.forEach(
                (name, sent) -> {
                    // False and an empty map name nothing.
                    if (sent != null
                            && !Boolean.FALSE.equals(sent)
                            && !(sent instanceof Map<?, ?> map && map.isEmpty())) {
                        named.add(name);
                    }
                });
        if (on(request.endWithAgent())) {
            named.add("endWithAgent");
        }
        final Set<Right> rights = asks.rights();
        if (rights != null && !rights.isEmpty()) {
            named.add("rights");
        }
        final TaskMode mode = mode();
        if (mode != null && mode != TaskMode.SHELL) {
            named.add("mode " + mode.name());
        }
        return named.isEmpty()
                ? null
                : "noAgent starts no agent and holds no right, so it takes no "
                        + String.join(", ", named);
    }

    /**
     * Says why a start that asks for its session at once is wrong use: only an attended agent task
     * has one, so any other mode, the one a start that names none gets included, is refused.
     *
     * @return The refusal, or {@code null} when none was asked for or the mode is AGENT.
     */
    public @Nullable String openSessionRefusal() {
        final TaskMode mode = mode();
        if (!openSessionAsked() || mode == TaskMode.AGENT) {
            return null;
        }
        return "openSession starts an attended agent's session, so it takes mode AGENT, not "
                + (mode == null ? "the mode a start naming none gets" : mode.name());
    }

    /**
     * Says whether the start asks for its attended agent's session at once.
     *
     * @return {@code true} when it does.
     */
    public boolean openSessionAsked() {
        return on(request.openSession());
    }

    /**
     * Says why the start's number of subagents is refused, as the command line refuses it.
     *
     * @return The refusal, or {@code null} when none was given or it is a whole number from 0 up.
     */
    public @Nullable String subagentsRefusal() {
        final Long subagents = request.subagents();
        if (subagents == null || SubagentLimit.wholeNumber(subagents) != null) {
            return null;
        }
        // Read as a lower whole number, or dropped for the project file's, it would bound the agent
        // to something nobody asked for.
        return "subagents takes a whole number from 0 to "
                + SubagentLimit.MOST
                + ", not "
                + subagents;
    }

    /**
     * Says why the start's time limit is refused, in the words the command line refuses it with.
     *
     * @return The refusal, or {@code null} when none was given or it is a whole number from 1 up.
     */
    public @Nullable String minutesRefusal() {
        final Long minutes = request.minutes();
        if (minutes == null || RunLimit.wholeMinutes(minutes) != null) {
            return null;
        }
        // Clamped, cut to a whole number or dropped for the default, it bounded the run to
        // something nobody asked for; zero or less ended it before it began.
        final String refused = RunLimit.refusal(minutes);
        return refused == null ? null : "minutes " + refused;
    }

    /**
     * Says why a start that draws its key from a stock is wrong use.
     *
     * @return The refusal, or {@code null}.
     * @throws BadRequest Naming {@code callerKey} for one no listing could give back as given.
     */
    public @Nullable String certifiedAheadRefusal() {
        final @Nullable String purpose = request.certifiedAhead();
        if (purpose == null || purpose.isEmpty()) {
            return null;
        }
        final String refusal =
                TaskLaunch.certifiedAheadRefusal(
                        purpose, callerKeyGiven(), !asks.named().isEmpty());
        return refusal == null ? null : "certifiedAhead: " + refusal;
    }

    /**
     * Says why the start's conversation cannot be one, as the command line refuses it.
     *
     * @return The refusal, or {@code null} when none was given or its name is a conversation's.
     */
    public @Nullable String conversationRefusal() {
        final String conversation = request.conversation();
        if (conversation == null) {
            return null;
        }
        try {
            ConversationName.check(conversation);
            return null;
        } catch (final IllegalArgumentException ex) {
            return "conversation: " + ex.getMessage();
        }
    }

    /**
     * Returns the key a start's caller gives it, taken as given.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code callerKey} for one no listing could give back as given.
     */
    public @Nullable String callerKeyGiven() {
        final String key = request.callerKey();
        if (key != null && TaskLaunch.callerKeyRefusal(key) != null) {
            throw new BadRequest("callerKey");
        }
        return key;
    }

    /**
     * Returns the name a start's caller gives the task for a person, taken as given.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code display} for one that cannot be shown as it is.
     */
    public @Nullable String readableNameGiven() {
        final String name = request.display();
        if (name != null && ReadableName.refusal(name) != null) {
            throw new BadRequest("display");
        }
        return name;
    }

    /**
     * Says whether the start's certificate is meant to end with the time its key was released for.
     *
     * @return Whether it is.
     * @throws BadRequest Naming {@code certificateMeantToEnd} where the start draws no key
     *     certified ahead, which alone has a released time.
     */
    public boolean certificateMeantToEnd() {
        final boolean meant = on(request.certificateMeantToEnd());
        final String purpose = request.certifiedAhead();
        if (meant && (purpose == null || purpose.isEmpty())) {
            throw new BadRequest("certificateMeantToEnd");
        }
        return meant;
    }

    /**
     * Returns whether the start names its run's limit, even one it refuses.
     *
     * @return Whether it sent {@code minutes}.
     */
    public boolean minutesGiven() {
        return request.minutes() != null;
    }

    /**
     * Returns the run's limit.
     *
     * @return The minutes, {@link TaskLaunch#DEFAULT_MINUTES} when none was given.
     * @throws BadRequest Naming {@code minutes} for one that is no whole number within its bounds.
     */
    public int minutesAsked() {
        final Long asked = request.minutes();
        if (asked == null) {
            return TaskLaunch.DEFAULT_MINUTES;
        }
        final Integer minutes = RunLimit.wholeMinutes(asked);
        if (minutes == null) {
            throw new BadRequest("minutes");
        }
        return minutes;
    }

    /**
     * Returns the number of subagents.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code subagents} for one that is no whole number from 0 up.
     */
    public @Nullable Integer subagentsAsked() {
        final Long asked = request.subagents();
        if (asked == null) {
            return null;
        }
        final Integer subagents = SubagentLimit.wholeNumber(asked);
        if (subagents == null) {
            throw new BadRequest("subagents");
        }
        return subagents;
    }

    /**
     * Returns the task token's hours.
     *
     * @return They, or {@code null} when none were given.
     */
    public @Nullable Integer tokenHoursAsked() {
        return whole("tokenHours", request.tokenHours());
    }

    /**
     * Returns the agent's turns.
     *
     * @return They, or {@code null} when none were given.
     */
    public @Nullable Integer maxTurnsAsked() {
        return whole("maxTurns", request.maxTurns());
    }

    /**
     * Returns the upstream, an argument of git.
     *
     * @return It, or "" when none was given.
     * @throws BadRequest Naming {@code upstream} for one that starts with a dash.
     */
    public String upstreamAddress() {
        return StartAsks.address("upstream", request.upstream());
    }

    /**
     * Returns each credential's destination.
     *
     * @return Them, empty when none were given.
     */
    public Map<String, String> credentialsGiven() {
        final Map<String, String> credentials = request.credentials();
        return credentials == null ? new LinkedHashMap<>() : new LinkedHashMap<>(credentials);
    }

    /**
     * Returns the directory of this machine to mount into the task.
     *
     * @return It, or {@code null} when none was given.
     */
    public LaunchRequest.@Nullable HostDirectoryAsked hostDirectoryGiven() {
        final String directory = request.hostDirectory();
        return directory == null
                ? null
                : new LaunchRequest.HostDirectoryAsked(
                        directory, on(request.hostDirectoryAccepted()));
    }

    /**
     * Returns the files the task is given.
     *
     * @return File name to text, in the order sent; empty when none are given.
     */
    public Map<String, String> givenFiles() {
        final Map<String, String> files = request.given();
        return files == null ? Map.of() : files;
    }

    /**
     * Returns the prompt.
     *
     * @return It, or {@code null} when none or an empty one was given.
     */
    public @Nullable String promptGiven() {
        return StartNames.orNull(request.prompt());
    }

    /**
     * Brings a task back as a start naming it alone does.
     *
     * @param project Its project.
     * @param repository Its repository.
     * @param name Its short name.
     * @return The request.
     */
    public static StartRequest bringingBack(
            final String project, final String repository, final String name) {
        return StartRequest.builder().project(project).repository(repository).task(name).build();
    }
}
