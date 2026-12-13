package org.fuin.porelo.app.task;

import static org.fuin.porelo.app.task.StartFields.judged;
import static org.fuin.porelo.app.task.StartFields.on;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * What a call of {@code CanStart} asks, read as {@link StartRequest} reads the same fields: a field
 * of another type is read as left out, and kept among the values not read, so the check refuses it
 * where and as a start does.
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
 * @param upstream The upstream, or {@code null}.
 * @param rights The task's rights, or {@code null}.
 * @param readLanded The landed work the task reads, or {@code null}.
 * @param projectServices Whether the task reaches the project's services, or {@code null}.
 * @param place Where the task works, or {@code null}.
 * @param unread The values sent that their fields' types cannot hold, by field.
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
        @Nullable String upstream,
        @Nullable List<Right> rights,
        @Nullable List<String> readLanded,
        @Nullable Boolean projectServices,
        @Nullable StartPlace place,
        @NoParameter Map<String, Object> unread)
        implements StartAsks {

    /** Copies the values not read. */
    public CanStartRequest {
        unread = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(unread));
    }

    /**
     * Reads a call; never refuses one.
     *
     * @param fields What the call carried.
     * @return The request.
     */
    public static CanStartRequest from(final Map<String, Object> fields) {
        final Map<String, Object> unread = new LinkedHashMap<>();
        StartFields.gone(fields, unread);
        return new CanStartRequest(
                StartFields.string(unread, "project", fields.get("project")),
                StartFields.string(unread, "repository", fields.get("repository")),
                StartFields.flag(unread, "noGate", fields.get("noGate")),
                StartFields.flag(unread, "allRepositories", fields.get("allRepositories")),
                StartFields.flag(unread, "readOnly", fields.get("readOnly")),
                StartFields.files(unread, "given", fields.get("given")),
                StartFields.string(unread, "effort", fields.get("effort")),
                StartFields.string(unread, "task", fields.get("task")),
                StartFields.string(unread, "short", fields.get("short")),
                StartFields.string(unread, "agent", fields.get("agent")),
                StartFields.string(unread, "provider", fields.get("provider")),
                StartFields.string(unread, "credentialType", fields.get("credentialType")),
                StartFields.texts(unread, "credentials", fields.get("credentials")),
                StartFields.values(unread, "parameters", fields.get("parameters")),
                StartFields.string(unread, "branch", fields.get("branch")),
                StartFields.string(unread, "from", fields.get("from")),
                StartFields.string(unread, "upstream", fields.get("upstream")),
                StartFields.rights(unread, "rights", fields.get("rights")),
                StartFields.landed(unread, "readLanded", fields.get("readLanded")),
                StartFields.flag(unread, "projectServices", fields.get("projectServices")),
                StartFields.place(unread, "place", fields.get("place")),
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
                on(noGate),
                on(readOnly),
                on(allRepositories),
                false);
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
        return StartFields.given(unread, parameters);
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
     * @throws BadRequest Naming {@code short} for one that is no string.
     */
    public @Nullable String shortGiven() {
        return judged(unread, "short", short_);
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
     * Returns the reasoning effort.
     *
     * @return It, or {@code null} when none was given.
     * @throws BadRequest Naming {@code effort} for one that is no string.
     */
    public @Nullable String effortAsked() {
        return judged(unread, "effort", effort);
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
