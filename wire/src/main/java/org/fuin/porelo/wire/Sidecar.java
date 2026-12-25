package org.fuin.porelo.wire;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;

/**
 * What the launcher tells the OCI hooks about one container.
 *
 * <p>This is the whole contract between the {@code porelo} binary and the three hook binaries. They
 * share no other code and no library, so the file is the interface: the launcher writes it before
 * creating the container, and each hook reads it when the runtime fires.
 *
 * <p>Changing a field name changes that contract. The hooks are installed once and outlive any
 * single release of the CLI, so a rename must be treated as a protocol change, not a refactoring.
 *
 * @param version Schema version, so a newer hook can recognize an older file.
 * @param project Project name, for log messages and for the operator reading the file.
 * @param securityClass The project's security class, lower case.
 * @param rulesetFile Path to the generated nftables ruleset the nft hook loads.
 * @param poreloBinary Path to the {@code porelo} binary, so a hook can start the long-running
 *     helpers that need it. The hooks are static and make no native calls; anything that does has
 *     to be a separate process, and this is where they find it.
 * @param task Logical task, or null for older records.
 * @param projectShort Project spelling fixed when the task was created, or null.
 * @param taskShort Task spelling fixed when the task was created, or null.
 * @param stateDirectory Directory the hooks write their own state into.
 * @param limits The factors of the Porelo that started the task, which its hooks hand on as the
 *     limits line to whatever they start; written as {@link LimitFactors#line()} and read with
 *     {@link LimitFactors#parse}.
 * @param network The form of network the task was made with, {@link #NETWORK} for one made now, or
 *     null for one whose container was made for an earlier form and cannot come back.
 */
