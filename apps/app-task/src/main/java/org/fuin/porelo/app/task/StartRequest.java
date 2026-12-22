package org.fuin.porelo.app.task;

import static org.fuin.porelo.app.task.StartFields.judged;
import static org.fuin.porelo.app.task.StartFields.on;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.app.kernel.ConversationName;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.fuin.porelo.wire.TaskMode;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code Start} asks: a field of another type than the contract's is refused as the
 * call is read, and a well-typed value its field cannot take is kept among the values not read, so
 * the start refuses it where and as it judges that field.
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
 * @param fromLanded The landed work the task starts on, or {@code null}.
 * @param goesOnIn The address of the open pull request the task goes on in, or {@code null}.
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
 * @param mode The mode, or {@code null} when none was sent.
 * @param noAgent Whether the task runs no agent, or {@code null}.
 * @param prompt The prompt, or {@code null}.
 * @param model The model, or {@code null}.
 * @param effort The reasoning effort, or {@code null}.
 * @param maxTurns The agent's turns, or {@code null}.
 * @param subagents The agent's subagents, or {@code null}.
 * @param minutes The run's limit, or {@code null}.
 * @param callerKey The caller's key, or {@code null}.
 * @param certifiedAhead The purpose of a stock key, or {@code null}.
 * @param conversation The conversation of its project the task is put into, or {@code null}.
 * @param certify Whether the person certifies the task's key, or {@code null}.
 * @param steps Whether the start's steps are streamed, or {@code null}.
 * @param rights The task's rights, or {@code null}.
 * @param readLanded The landed work the task reads, or {@code null}.
 * @param projectServices Whether the task reaches the project's services, or {@code null}.
 * @param place Where the task works, or {@code null}.
 * @param sources The repositories of a new checkout, or {@code null}.
 * @param checkout Where the new checkout is made, or {@code null}.
 * @param openSession Whether an attended task's session starts at once, or {@code null}.
 * @param nameNote Porelo's note that the name chosen first was held; never a caller's.
 * @param unnamed Whether Porelo chose the task's name; never a caller's.
 * @param unread The well-typed values sent that their fields cannot take, by field.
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
        @Nullable LandedBase fromLanded,
        @Nullable String goesOnIn,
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
        @Nullable String conversation,
        @Nullable Boolean certify,
        @Nullable Boolean steps,
        @Nullable List<Right> rights,
        @Nullable List<String> readLanded,
        @Nullable Boolean projectServices,
        @Nullable StartPlace place,
        @Nullable List<ChosenSource> sources,
        @Nullable NewCheckout checkout,
        @Nullable Boolean openSession,
        @NoParameter @Nullable String nameNote,
        @NoParameter boolean unnamed,
        @NoParameter Map<String, Object> unread)
        implements StartAsks {

    /** Copies the values not read. */
    public StartRequest {
        unread = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(unread));
    }

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request, with no note and no name of Porelo's choosing.
     * @throws BadRequest Naming the first field of another type than the contract's, a mode that
     *     names none, or a whole number that is no int.
     */
    public static StartRequest from(final Map<String, Object> fields) {
        final Map<String, Object> unread = new LinkedHashMap<>();
        StartFields.gone(fields);
        return new StartRequest(
                RequestFields.optionalText(fields, "task"),
                RequestFields.optionalText(fields, "short"),
                RequestFields.optionalText(fields, "project"),
                RequestFields.optionalText(fields, "agent"),
                RequestFields.optionalText(fields, "provider"),
                RequestFields.optionalText(fields, "credentialType"),
                RequestFields.optionalFlag(fields, "waitForSignIn"),
                RequestFields.optionalFlag(fields, "stopOnExit"),
                RequestFields.optionalFlag(fields, "endWithAgent"),
                whole(fields, "tokenHours"),
                upstream(fields),
                RequestFields.optionalText(fields, "repository"),
                RequestFields.optionalTexts(fields, "credentials"),
                StartFields.values(fields, "parameters"),
                RequestFields.optionalText(fields, "branch"),
                RequestFields.optionalText(fields, "from"),
                StartFields.fromLanded(fields, unread, "fromLanded"),
                StartFields.goesOnIn(fields, unread, "goesOnIn"),
                RequestFields.optionalFlag(fields, "noGate"),
                RequestFields.optionalFlag(fields, "allRepositories"),
                RequestFields.optionalFlag(fields, "readOnly"),
                RequestFields.optionalText(fields, "result"),
                RequestFields.optionalTexts(fields, "given"),
                RequestFields.optionalFlag(fields, "screenGiven"),
                RequestFields.optionalFlag(fields, "dryRun"),
                RequestFields.optionalText(fields, "clearance"),
                RequestFields.optionalFlag(fields, "rm"),
                RequestFields.optionalFlag(fields, "now"),
                mode(fields, unread),
                RequestFields.optionalFlag(fields, "noAgent"),
                RequestFields.optionalText(fields, "prompt"),
                RequestFields.optionalText(fields, "model"),
                RequestFields.optionalText(fields, "effort"),
                whole(fields, "maxTurns"),
                bounded(
                        fields,
                        unread,
                        "subagents",
                        org.fuin.porelo.agent.api.SubagentLimit::wholeNumber),
                bounded(
                        fields,
                        unread,
                        "minutes",
                        org.fuin.porelo.app.model.RunLimit::wholeMinutes),
                callerKey(fields),
                RequestFields.optionalText(fields, "certifiedAhead"),
                RequestFields.optionalText(fields, "conversation"),
                RequestFields.optionalFlag(fields, "certify"),
                RequestFields.optionalFlag(fields, "steps"),
                StartFields.rights(fields, "rights"),
                StartFields.landed(fields, unread, "readLanded"),
                RequestFields.optionalFlag(fields, "projectServices"),
                StartFields.place(fields, unread, "place"),
                StartFields.sources(fields, "sources"),
                StartFields.checkout(fields, "checkout"),
                RequestFields.optionalFlag(fields, "openSession"),
                null,
                false,
                unread);
    }

    /**
     * The upstream, refused as it is read when it would be an option to git, so that it is named
     * before any field read after it.
     */
    private static @Nullable String upstream(final Map<String, Object> fields) {
        final String upstream = RequestFields.optionalText(fields, "upstream");
        return upstream == null ? null : RequestFields.address(upstream, "upstream");
    }

    /**
     * The caller's key, read after the key drawn from a stock ahead: a call malformed in both is
     * told of the stock's first.
     */
    private static @Nullable String callerKey(final Map<String, Object> fields) {
        RequestFields.optionalText(fields, "certifiedAhead");
        return RequestFields.optionalText(fields, "callerKey");
    }

    /** A whole number within an int, or none. */
    private static @Nullable Long whole(final Map<String, Object> fields, final String name) {
        final Integer whole = RequestFields.optionalInt(fields, name);
        return whole == null ? null : Long.valueOf(whole);
    }

    /**
     * A mode by its name in any case and surrounding space; kept among the values not read too when
     * it is not the mode's own name, as a start without an agent and a task's start name it.
     */
    private static @Nullable TaskMode mode(
            final Map<String, Object> fields, final Map<String, Object> unread) {
        final String named = RequestFields.optionalText(fields, "mode");
        if (named == null) {
            return null;
        }
        for (final TaskMode each : TaskMode.values()) {
            if (each.name().equalsIgnoreCase(named.strip())) {
                if (!each.name().equals(named)) {
                    unread.put("mode", named);
                }
                return each;
            }
        }
        throw new BadRequest("mode");
    }

    /**
     * A whole number that the start takes only within its bounds: one beyond them, beyond an int's
     * range too, is well typed, the contract's int being 64 bits, and is kept among the values not
     * read for the start to refuse in its own words.
     */
    private static @Nullable Long bounded(
            final Map<String, Object> fields,
            final Map<String, Object> unread,
            final String name,
            final java.util.function.Function<Object, @Nullable Integer> within) {
        final Long whole = RequestFields.optionalNumber(fields, name);
        if (whole == null) {
            return null;
        }
        if (within.apply(whole) == null) {
            unread.put(name, whole);
            return null;
        }
        return whole;
    }

    /**
     * Returns this start with the name Porelo settled for it.
     *
     * @param name The task's name, as given or as Porelo picked it.
     * @param picked Whether Porelo picked it, the start having named none.
     * @return A copy naming the task, marked as named by nobody when Porelo picked the name.
     */
    public StartRequest settled(final String name, final boolean picked) {
        return copy(name, agent, model, nameNote, picked, unread);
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
                ? copy(task, runs, model, nameNote, unnamed, unread)
                : copy(task, runs, asks, nameNote, unnamed, unread);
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
                fromLanded,
                goesOnIn,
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
                conversation,
                certify,
                steps,
                rights,
                readLanded,
                projectServices,
                place,
                sources,
                checkout,
                openSession,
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
    public List<ChosenSource> chosenSources() {
        return sources == null ? List.of() : sources;
    }

    @Override
    public @Nullable NewCheckout newCheckout() {
        return checkout;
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
                fromLanded,
                on(noGate),
                on(readOnly),
                on(allRepositories),
                on(noAgent));
    }

    @Override
    public @Nullable LandedBase fromLandedAsked() {
        return judged(unread, "fromLanded", fromLanded);
    }

    @Override
    public @Nullable String goesOnInAsked() {
        return judged(unread, "goesOnIn", goesOnIn);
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
        return StartFields.given(parameters);
    }

    @Override
    public @Nullable String branchAsked() {
        return StartFields.orNull(branch);
    }

    /**
     * Returns why the start is wrong use, in the words the command line says it with, before
     * anything is asked or made: its short spelling, a start without an agent that names what only
     * an agent takes, a session at once outside mode AGENT, its subagents, its minutes, a stock key
     * it cannot draw, and a conversation's name that is none, in that order.
     *
     * @return The refusal, or {@code null} when it is none.
     * @throws BadRequest Naming {@code callerKey} for one no listing could give back as given.
     */
    public @Nullable String wrongUse() {
        String wrongUse =
                org.fuin.porelo.core.project.ShortName.refusal(shortGiven())
                        .map(reason -> "short: " + reason)
                        .orElse(null);
        if (wrongUse == null) wrongUse = noAgentRefusal();
        if (wrongUse == null) wrongUse = openSessionRefusal();
        if (wrongUse == null) wrongUse = subagentsRefusal();
        if (wrongUse == null) wrongUse = minutesRefusal();
        if (wrongUse == null) wrongUse = certifiedAheadRefusal();
        if (wrongUse == null) wrongUse = conversationRefusal();
        return wrongUse;
    }

    /**
     * Returns why a start without an agent is wrong use, or {@code null} when it is none: such a
     * start names nothing only an agent or a right uses, and its mode is SHELL or none.
     *
     * @return The refusal, or {@code null}.
     */
    public @Nullable String noAgentRefusal() {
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
        // The one field here kept unread: a number beyond its bounds, which counts as named.
        onlyAnAgents.put(
                "subagents", unread.containsKey("subagents") ? unread.get("subagents") : subagents);
        onlyAnAgents.put("credentials", credentials);
        onlyAnAgents.put("waitForSignIn", waitForSignIn);
        onlyAnAgents.put("maxTurns", maxTurns);
        onlyAnAgents.put("result", result);
        onlyAnAgents.put("tokenHours", tokenHours);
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
        if (on(endWithAgent)) {
            named.add("endWithAgent");
        }
        if (rights != null && !rights.isEmpty()) {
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
     * Says why a start that asks for its session at once is wrong use: only an attended agent task
     * has one, so any other mode, the one a start that names none gets included, is refused.
     *
     * @return The refusal, or {@code null} when none was asked for or the mode is AGENT.
     */
    public @Nullable String openSessionRefusal() {
        if (!on(openSession) || mode == TaskMode.AGENT) {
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
        return on(openSession);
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
        return "subagents takes a whole number from 0 to "
                + org.fuin.porelo.agent.api.SubagentLimit.MOST
                + ", not "
                + unread.get("subagents");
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
     * @throws BadRequest Naming {@code callerKey} for one no listing could give back as given.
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
     * Says why the start's conversation cannot be one, as the command line refuses it.
     *
     * @return The refusal, or {@code null} when none was given or its name is a conversation's.
     */
    public @Nullable String conversationRefusal() {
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
     * Returns the short spelling as given, an empty one kept for the shared check to refuse.
     *
     * @return It, or {@code null} when none was given.
     */
    public @Nullable String shortGiven() {
        return short_;
    }

    /**
     * Returns the purpose a start draws its key for from the project's stock.
     *
     * @return It, or {@code null} when none was given.
     */
    public @Nullable String certifiedAheadGiven() {
        return certifiedAhead;
    }

    /**
     * Returns the key a start's caller gives it, taken as given.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code callerKey} for one no listing could give back as given.
     */
    public @Nullable String callerKeyGiven() {
        final @Nullable String key = callerKey;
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
     */
    public @Nullable Integer tokenHoursAsked() {
        final @Nullable Long asked = tokenHours;
        return asked == null ? null : asked.intValue();
    }

    /**
     * Returns the agent's turns.
     *
     * @return They, or {@code null} when none were given.
     */
    public @Nullable Integer maxTurnsAsked() {
        final @Nullable Long asked = maxTurns;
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
     */
    public Map<String, String> givenFiles() {
        final @Nullable Map<String, String> files = given;
        return files == null ? Map.of() : files;
    }

    /**
     * Returns the name of the file the task hands back.
     *
     * @return It, or {@code null} when none was given.
     */
    public @Nullable String resultName() {
        return result;
    }

    /**
     * Returns the reasoning effort.
     *
     * @return It, or {@code null} when none was given.
     */
    public @Nullable String effortAsked() {
        return effort;
    }

    /**
     * Returns the prompt.
     *
     * @return It, or {@code null} when none or an empty one was given.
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
