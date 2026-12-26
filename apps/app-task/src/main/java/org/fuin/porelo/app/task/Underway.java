package org.fuin.porelo.app.task;

import org.fuin.porelo.app.account.PackagesNeed;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.kernel.SelectedProvider;
import org.fuin.porelo.app.model.ImageChoice;
import org.fuin.porelo.app.taskstate.TaskWiring;
import org.fuin.porelo.core.project.Project;
import org.jspecify.annotations.Nullable;

/**
 * The values one start settles in one step and reads in a later one. Each is set once its step has
 * run, {@code null} included where none is the answer; read before that, it fails rather than
 * answer "none", so a step moved before the one that settles its input cannot go on. A {@link
 * TaskLaunch} makes a new one for every run of its steps.
 */
final class Underway {

    private final Value<Project> project = new Value<>("project");

    private final Value<java.nio.file.Path> projectFile = new Value<>("projectFile");

    private final Value<org.fuin.porelo.core.project.Repository> repository =
            new Value<>("repository");

    private final Value<Boolean> gated = new Value<>("gated");

    private final Value<Project> settled = new Value<>("settled");

    private final Value<Project> asDeclared = new Value<>("asDeclared");

    private final Value<ImageChoice> image = new Value<>("image");

    private final Value<org.fuin.porelo.core.project.ProjectException> previewRefusal =
            new Value<>("previewRefusal");

    private final Value<java.util.Map<String, String>> projectOrigins =
            new Value<>("projectOrigins");

    private final Value<java.util.List<PackagesNeed.Resolved>> readBy = new Value<>("readBy");

    private final Value<java.util.List<org.fuin.porelo.agent.api.ContainerFile>> toolFiles =
            new Value<>("toolFiles");

    private final Value<java.util.Map<String, String>> declaredOrAdded =
            new Value<>("declaredOrAdded");

    private final Value<TaskWorkspace> workspace = new Value<>("workspace");

    private final Value<org.fuin.porelo.runtime.ImageLayers> layers = new Value<>("layers");

    private final Value<org.fuin.porelo.agent.api.InstalledAgent> selected =
            new Value<>("selected");

    private final Value<TaskWiring> taskWiring = new Value<>("taskWiring");

    private final Value<java.util.Map<String, String>> environmentCache =
            new Value<>("environmentCache");

    private final Value<SelectedProvider> serving = new Value<>("serving");

    private final Value<java.util.List<String>> domains = new Value<>("domains");

    private final Value<java.util.Map<String, String>> origins = new Value<>("origins");

    private final Value<McpWiring.Endpoint> mcp = new Value<>("mcp");

    private final Value<CredentialWiring.CredentialPlumbing> plumbing = new Value<>("plumbing");

    private final Value<java.util.List<PackagesNeed.Resolved>> served = new Value<>("served");

    private final Value<CredentialWiring.RepositoryPlumbing> repositories =
            new Value<>("repositories");

    private final Value<TaskCertification.Issued> issued = new Value<>("issued");

    /**
     * The project the start reads, its image applied once the image is settled.
     *
     * @return It, as its step settled it.
     */
    Project project() {
        return java.util.Objects.requireNonNull(project.get(), "project");
    }

    /**
     * The project the start reads, for what may ask before it is read.
     *
     * @return It, or {@code null} until its step settled it.
     */
    @Nullable Project projectRead() {
        return project.set ? project.get() : null;
    }

    /**
     * Settles project.
     *
     * @param value The project the start reads, its image applied once the image is settled.
     */
    void project(final Project value) {
        project.set(value);
    }

    /**
     * The project file the start reads: the organization's when it judged one.
     *
     * @return It, as its step settled it.
     */
    java.nio.file.Path projectFile() {
        return java.util.Objects.requireNonNull(projectFile.get(), "projectFile");
    }

    /**
     * Settles projectFile.
     *
     * @param value The project file the start reads: the organization's when it judged one.
     */
    void projectFile(final java.nio.file.Path value) {
        projectFile.set(value);
    }

    /**
     * The repository the task works on.
     *
     * @return It, as its step settled it.
     */
    org.fuin.porelo.core.project.Repository repository() {
        return java.util.Objects.requireNonNull(repository.get(), "repository");
    }

    /**
     * Settles repository.
     *
     * @param value The repository the task works on.
     */
    void repository(final org.fuin.porelo.core.project.Repository value) {
        repository.set(value);
    }

    /**
     * Whether the task works behind a gate.
     *
     * @return It, as its step settled it.
     */
    boolean gated() {
        return java.util.Objects.requireNonNull(gated.get(), "gated");
    }

    /**
     * Settles gated.
     *
     * @param value Whether the task works behind a gate.
     */
    void gated(final boolean value) {
        gated.set(value);
    }