public record Sidecar(
        int version,
        String project,
        String securityClass,
        String rulesetFile,
        String poreloBinary,
        String stateDirectory,
        @org.jspecify.annotations.Nullable String task,
        @org.jspecify.annotations.Nullable String projectShort,
        @org.jspecify.annotations.Nullable String taskShort,
        LimitFactors limits,
        @org.jspecify.annotations.Nullable String network) {

    /**
     * The form of network a task is made with now: its names and web connections go to a resolver
     * and a proxy of its own on this host, and its firewall stands on its network interfaces.
     */
    public static final String NETWORK = "by-name-on-interface";

    /**
     * Constructor for a sidecar without an explicit logical task or short spellings, its factors
     * all at 1.0.
     */
    public Sidecar(
            int version,
            String project,
            String securityClass,
            String rulesetFile,
            String poreloBinary,
            String stateDirectory) {
        this(
                version,
                project,
                securityClass,
                rulesetFile,
                poreloBinary,
                stateDirectory,
                null,
                null,
                null,
                LimitFactors.DEFAULT,
                NETWORK);
    }

    /**
     * Current schema version.
     *
     * <p>Raised when a hook must not act on an older record. The hooks are installed from the same
     * package as the {@code porelo} binary, so the two are never out of step in a normal
     * installation.
     */
    public static final int VERSION = 3;

    /** OCI annotation the hooks are gated on, and whose value is the path to this file. */
    public static final String ANNOTATION = "org.fuin.porelo.sidecar";

    /**
     * Beside the sidecar, in the task's state directory: the id podman gave back when Porelo
     * created the task.
     *
     * <p><strong>What makes a container Porelo's task</strong> (2026-10-04): never its name, never
     * a label - anything that runs as the account can give a container either. Written once, right
     * after create and before the container first starts, so its hooks can compare it with the id
     * the runtime hands them.
     */
    public static final String RECORDED_ID = "container.id";

    /**
     * Returns whether podman printed a container id, as {@link #recordId} takes it.
     *
     * @param id What {@code podman create} printed.
     * @return Whether it is an id.
     */
    public static boolean isId(final String id) {
        return id.strip().matches("[0-9a-f]{12,64}");
    }

    /**
     * Records the id podman gave back for a task Porelo created.
     *
     * @param state The task's state directory.
     * @param id The container id.
     * @throws java.io.IOException Writing failed.
     */
    public static void recordId(final java.nio.file.Path state, final String id)
            throws java.io.IOException {
        if (!isId(id)) {
            throw new java.io.IOException("podman gave back no container id: '" + id.strip() + "'");
        }
        Directories.create(state);
        final java.nio.file.Path staged = state.resolve("." + RECORDED_ID + ".tmp");
        java.nio.file.Files.writeString(
                staged, id.strip() + "\n", java.nio.charset.StandardCharsets.UTF_8);
        java.nio.file.Files.move(
                staged,
                state.resolve(RECORDED_ID),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE);
    }

    /**
     * Returns the id Porelo recorded for a task.
     *
     * @param state The task's state directory.
     * @return The id, or {@code null} when Porelo recorded none - then it is no task of Porelo's.
     */
    public static @org.jspecify.annotations.Nullable String recordedId(
            final java.nio.file.Path state) {
        final java.nio.file.Path file = state.resolve(RECORDED_ID);
        try {
            if (!java.nio.file.Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
                return null;
            }
            final String id =
                    java.nio.file.Files.readString(file, java.nio.charset.StandardCharsets.UTF_8)
                            .strip();
            return id.matches("[0-9a-f]{12,64}") ? id : null;
        } catch (final java.io.IOException ex) {
            return null;
        }
    }

    /**
     * Label carrying the project a task belongs to.
     *
     * <p><strong>The same fact as in the sidecar, kept where it lives as long as the task
     * does.</strong> The sidecar is in {@code $XDG_RUNTIME_DIR}, which the system destroys when the
     * user's last session ends - so after a reboot every surviving container listed its project and
     * class as "-". The container itself is what the listing is about, so this is where the two
     * facts that identify it belong.
     */
    public static final String PROJECT_LABEL = "org.fuin.porelo.project";

    /** Logical task name; absent on containers created with the legacy encoding. */
    public static final String TASK_LABEL = "org.fuin.porelo.task";

    /** Label carrying the project's security class. See {@link #PROJECT_LABEL}. */
    public static final String CLASS_LABEL = "org.fuin.porelo.class";

    /**
     * Label carrying the repository this task works on. See {@link #PROJECT_LABEL}.
     *
     * <p>On the container rather than only in the sidecar, for the reason the other two are: a
     * listing has to say which repository a task is in after a reboot, and bringing a task back has
     * to carry it over. A container created before this existed carries no such label, which reads
     * as the project's own repository - the only one there was.
     */
    public static final String REPOSITORY_LABEL = "org.fuin.porelo.repository";

    /**
     * Label carrying the commit the task's configuration was verified at, or "" when nothing
     * verified it. See {@link #PROJECT_LABEL}.
     *
     * <p>On the container because the project moves on. <em>"What was this task actually running
     * under"</em> is asked after something has gone wrong, by which time the followed clone holds
     * something newer - and a question about a task must not be answered from a file that has
     * changed since.
     */
    public static final String COMMIT_LABEL = "org.fuin.porelo.commit";

    /**
     * Constructor with all data.
     *
     * @param version Schema version.
     * @param project Project name.
     * @param securityClass The project's security class, lower case.
     * @param rulesetFile Path to the generated nftables ruleset.
     * @param poreloBinary Path to the {@code porelo} binary.
     * @param stateDirectory Directory the hooks write their own state into.
     * @param task Logical task, or null.
     * @param projectShort Project spelling fixed when the task was created, or null.
     * @param taskShort Task spelling fixed when the task was created, or null.
     * @param limits The factors of the Porelo that started the task.
     * @param network The form of network the task was made with, or null for an earlier one.
     */
    public Sidecar {
        if (project.isBlank()) {
            throw new JsonException("The sidecar needs a project name");
        }
        if (rulesetFile.isBlank()) {
            throw new JsonException("The sidecar needs a ruleset file");
        }
    }

    /**
     * Renders this sidecar as JSON.
     *
     * @return The document.
     */
    public String toJson() {
        final Map<String, Object> map = new LinkedHashMap<>();
        map.put("version", Integer.valueOf(version));
        map.put("project", project);
        map.put("securityClass", securityClass);
        map.put("rulesetFile", rulesetFile);
        map.put("poreloBinary", poreloBinary);
        map.put("stateDirectory", stateDirectory);
        if (task != null) map.put("task", task);
        if (projectShort != null) map.put("projectShort", projectShort);
        if (taskShort != null) map.put("taskShort", taskShort);
        map.put("limits", limits.line());
        if (network != null) map.put("network", network);
        return Json.write(map);
    }

    private static @org.jspecify.annotations.Nullable String optionalString(
            Map<?, ?> map, String key) {
        return map.get(key) == null ? null : string(map, key);
    }

    /**
     * Reads a sidecar from JSON.
     *
     * @param json The document.
     * @return The sidecar.
     * @throws JsonException If the document is not a usable sidecar.
     */
    public static Sidecar fromJson(String json) {
        if (!(Json.parse(json) instanceof Map<?, ?> map)) {
            throw new JsonException("A sidecar must be a JSON object");
        }
        final int version = (int) number(map, "version");
        if (version != VERSION) {
            // Refusing an unknown version beats guessing at its meaning: the nft hook fails closed,
            // so a misread file is worse than no file.
            throw new JsonException(
                    "Unsupported sidecar version " + version + ", expected " + VERSION);
        }
        return new Sidecar(
                version,
                string(map, "project"),
                string(map, "securityClass"),
                string(map, "rulesetFile"),
                string(map, "poreloBinary"),
                string(map, "stateDirectory"),
                optionalString(map, "task"),
                optionalString(map, "projectShort"),
                optionalString(map, "taskShort"),
                limits(map),
                optionalString(map, "network"));
    }

    /** The limits line a hook hands on, refused rather than guessed when missing or bad. */
    private static LimitFactors limits(final Map<?, ?> map) {
        if (!map.containsKey("limits")) {
            // Written by a Porelo built before the line was handed on; never guessed at 1.0.
            throw new JsonException(
                    "Sidecar field 'limits' is missing: the task was started by an older Porelo and"
                            + " must be recreated");
        }
        final String line = string(map, "limits");
        try {
            return LimitFactors.parse(line);
        } catch (IllegalArgumentException ex) {
            throw new JsonException("Sidecar field 'limits': " + ex.getMessage());
        }
    }

    /**
     * Writes this sidecar to a file.
     *
     * @param file Target file.
     * @throws IOException If the file cannot be written.
     */
    public void writeTo(Path file) throws IOException {
        if (file.getParent() != null) {
            Directories.create(file.getParent());
        }
        Files.writeString(file, toJson(), StandardCharsets.UTF_8);
    }

    /**
     * Reads a sidecar from a file.
     *
     * @param file Source file.
     * @return The sidecar.
     * @throws IOException If the file cannot be read.
     */
    public static Sidecar readFrom(Path file) throws IOException {
        return fromJson(Files.readString(file, StandardCharsets.UTF_8));
    }

    private static String string(Map<?, ?> map, String key) {
        final Object value = map.get(key);
        if (!(value instanceof String text)) {
            throw new JsonException("Sidecar field '" + key + "' is missing or not a string");
        }
        return text;
    }

    private static double number(Map<?, ?> map, String key) {
        final Object value = map.get(key);
        if (!(value instanceof Number n)) {
            throw new JsonException("Sidecar field '" + key + "' is missing or not a number");
        }
        return n.doubleValue();
    }
}
