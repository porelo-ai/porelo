package org.fuin.porelo.app.task;

import static org.fuin.porelo.app.task.StartFields.judged;
import static org.fuin.porelo.app.task.StartFields.on;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.base.RequestFields;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code CanStart} asks, read as {@link StartRequest} reads the same fields: a field
 * of another type is refused as the call is read, and a well-typed value its field cannot take is
 * kept among the values not read, so the check refuses it where and as a start does.
 *
 * @param project The project, or {@code null}.
 * @param repository The repository, or {@code null}.
 * @param noGate Whether the task works without a gate, or {@code null}.
 * @param allRepositories Whether the task reads every repository, or {@code null}.
 * @param readOnly Whether the task only reads, or {@code null}.
 * @param given The files the task is given, or {@code null}.
 * @param effort The reasoning effort, or {@code null}.
 * @param task The task's name, or {@code null}.
 * @param short_ The task's short spelling, or {@code null}.
 * @param agent The agent, or {@code null}.
 * @param provider The provider, or {@code null}.
 * @param credentialType The credential type, or {@code null}.
 * @param credentials Each credential's destination, or {@code null}.
 * @param parameters The values handed in, or {@code null}.
 * @param branch The task's branch, or {@code null}.
 * @param from What the task's branch starts from, or {@code null}.
 * @param fromLanded The landed work the task starts on, or {@code null}.
 * @param goesOnIn The address of the open pull request the task goes on in, or {@code null}.
 * @param upstream The upstream, or {@code null}.
 * @param rights The task's rights, or {@code null}.
 * @param readLanded The landed work the task reads, or {@code null}.
 * @param projectServices Whether the task reaches the project's services, or {@code null}.
 * @param place Where the task works, or {@code null}.
 * @param sources The repositories of a new checkout, or {@code null}.
 * @param checkout Where the new checkout is made, or {@code null}.
 * @param unread The well-typed values sent that their fields cannot take, by field.
 */
public record CanStartRequest(
        @Nullable String project,
        @Nullable String repository,
        @Nullable Boolean noGate,
        @Nullable Boolean allRepositories,
        @Nullable Boolean readOnly,
        @Nullable Map<String, String> given,
        @Nullable String effort,
        @Nullable String task,
        @Nullable String short_,
        @Nullable String agent,
        @Nullable String provider,
        @Nullable String credentialType,
        @Nullable Map<String, String> credentials,
        @Nullable Map<String, ParameterValue> parameters,
        @Nullable String branch,
        @Nullable String from,
        @Nullable LandedBase fromLanded,
        @Nullable String goesOnIn,
        @Nullable String upstream,
        @Nullable List<Right> rights,
        @Nullable List<String> readLanded,
        @Nullable Boolean projectServices,
        @Nullable StartPlace place,
        @Nullable List<ChosenSource> sources,
        @Nullable NewCheckout checkout,
        @NoParameter Map<String, Object> unread)
        implements StartAsks {

    /** Copies the values not read. */
    public CanStartRequest {
        unread = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(unread));
    }

    /**
     * Reads a call.
     *
     * @param fields What the call carried.
     * @return The request.
     * @throws BadRequest Naming the first field of another type than the contract's.
     */
    public static CanStartRequest from(final Map<String, Object> fields) {
        final Map<String, Object> unread = new LinkedHashMap<>();
        StartFields.gone(fields);
        // Read in the order a call malformed in several fields is told of them: parameters
        // before short, short before given, rights before effort.
        final String project = RequestFields.optionalText(fields, "project");
        final String repository = RequestFields.optionalText(fields, "repository");
        final Boolean noGate = RequestFields.optionalFlag(fields, "noGate");
        final Boolean allRepositories = RequestFields.optionalFlag(fields, "allRepositories");
        final Boolean readOnly = RequestFields.optionalFlag(fields, "readOnly");
        final String task = RequestFields.optionalText(fields, "task");
        final String agent = RequestFields.optionalText(fields, "agent");
        final String provider = RequestFields.optionalText(fields, "provider");
        final String credentialType = RequestFields.optionalText(fields, "credentialType");
        final Map<String, String> credentials = RequestFields.optionalTexts(fields, "credentials");
        final Map<String, ParameterValue> parameters = StartFields.values(fields, "parameters");
        final String short_ = RequestFields.optionalText(fields, "short");
        final Map<String, String> given = RequestFields.optionalTexts(fields, "given");
        final String branch = RequestFields.optionalText(fields, "branch");
        final String from = RequestFields.optionalText(fields, "from");
        final String upstream = RequestFields.optionalText(fields, "upstream");
        final List<Right> rights = StartFields.rights(fields, "rights");
        final String effort = RequestFields.optionalText(fields, "effort");
        return new CanStartRequest(
                project,
                repository,
                noGate,
                allRepositories,
                readOnly,
                given,
                effort,
                task,
                short_,
                agent,
                provider,
                credentialType,
                credentials,
                parameters,
                branch,
                from,
                StartFields.fromLanded(fields, unread, "fromLanded"),
                StartFields.goesOnIn(fields, unread, "goesOnIn"),
                upstream,
                rights,
                StartFields.landed(fields, unread, "readLanded"),
                RequestFields.optionalFlag(fields, "projectServices"),
                StartFields.place(fields, unread, "place"),
                StartFields.sources(fields, "sources"),
                StartFields.checkout(fields, "checkout"),
                unread);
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

    /** {@inheritDoc} A check names no start without an agent. */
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
                false);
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

    /** {@inheritDoc} A check names none. */
    @Override
    public @Nullable String clearanceAsked() {
        return null;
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
     * Returns each credential's destination.
     *
     * @return Them, empty when none were given.
     */
    public Map<String, String> credentialsGiven() {
        return credentials == null ? new LinkedHashMap<>() : new LinkedHashMap<>(credentials);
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
     * Returns the files the task is given.
     *
     * @return File name to text, in the order sent; empty when none are given.
     */
    public Map<String, String> givenFiles() {
        final @Nullable Map<String, String> files = given;
        return files == null ? Map.of() : files;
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
     * Returns the upstream, as a start reads it.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code upstream} for one that starts with a dash.
     */
    public @Nullable String upstreamAsked() {
        return StartFields.orNull(StartFields.address("upstream", upstream));
    }
}