    /**
     * The project with a repository's own settings added, before its image is applied.
     *
     * @return It, as its step settled it.
     */
    Project settled() {
        return java.util.Objects.requireNonNull(settled.get(), "settled");
    }

    /**
     * Settles settled.
     *
     * @param value The project with a repository's own settings added, before its image is applied.
     */
    void settled(final Project value) {
        settled.set(value);
    }

    /**
     * The project as its file declares it, before any repository's own settings.
     *
     * @return It, as its step settled it.
     */
    Project asDeclared() {
        return java.util.Objects.requireNonNull(asDeclared.get(), "asDeclared");
    }

    /**
     * Settles asDeclared.
     *
     * @param value The project as its file declares it, before any repository's own settings.
     */
    void asDeclared(final Project value) {
        asDeclared.set(value);
    }

    /**
     * The image the task is built from: the preview's, then the one read after the fetch.
     *
     * @return It, as its step settled it.
     */
    ImageChoice image() {
        return java.util.Objects.requireNonNull(image.get(), "image");
    }

    /**
     * Settles image.
     *
     * @param value The image the task is built from: the preview's, then the one read after the
     *     fetch.
     */
    void image(final ImageChoice value) {
        image.set(value);
    }

    /**
     * Why the preview could not read the image from the mirror, or {@code null}.
     *
     * @return It, as its step settled it.
     */
    org.fuin.porelo.core.project.@Nullable ProjectException previewRefusal() {
        return previewRefusal.get();
    }

    /**
     * Settles previewRefusal.
     *
     * @param value Why the preview could not read the image from the mirror, or {@code null}.
     */
    void previewRefusal(final org.fuin.porelo.core.project.@Nullable ProjectException value) {
        previewRefusal.set(value);
    }

    /**
     * What the project lets the task reach, each with where it came from.
     *
     * @return It, as its step settled it.
     */
    java.util.Map<String, String> projectOrigins() {
        return java.util.Objects.requireNonNull(projectOrigins.get(), "projectOrigins");
    }

    /**
     * Settles projectOrigins.
     *
     * @param value What the project lets the task reach, each with where it came from.
     */
    void projectOrigins(final java.util.Map<String, String> value) {
        projectOrigins.set(value);
    }

    /**
     * The project's tool repositories, each with the credential that reads it.
     *
     * @return It, as its step settled it.
     */
    java.util.List<PackagesNeed.Resolved> readBy() {
        return java.util.Objects.requireNonNull(readBy.get(), "readBy");
    }

    /**
     * Settles readBy.
     *
     * @param value The project's tool repositories, each with the credential that reads it.
     */
    void readBy(final java.util.List<PackagesNeed.Resolved> value) {
        readBy.set(value);
    }

    /**
     * The tool settings placed in a container made now.
     *
     * @return It, as its step settled it.
     */
    java.util.List<org.fuin.porelo.agent.api.ContainerFile> toolFiles() {
        return java.util.Objects.requireNonNull(toolFiles.get(), "toolFiles");
    }

    /**
     * Settles toolFiles.
     *
     * @param value The tool settings placed in a container made now.
     */
    void toolFiles(final java.util.List<org.fuin.porelo.agent.api.ContainerFile> value) {
        toolFiles.set(value);
    }

    /**
     * The credentials the project declares and the run adds, by name.
     *
     * @return It, as its step settled it.
     */
    java.util.Map<String, String> declaredOrAdded() {
        return java.util.Objects.requireNonNull(declaredOrAdded.get(), "declaredOrAdded");
    }

    /**
     * Settles declaredOrAdded.
     *
     * @param value The credentials the project declares and the run adds, by name.
     */
    void declaredOrAdded(final java.util.Map<String, String> value) {
        declaredOrAdded.set(value);
    }

    /**
     * The workspace behind the task's gate, or {@code null} when it has none.
     *
     * @return It, as its step settled it.
     */
    @Nullable TaskWorkspace workspace() {
        return workspace.get();
    }

    /**
     * Settles workspace.
     *
     * @param value The workspace behind the task's gate, or {@code null} when it has none.
     */
    void workspace(final @Nullable TaskWorkspace value) {
        workspace.set(value);
    }

    /**
     * The layers the task's image is built from.
     *
     * @return It, as its step settled it.
     */
    org.fuin.porelo.runtime.ImageLayers layers() {
        return java.util.Objects.requireNonNull(layers.get(), "layers");
    }

    /**
     * Settles layers.
     *
     * @param value The layers the task's image is built from.
     */
    void layers(final org.fuin.porelo.runtime.ImageLayers value) {
        layers.set(value);
    }

    /**
     * The agent the task runs, or {@code null} when none runs in it.
     *
     * @return It, as its step settled it.
     */
    org.fuin.porelo.agent.api.@Nullable InstalledAgent selected() {
        return selected.get();
    }

    /**
     * Settles selected.
     *
     * @param value The agent the task runs, or {@code null} when none runs in it.
     */
    void selected(final org.fuin.porelo.agent.api.@Nullable InstalledAgent value) {
        selected.set(value);
    }

