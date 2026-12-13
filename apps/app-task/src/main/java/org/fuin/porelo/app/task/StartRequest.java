package org.fuin.porelo.app.task;

import static org.fuin.porelo.app.task.StartFields.judged;
import static org.fuin.porelo.app.task.StartFields.on;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Start} asks, read leniently: a field of another type is read as left out,
 * and kept among the values not read, so the start refuses it where and as it judges that field.
 *
 * <p>The record is the one input a start's launch request is built from. Three components are no
 * parameter: the note on a name Porelo moved on, the mark that Porelo chose the name, and the
 * values not read. Reading a call sets none of the first two; Porelo's own start sets them with
 * {@link #settled} and {@link #withNameNote}.
 *
 * @param task The task's name, or {@code null}.
 * @param short_ The task's short spelling, or {@code null}.
 * @param project The project, or {@code null}.
 * @param agent The agent, or {@code null}.
 * @param provider The provider, or {@code null}.
 * @param credentialType The credential type, or {@code null}.
 * @param waitForSignIn Whether to wait for a sign-in, or {@code null}.
 * @param stopOnExit Whether the task stops when its terminal is left, or {@code null}.
 * @param endWithAgent Whether the task ends with its agent's session, or {@code null}.
 * @param tokenHours The task token's hours, or {@code null}.
 * @param upstream The upstream, or {@code null}.
 * @param repository The repository, or {@code null}.
 * @param credentials Each credential's destination, or {@code null}.
 * @param parameters The values handed in, or {@code null}.
 * @param branch The task's branch, or {@code null}.
 * @param from What the task's branch starts from, or {@code null}.
 * @param noGate Whether the task works without a gate, or {@code null}.
 * @param allRepositories Whether the task reads every repository, or {@code null}.
 * @param readOnly Whether the task only reads, or {@code null}.
 * @param result The file the task hands back, or {@code null}.
 * @param given The files the task is given, or {@code null}.
 * @param screenGiven Whether the given files are screened, or {@code null}.
 * @param dryRun Whether the start only previews, or {@code null}.
 * @param clearance The clearance, or {@code null}.
 * @param rm Whether the task is removed at its end, or {@code null}.
 * @param now Whether the start runs now, or {@code null}.
 * @param mode The mode, or {@code null} when none was sent or none it names.
 * @param noAgent Whether the task runs no agent, or {@code null}.
 * @param prompt The prompt, or {@code null}.
 * @param model The model, or {@code null}.
 * @param effort The reasoning effort, or {@code null}.
 * @param maxTurns The agent's turns, or {@code null}.
 * @param subagents The agent's subagents, or {@code null}.
 * @param minutes The run's limit, or {@code null}.
 * @param callerKey The caller's key, or {@code null}.
 * @param certifiedAhead The purpose of a stock key, or {@code null}.
 * @param certify Whether the person certifies the task's key, or {@code null}.
 * @param steps Whether the start's steps are streamed, or {@code null}.
 * @param rights The task's rights, or {@code null}.
 * @param readLanded The landed work the task reads, or {@code null}.
 * @param projectServices Whether the task reaches the project's services, or {@code null}.
 * @param place Where the task works, or {@code null}.
 * @param nameNote Porelo's note that the name chosen first was held; never a caller's.
 * @param unnamed Whether Porelo chose the task's name; never a caller's.
 * @param unread The values sent that their fields' types cannot hold, by field.
 */
public record StartRequest(
        @Nullable String task,
        @Nullable String short_,
        @Nullable String project,
        @Nullable String agent,
        @Nullable String provider,
        @Nullable String credentialType,
        @Nullable Boolean waitForSignIn,
        @Nullable Boolean stopOnExit,
        @Nullable Boolean endWithAgent,
        @Nullable Long tokenHours,
        @Nullable String upstream,
        @Nullable String repository,
        @Nullable Map<String, String> credentials,
        @Nullable Map<String, ParameterValue> parameters,
        @Nullable String branch,
        @Nullable String from,
        @Nullable Boolean noGate,
        @Nullable Boolean allRepositories,
        @Nullable Boolean readOnly,
        @Nullable String result,
        @Nullable Map<String, String> given,
        @Nullable Boolean screenGiven,
        @Nullable Boolean dryRun,
        @Nullable String clearance,
        @Nullable Boolean rm,
        @Nullable Boolean now,
        @Nullable TaskMode mode,
        @Nullable Boolean noAgent,
        @Nullable String prompt,
        @Nullable String model,
        @Nullable String effort,
        @Nullable Long maxTurns,
        @Nullable Long subagents,
        @Nullable Long minutes,
        @Nullable String callerKey,
        @Nullable String certifiedAhead,
        @Nullable Boolean certify,
        @Nullable Boolean steps,
        @Nullable List<Right> rights,
        @Nullable List<String> readLanded,
        @Nullable Boolean projectServices,
        @Nullable StartPlace place,
        @NoParameter @Nullable String nameNote,
        @NoParameter boolean unnamed,
        @NoParameter Map<String, Object> unread)
        implements StartAsks {

    /** Copies the values not read. */
    public StartRequest {
        unread = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(unread));
    }

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request, with no note and no name of Porelo's choosing.
     */
    public static StartRequest from(final Map<String, Object> fields) {
        final Map<String, Object> unread = new LinkedHashMap<>();
        StartFields.gone(fields, unread);
        return new StartRequest(
                StartFields.string(unread, "task", fields.get("task")),
                StartFields.string(unread, "short", fields.get("short")),
                StartFields.string(unread, "project", fields.get("project")),
                StartFields.string(unread, "agent", fields.get("agent")),
                StartFields.string(unread, "provider", fields.get("provider")),
                StartFields.string(unread, "credentialType", fields.get("credentialType")),
                StartFields.flag(unread, "waitForSignIn", fields.get("waitForSignIn")),
                StartFields.flag(unread, "stopOnExit", fields.get("stopOnExit")),
                StartFields.flag(unread, "endWithAgent", fields.get("endWithAgent")),
                StartFields.wholeInt(unread, "tokenHours", fields.get("tokenHours")),
                StartFields.string(unread, "upstream", fields.get("upstream")),
                StartFields.string(unread, "repository", fields.get("repository")),
                StartFields.texts(unread, "credentials", fields.get("credentials")),
                StartFields.values(unread, "parameters", fields.get("parameters")),
                StartFields.string(unread, "branch", fields.get("branch")),
                StartFields.string(unread, "from", fields.get("from")),
                StartFields.flag(unread, "noGate", fields.get("noGate")),
                StartFields.flag(unread, "allRepositories", fields.get("allRepositories")),
                StartFields.flag(unread, "readOnly", fields.get("readOnly")),
                StartFields.string(unread, "result", fields.get("result")),
                StartFields.files(unread, "given", fields.get("given")),
                StartFields.flag(unread, "screenGiven", fields.get("screenGiven")),
                StartFields.flag(unread, "dryRun", fields.get("dryRun")),
                StartFields.string(unread, "clearance", fields.get("clearance")),
                StartFields.flag(unread, "rm", fields.get("rm")),
                StartFields.flag(unread, "now", fields.get("now")),
                mode(unread, fields.get("mode")),
                StartFields.flag(unread, "noAgent", fields.get("noAgent")),
                StartFields.string(unread, "prompt", fields.get("prompt")),
                StartFields.string(unread, "model", fields.get("model")),
                StartFields.string(unread, "effort", fields.get("effort")),
                StartFields.wholeInt(unread, "maxTurns", fields.get("maxTurns")),
                subagents(unread, fields.get("subagents")),
                minutes(unread, fields.get("minutes")),
                StartFields.string(unread, "callerKey", fields.get("callerKey")),
                StartFields.string(unread, "certifiedAhead", fields.get("certifiedAhead")),
                StartFields.flag(unread, "certify", fields.get("certify")),
                StartFields.flag(unread, "steps", fields.get("steps")),
                StartFields.rights(unread, "rights", fields.get("rights")),
                StartFields.landed(unread, "readLanded", fields.get("readLanded")),
                StartFields.flag(unread, "projectServices", fields.get("projectServices")),
                StartFields.place(unread, "place", fields.get("place")),
                null,
                false,
                unread);
    }

    /**
     * A mode as the launch reads it, whatever its case and surrounding space; kept among the values
     * not read too when it is not the mode's own name, as a start without an agent names it.
     */
    private static @Nullable TaskMode mode(
            final Map<String, Object> unread, final @Nullable Object sent) {
        if (sent == null) {
            return null;
        }
        if (!(sent instanceof String named)) {
            unread.put("mode", sent);
            return null;
        }
        TaskMode found = null;
        for (final TaskMode each : TaskMode.values()) {
            if (!named.isBlank() && each.name().equalsIgnoreCase(named.strip())) {
                found = each;
            }
        }
        if (found == null || !found.name().equals(named)) {
            unread.put("mode", sent);
        }
        return found;
    }

    /** A number of subagents the agent can take, or none, the value sent kept. */
    private static @Nullable Long subagents(
            final Map<String, Object> unread, final @Nullable Object sent) {
        final Integer whole = org.fuin.porelo.agent.api.SubagentLimit.wholeNumber(sent);
        if (whole != null) {
            return Long.valueOf(whole);
        }
        if (sent != null) {
            unread.put("subagents", sent);
        }
        return null;
    }

    /** A run's limit within its bounds, or none, the value sent kept. */
    private static @Nullable Long minutes(
            final Map<String, Object> unread, final @Nullable Object sent) {
        final Integer whole = org.fuin.porelo.app.model.RunLimit.wholeMinutes(sent);
        if (whole != null) {
            return Long.valueOf(whole);
        }
        if (sent != null) {
            unread.put("minutes", sent);
        }
        return null;
    }

    /**
     * Returns this start with the name Porelo settled for it.
     *
     * @param name The task's name, as given or as Porelo picked it.
     * @param picked Whether Porelo picked it, the start having named none.
     * @return A copy naming the task, marked as named by nobody when Porelo picked the name.
     */
    public StartRequest settled(final String name, final boolean picked) {
        return copy(name, agent, model, nameNote, picked, StartFields.without(unread, "task"));
    }

    /**
     * Returns this start with the note that the name chosen first was held.
     *
     * @param note The note, as the task is told it.
     * @return A copy carrying it.
     */
    public StartRequest withNameNote(final String note) {
        return copy(task, agent, model, note, unnamed, unread);
    }

    /**
     * Returns this start with the agent and model it runs with, as Porelo settled them.
     *
     * @param runs The agent.
     * @param asks The model, or {@code null} to keep what the call sent.
     * @return A copy naming them.
     */
    public StartRequest withAgent(final String runs, final @Nullable String asks) {
        return asks == null
                ? copy(task, runs, model, nameNote, unnamed, StartFields.without(unread, "agent"))
                : copy(
                        task,
                        runs,
                        asks,
                        nameNote,
                        unnamed,
                        StartFields.without(unread, "agent", "model"));
    }

    private StartRequest copy(
            final @Nullable String withTask,
            final @Nullable String withAgent,
            final @Nullable String withModel,
            final @Nullable String withNote,
            final boolean withUnnamed,
            final Map<String, Object> withUnread) {
        return new StartRequest(
                withTask,
                short_,
                project,
                withAgent,
                provider,
                credentialType,
                waitForSignIn,
                stopOnExit,
                endWithAgent,
                tokenHours,
                upstream,
                repository,
                credentials,
                parameters,
                branch,
                from,
                noGate,
                allRepositories,
                readOnly,
                result,
                given,
                screenGiven,
                dryRun,
                clearance,
                rm,
                now,
                mode,
                noAgent,
                prompt,
                withModel,
                effort,
                maxTurns,
                subagents,
                minutes,
                callerKey,
                certifiedAhead,
                certify,
                steps,
                rights,
                readLanded,
                projectServices,
                place,
                withNote,
                withUnnamed,
                withUnread);
    }

    @Override
    public String named() {
        return StartFields.text(task);
    }

    @Override
    public String projectNamed() {
        return StartFields.text(project);
    }

    @Override
    public String repositoryNamed() {
        return StartFields.text(repository);
    }

    @Override
    public boolean everyRepository() {
        return on(allRepositories);
    }

    @Override
    public TaskParts.Asked parts() {
        return StartFields.parts(
                unread,
                projectServices,
                rights,
                readLanded,
                on(noGate),
                on(readOnly),
                on(allRepositories),
                on(noAgent));
    }

    @Override
    public @Nullable StartPlace placeAsked() {
        return judged(unread, "place", place);
    }

    @Override
    public boolean carriesCredentials() {
        return credentials != null && !credentials.isEmpty();
    }

    @Override
    public @Nullable String clearanceAsked() {
        return clearance;
    }

    @Override
    public Map<String, Parameters.Given> values() {
        return StartFields.given(unread, parameters);
    }

    @Override
    public @Nullable String branchAsked() {
        return StartFields.orNull(branch);
    }

    /**
     * Returns why the start is wrong use, in the words the command line says it with, before
     * anything is asked or made: its short spelling, a start without an agent that names what only
     * an agent takes, its subagents, its minutes, and a stock key it cannot draw, in that order.
     *
     * @return The refusal, or {@code null} when it is none.
     * @throws BadRequest Naming {@code short}, {@code certifiedAhead} or {@code callerKey} for one
     *     of another type, as the start judges them on the way.
     */
    public @Nullable String wrongUse() {
        String wrongUse =
                org.fuin.porelo.core.project.ShortName.refusal(shortGiven())
                        .map(reason -> "short: " + reason)
                        .orElse(null);
        if (wrongUse == null) wrongUse = noAgentRefusal();
        if (wrongUse == null) wrongUse = subagentsRefusal();
        if (wrongUse == null) wrongUse = minutesRefusal();
        if (wrongUse == null) wrongUse = certifiedAheadRefusal();
        return wrongUse;
    }

    /**
     * Returns why a start without an agent is wrong use, or {@code null} when it is none: such a
     * start names nothing only an agent or a right uses, and its mode is SHELL or none.
     *
     * @return The refusal, or {@code null}.
     */
    public @Nullable String noAgentRefusal() {
        if (unread.containsKey("noAgent")) {
            return "noAgent takes true or false";
        }
        if (!on(noAgent)) {
            return null;
        }
        final Map<String, @Nullable Object> onlyAnAgents = new LinkedHashMap<>();
        onlyAnAgents.put("agent", agent);
        onlyAnAgents.put("provider", provider);
        onlyAnAgents.put("credentialType", credentialType);
        onlyAnAgents.put("prompt", prompt);
        onlyAnAgents.put("model", model);
        onlyAnAgents.put("effort", effort);
        onlyAnAgents.put("subagents", subagents);
        onlyAnAgents.put("credentials", credentials);
        onlyAnAgents.put("waitForSignIn", waitForSignIn);
        onlyAnAgents.put("maxTurns", maxTurns);
        onlyAnAgents.put("result", result);
        onlyAnAgents.put("tokenHours", tokenHours);
        final List<String> named = new ArrayList<>();
        onlyAnAgents.forEach(
                (name, value) -> {
                    // Judged as sent: a value of another type counts as named, but false and an
                    // empty map name nothing, whatever the field's type.
                    final Object sent = unread.containsKey(name) ? unread.get(name) : value;
                    if (sent != null
                            && !Boolean.FALSE.equals(sent)
                            && !(sent instanceof Map<?, ?> map && map.isEmpty())) {
                        named.add(name);
                    }
                });
        if (on(endWithAgent)) {
            named.add("endWithAgent");
        }
        if (rights != null && !rights.isEmpty()
                || unread.get("rights") instanceof List<?> sent && !sent.isEmpty()) {
            named.add("rights");
        }
        final Object sentMode = unread.containsKey("mode") ? unread.get("mode") : mode;
        if (sentMode != null && !"SHELL".equals(String.valueOf(sentMode))) {
            named.add("mode " + sentMode);
        }
        return named.isEmpty()
                ? null
                : "noAgent starts no agent and holds no right, so it takes no "
                        + String.join(", ", named);
    }

    /**
     * Says why the start's number of subagents is refused, as the command line refuses it.
     *
     * @return The refusal, or {@code null} when none was given or it is a whole number from 0 up.
     */
    public @Nullable String subagentsRefusal() {
        if (!unread.containsKey("subagents")) {
            return null;
        }
        // Read as a lower whole number, or dropped for the project file's, it would bound the agent
        // to something nobody asked for.
        final Object sent = unread.get("subagents");
        return "subagents takes a whole number from 0 to "
                + org.fuin.porelo.agent.api.SubagentLimit.MOST
                + ", not "
                + (sent instanceof String text ? "'" + text + "'" : sent);
    }

    /**
     * Says why the start's time limit is refused, in the words the command line refuses it with.
     *
     * @return The refusal, or {@code null} when none was given or it is a whole number from 1 up.
     */
    public @Nullable String minutesRefusal() {
        if (!unread.containsKey("minutes")) {
            return null;
        }
        // Clamped, cut to a whole number or dropped for the default, it bounded the run to
        // something nobody asked for; zero or less ended it before it began.
        final String refused = org.fuin.porelo.app.model.RunLimit.refusal(unread.get("minutes"));
        return refused == null ? null : "minutes " + refused;
    }

    /**
     * Says why a start that draws its key from a stock is wrong use.
     *
     * @return The refusal, or {@code null}.
     * @throws BadRequest Naming {@code certifiedAhead} or {@code callerKey} for one that cannot be
     *     read.
     */
    public @Nullable String certifiedAheadRefusal() {
        final @Nullable String purpose = certifiedAheadGiven();
        if (purpose == null || purpose.isEmpty()) {
            return null;
        }
        final String refusal =
                TaskLaunch.certifiedAheadRefusal(purpose, callerKeyGiven(), !named().isEmpty());
        return refusal == null ? null : "certifiedAhead: " + refusal;
    }

    /**
     * Returns the short spelling as given, an empty one kept for the shared check to refuse.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code short} for one that is no string.
     */
    public @Nullable String shortGiven() {
        return judged(unread, "short", short_);
    }

    /**
     * Returns the purpose a start draws its key for from the project's stock.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code certifiedAhead} for one that is no text.
     */
    public @Nullable String certifiedAheadGiven() {
        return judged(unread, "certifiedAhead", certifiedAhead);
    }

    /**
     * Returns the key a start's caller gives it, taken as given.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code callerKey} for one no listing could give back as given.
     */
    public @Nullable String callerKeyGiven() {
        final @Nullable String key = judged(unread, "callerKey", callerKey);
        if (key != null && TaskLaunch.callerKeyRefusal(key) != null) {
            throw new BadRequest("callerKey");
        }
        return key;
    }

    /**
     * Returns whether the start names its run's limit, even one it refuses.
     *
     * @return Whether it sent {@code minutes}.
     */
    public boolean minutesGiven() {
        return minutes != null || unread.containsKey("minutes");
    }

    /**
     * Returns the run's limit.
     *
     * @return The minutes, {@link TaskLaunch#DEFAULT_MINUTES} when none was given.
     * @throws BadRequest Naming {@code minutes} for one that is no whole number within its bounds.
     */
    public int minutesAsked() {
        final @Nullable Long asked = judged(unread, "minutes", minutes);
        return asked == null ? TaskLaunch.DEFAULT_MINUTES : asked.intValue();
    }

    /**
     * Returns the number of subagents.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code subagents} for one that is no whole number from 0 up.
     */
    public @Nullable Integer subagentsAsked() {
        final @Nullable Long asked = judged(unread, "subagents", subagents);
        return asked == null ? null : asked.intValue();
    }

    /**
     * Returns the task token's hours.
     *
     * @return They, or {@code null} when none were given.
     * @throws BadRequest Naming {@code tokenHours} for a value that is no whole int.
     */
    public @Nullable Integer tokenHoursAsked() {
        final @Nullable Long asked = judged(unread, "tokenHours", tokenHours);
        return asked == null ? null : asked.intValue();
    }

    /**
     * Returns the agent's turns.
     *
     * @return They, or {@code null} when none were given.
     * @throws BadRequest Naming {@code maxTurns} for a value that is no whole int.
     */
    public @Nullable Integer maxTurnsAsked() {
        final @Nullable Long asked = judged(unread, "maxTurns", maxTurns);
        return asked == null ? null : asked.intValue();
    }

    /**
     * Returns the upstream, an argument of git.
     *
     * @return It, or "" when none was given.
     * @throws BadRequest Naming {@code upstream} for one that starts with a dash.
     */
    public String upstreamAddress() {
        return StartFields.address("upstream", upstream);
    }

    /**
     * Returns each credential's destination.
     *
     * @return Them, empty when none were given.
     */
    public Map<String, String> credentialsGiven() {
        return credentials == null ? new LinkedHashMap<>() : new LinkedHashMap<>(credentials);
    }

    /**
     * Returns the files the task is given.
     *
     * @return File name to text, in the order sent; empty when none are given.
     * @throws BadRequest Naming {@code given} for anything but a map of strings to strings.
     */
    public Map<String, String> givenFiles() {
        final @Nullable Map<String, String> files = judged(unread, "given", given);
        return files == null ? Map.of() : files;
    }

    /**
     * Returns the name of the file the task hands back.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code result} for one that is no string.
     */
    public @Nullable String resultName() {
        return judged(unread, "result", result);
    }

    /**
     * Returns the reasoning effort.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code effort} for one that is no string.
     */
    public @Nullable String effortAsked() {
        return judged(unread, "effort", effort);
    }

    /**
     * Returns the prompt.
     *
     * @return It, or {@code null} when none, an empty one or no string was given.
     */
    public @Nullable String promptGiven() {
        return StartFields.orNull(prompt);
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
        return from(Map.of("project", project, "repository", repository, "task", name));
    }
}