    /**
     * The gate's address, its port and the mailbox the container is wired to.
     *
     * @return It, as its step settled it.
     */
    TaskWiring taskWiring() {
        return java.util.Objects.requireNonNull(taskWiring.get(), "taskWiring");
    }

    /**
     * Settles taskWiring.
     *
     * @param value The gate's address, its port and the mailbox the container is wired to.
     */
    void taskWiring(final TaskWiring value) {
        taskWiring.set(value);
    }

    /**
     * The environment the container is given, filled step by step.
     *
     * @return It, as its step settled it.
     */
    java.util.Map<String, String> environmentCache() {
        return java.util.Objects.requireNonNull(environmentCache.get(), "environmentCache");
    }

    /**
     * Settles environmentCache.
     *
     * @param value The environment the container is given, filled step by step.
     */
    void environmentCache(final java.util.Map<String, String> value) {
        environmentCache.set(value);
    }

    /**
     * The provider the agent is brokered to, or {@code null}.
     *
     * @return It, as its step settled it.
     */
    @Nullable SelectedProvider serving() {
        return serving.get();
    }

    /**
     * Settles serving.
     *
     * @param value The provider the agent is brokered to, or {@code null}.
     */
    void serving(final @Nullable SelectedProvider value) {
        serving.set(value);
    }

    /**
     * The hosts the task may reach.
     *
     * @return It, as its step settled it.
     */
    java.util.List<String> domains() {
        return java.util.Objects.requireNonNull(domains.get(), "domains");
    }

    /**
     * Settles domains.
     *
     * @param value The hosts the task may reach.
     */
    void domains(final java.util.List<String> value) {
        domains.set(value);
    }

    /**
     * What the task may reach, each with where it came from.
     *
     * @return It, as its step settled it.
     */
    java.util.Map<String, String> origins() {
        return java.util.Objects.requireNonNull(origins.get(), "origins");
    }

    /**
     * Settles origins.
     *
     * @param value What the task may reach, each with where it came from.
     */
    void origins(final java.util.Map<String, String> value) {
        origins.set(value);
    }

    /**
     * The task's MCP endpoint, or {@code null} when its project allows none.
     *
     * @return It, as its step settled it.
     */
    McpWiring.@Nullable Endpoint mcp() {
        return mcp.get();
    }

    /**
     * Settles mcp.
     *
     * @param value The task's MCP endpoint, or {@code null} when its project allows none.
     */
    void mcp(final McpWiring.@Nullable Endpoint value) {
        mcp.set(value);
    }

    /**
     * The credential broker started for the task, or {@code null}.
     *
     * @return It, as its step settled it.
     */
    CredentialWiring.@Nullable CredentialPlumbing plumbing() {
        return plumbing.get();
    }

    /**
     * Settles plumbing.
     *
     * @param value The credential broker started for the task, or {@code null}.
     */
    void plumbing(final CredentialWiring.@Nullable CredentialPlumbing value) {
        plumbing.set(value);
    }

    /**
     * The package repositories the task's broker is to serve.
     *
     * @return It, as its step settled it.
     */
    java.util.List<PackagesNeed.Resolved> served() {
        return java.util.Objects.requireNonNull(served.get(), "served");
    }

    /**
     * Settles served.
     *
     * @param value The package repositories the task's broker is to serve.
     */
    void served(final java.util.List<PackagesNeed.Resolved> value) {
        served.set(value);
    }

    /**
     * The package repositories' broker, or {@code null}.
     *
     * @return It, as its step settled it.
     */
    CredentialWiring.@Nullable RepositoryPlumbing repositories() {
        return repositories.get();
    }

    /**
     * Settles repositories.
     *
     * @param value The package repositories' broker, or {@code null}.
     */
    void repositories(final CredentialWiring.@Nullable RepositoryPlumbing value) {
        repositories.set(value);
    }

    /**
     * The task's certificate and key, or {@code null} when it has none.
     *
     * @return It, as its step settled it.
     */
    TaskCertification.@Nullable Issued issued() {
        return issued.get();
    }

    /**
     * Settles issued.
     *
     * @param value The task's certificate and key, or {@code null} when it has none.
     */
    void issued(final TaskCertification.@Nullable Issued value) {
        issued.set(value);
    }

    /**
     * One value a step settles; read before it is set, it fails.
     *
     * @param <T> What it holds.
     */
    private static final class Value<T> {

        private final String name;

        private boolean set;

        private @Nullable T value;

        private Value(final String name) {
            this.name = name;
        }

        private void set(final @Nullable T value) {
            this.value = value;
            this.set = true;
        }

        private @Nullable T get() {
            if (!set) {
                throw new IllegalStateException(name + " is read before the step that settles it");
            }
            return value;
        }
    }
}
