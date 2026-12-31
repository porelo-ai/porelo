package org.fuin.porelo.runtime;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.fuin.porelo.core.process.Command;
import org.fuin.porelo.core.process.CommandException;
import org.fuin.porelo.core.process.CommandResult;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.ImageInstruction;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.runtime.container.ImageProgress;
import org.fuin.porelo.runtime.container.Rebuild;
import org.fuin.porelo.runtime.container.TaskImages;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.LimitFactors;
import org.jspecify.annotations.Nullable;

/** A task's images through podman, with its limits and factors. */
final class PodmanImages implements TaskImages {

    /** How long loading one image a recipe names may take. */
    static final Duration LOAD_LIMIT = Duration.ofMinutes(10);

    /** How long building an image may take. */
    static final Duration BUILD_LIMIT = Duration.ofMinutes(10);

    private static final Pattern COPIED_IMAGE =
            Pattern.compile(
                    "(?i:COPY)\\s.*?--from=([a-z0-9][a-z0-9._/:-]*@sha256:[0-9a-f]{64})(?:\\s.*)?");

    /** What podman puts before the name of an image built on this machine. */
    private static final String LOCAL = "localhost/";

    private final PodmanSettings settings;

    /**
     * Constructor with the settings of the runtime it acts for.
     *
     * @param settings The runtime's settings.
     */
    PodmanImages(final PodmanSettings settings) {
        this.settings = settings;
    }

    /**
     * Constructor using the {@code podman} on the path, under the default factors.
     *
     * @param runner Runs the commands.
     */
    PodmanImages(final CommandRunner runner) {
        this(
                new PodmanSettings(
                        runner,
                        "podman",
                        null,
                        System::getenv,
                        null,
                        null,
                        () -> LimitFactors.DEFAULT,
                        PodmanSettings.PROCESS_TABLE));
    }

    /**
     * Returns these images with their limits under the account's factors.
     *
     * @param factors The factors.
     * @return The images.
     */
    PodmanImages limitedBy(final LimitFactors factors) {
        return new PodmanImages(settings.withLimits(() -> factors));
    }

    /**
     * Builds the task image for a project.
     *
     * @param project The project.
     * @param contextDirectory Directory the Containerfile is written into and built from.
     * @return Name of the built image.
     */
    String buildImage(final Project project, final Path contextDirectory) {
        return buildImage(project, contextDirectory, ImageLayers.none());
    }

    /**
     * Builds the task image for a project, including layers contributed from outside.
     *
     * @param project The project.
     * @param contextDirectory Directory the Containerfile is written into and built from.
     * @param layers What the agent and the project contribute.
     * @return Name of the built image.
     */
    String buildImage(
            final Project project, final Path contextDirectory, final ImageLayers layers) {
        return buildImage(project, contextDirectory, layers, Rebuild.CACHED);
    }

    /**
     * Builds a project's task image, discarding as much of the previous build as asked.
     *
     * @param project The project.
     * @param contextDirectory Where the Containerfile is written.
     * @param layers What the agent and the project contribute.
     * @param rebuild How much to discard.
     * @return The image name.
     */
    String buildImage(
            final Project project,
            final Path contextDirectory,
            final ImageLayers layers,
            final Rebuild rebuild) {
        return build(project, contextDirectory, layers, rebuild, line -> {});
    }

    /**
     * Builds the task image and hands on what the recipe says of a mirror it left.
     *
     * @param project The project.
     * @param contextDirectory Where the Containerfile is written.
     * @param layers What the agent and the project contribute.
     * @param rebuild How much to discard.
     * @param noted Takes each line the recipe prints as its own, once the build has passed.
     * @return The image name.
     */
    @Override
    public org.fuin.porelo.runtime.container.Terminal building(
            final Project project,
            final Path contextDirectory,
            final ImageLayers layers,
            final org.fuin.porelo.runtime.container.Rebuild rebuild) {
        return org.fuin.porelo.runtime.container.Terminal.of(
                buildArguments(project, contextDirectory, layers, rebuild));
    }

    @Override
    public String build(
            final Project project,
            final Path contextDirectory,
            final ImageLayers layers,
            final Rebuild rebuild,
            final Consumer<String> noted,
            final ImageProgress progress) {
        final BuildSteps steps = new BuildSteps(Containerfile.steps(project, layers), progress);
        final CommandResult result;
        steps.loading();
        try {
            load(project, layers, steps::image);
            final Command command =
                    Command.of(buildArguments(project, contextDirectory, layers, rebuild))
                            .withLimitInstead(buildLimit(settings.limits().get()));
            result =
                    settings.runner()
                            .followOutput(command, BuildSteps::tells, steps::line)
                            .orFail();
        } catch (final RuntimeException | Error ex) {
            steps.ended(ex);
            throw ex;
        }
        steps.ended(null);
        (result.standardOutput() + "\n" + result.standardError())
                .lines()
                .filter(line -> line.startsWith("porelo: "))
                .map(PodmanImages::shown)
                .forEach(noted);
        return project.imageName();
    }

    /**
     * Loads the images a task image is built from that are not on this machine, each within a limit
     * of its own, so a registry that stalls ends the wait and is named.
     *
     * <p>podman alone waits on a silent registry without an end. A mirror it is configured with
     * ({@code registries.conf}) is its second source when one refuses; it leaves none that stalls.
     *
     * <p>One the project names is refused when it is made for another processor than this
     * machine's.
     *
     * @param project The project.
     * @param layers What the agent and the project contribute.
     */
    @Override
    public void load(final Project project, final ImageLayers layers) {
        load(project, layers, there -> {});
    }

    private void load(
            final Project project, final ImageLayers layers, final Consumer<Boolean> asked) {
        final Set<String> named = new LinkedHashSet<>();
        named.add(project.baseImage());
        named.addAll(copied(layers.ofProject()));
        final Set<String> images = new LinkedHashSet<>();
        images.add(project.baseImage());
        for (final List<String> part :
                List.of(layers.asRoot(), layers.ofProject(), layers.asAgent())) {
            images.addAll(copied(part));
        }
        for (final String image : images) {
            load(image, asked);
            if (named.contains(image)) {
                checkProcessor(image, podmanName(System.getProperty("os.arch")));
            }
        }
    }

    /** Returns the images some lines copy from, in order. */
    private static Set<String> copied(final List<String> lines) {
        return ImageInstruction.of(String.join("\n", lines).lines().toList()).stream()
                .map(ImageInstruction::text)
                .map(COPIED_IMAGE::matcher)
                .filter(Matcher::matches)
                .map(found -> found.group(1))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Refuses an image that is not made for a machine's processor: podman only warns of one and
     * fails at the first program the build runs from it, or not at all where it runs none.
     *
     * @param image The image, which is on this machine.
     * @param machine The machine's architecture, as podman names it.
     * @throws MadeForAnotherProcessor If it is made for another one, or podman does not say.
     */
    void checkProcessor(final String image, final String machine) {
        final CommandResult result =
                settings.runner()
                        .run(
                                settings.podman(
                                        "image",
                                        "inspect",
                                        "--format",
                                        "{{.Architecture}}",
                                        image));
        final String made = shown(result.trimmedOutput());
        if (!result.successful() || made.isBlank()) {
            throw new MadeForAnotherProcessor(
                    "podman does not say which processor the image "
                            + image
                            + " is made for, and this machine is "
                            + machine
                            + ": "
                            + said(result.standardError()));
        }
        if (!made.equals(machine)) {
            throw new MadeForAnotherProcessor(
                    "the image "
                            + image
                            + " is made for "
                            + made
                            + ", and this machine is "
                            + machine);
        }
    }

    /**
     * Returns podman's name for an architecture.
     *
     * @param architecture What Java calls it, as {@code os.arch} says.
     * @return Podman's name; the same where the two agree.
     */
    static String podmanName(final String architecture) {
        return switch (architecture) {
            case "x86_64" -> "amd64";
            case "aarch64" -> "arm64";
            default -> architecture;
        };
    }

    /**
     * Loads one image that is not on this machine, within its limit.
     *
     * <p>A build of FROM alone, not {@code podman pull}: that one reads its argument as a transport
     * too, and would take a file of this machine for an image. It leaves no image of its own.
     *
     * @param image The image.
     * @throws ContainerException If it is not loaded within its limit, or cannot be.
     */
    @Override
    public void load(final String image) {
        load(image, there -> {});
    }

    private void load(final String image, final Consumer<Boolean> asked) {
        final boolean there = has(image);
        asked.accept(there);
        if (there) {
            return;
        }
        final Duration limit = settings.limits().get().services(LOAD_LIMIT);
        Path empty = null;
        try {
            empty = Files.createTempDirectory("porelo-load-");
            settings.runner()
                    .runOrFail(
                            settings.podman("build", "--quiet", "--file", "-", empty.toString())
                                    .withInput("FROM " + image + "\n")
                                    .withLimitInstead(limit));
        } catch (final IOException ex) {
            throw new ContainerException("Cannot make a directory to load " + image + " with", ex);
        } catch (final CommandException ex) {
            if (ex.cancelled()) {
                throw ex;
            }
            throw new ContainerException(
                    "the image "
                            + image
                            + (ex.timedOut()
                                    ? " was not loaded: its registry, or a mirror registries.conf"
                                            + " names, did not deliver it within "
                                            + minutes(limit)
                                    : " could not be loaded: " + said(ex.standardError())),
                    ex);
        } finally {
            if (empty != null) {
                empty.toFile().delete();
            }
        }
    }

    private static String minutes(final Duration limit) {
        return limit.toSeconds() % 60 == 0
                ? limit.toMinutes() + (limit.toMinutes() == 1 ? " minute" : " minutes")
                : limit.toSeconds() + " seconds";
    }

    /**
     * What podman said last, for a person: no control character, no user or query of an address.
     */
    static String said(final String standardError) {
        final List<String> lines =
                standardError.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        if (lines.isEmpty()) {
            return "podman said nothing";
        }
        return shown(lines.getLast());
    }

    private static String shown(final String line) {
        final String clean =
                line.replaceAll("\\p{C}", " ")
                        .replaceAll("://[^/@\\s]*@", "://")
                        .replaceAll("\\?[^\\s\"]*", "?...");
        return clean.length() > 400 ? clean.substring(0, 400) + "..." : clean;
    }

    /**
     * Returns how long building an image may take: under {@code machines}, since it runs a program,
     * or under {@code services} where that is longer, since the downloads inside it follow that.
     *
     * @param limits The factors.
     * @return {@link #BUILD_LIMIT} under the larger of the two.
     */
    static Duration buildLimit(final LimitFactors limits) {
        final Duration machines = limits.machines(BUILD_LIMIT);
        final Duration services = limits.services(BUILD_LIMIT);
        return machines.compareTo(services) < 0 ? services : machines;
    }

    /**
     * Writes the Containerfile and returns the command that would build it.
     *
     * @param project The project.
     * @param contextDirectory Where the Containerfile is written.
     * @param layers What the agent and the project contribute.
     * @param rebuild How much of any previous build to discard.
     * @return The executable and its arguments.
     */
    List<String> buildArguments(
            final Project project,
            final Path contextDirectory,
            final ImageLayers layers,
            final Rebuild rebuild) {
        final Path containerfile = contextDirectory.resolve("Containerfile");
        try {
            Directories.create(contextDirectory);
            Files.writeString(
                    containerfile,
                    Containerfile.render(project, layers, settings.limits().get()),
                    StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new ContainerException("Cannot write " + containerfile, ex);
        }
        final List<String> arguments =
                new ArrayList<>(
                        List.of(
                                settings.executable(),
                                "build",
                                "--tag",
                                project.imageName(),
                                "--file",
                                containerfile.toString()));
        final String cpuLimit = project.limits().cpus();
        if (cpuLimit != null) {
            final BigDecimal cpus = new BigDecimal(cpuLimit);
            final String memory = project.limits().memory();
            if (memory != null) {
                arguments.add("--memory");
                arguments.add(memory);
            }
            final int period = 100000;
            arguments.addAll(
                    List.of(
                            "--cpu-period",
                            String.valueOf(period),
                            "--cpu-quota",
                            cpus.multiply(BigDecimal.valueOf(period))
                                    .setScale(0, RoundingMode.DOWN)
                                    .toPlainString()));
            arguments.addAll(
                    List.of("--build-arg", "OMP_NUM_THREADS=" + Limits.threadHint(cpuLimit)));
        }
        if (rebuild == Rebuild.EVERYTHING) {
            arguments.add("--no-cache");
        } else if (rebuild == Rebuild.AGENT) {
            // A value podman has not seen before. The clock is enough: this only has to differ from
            // whatever the last build used, and nothing in the image reads it.
            arguments.add("--build-arg");
            arguments.add(Containerfile.LAYER_EPOCH + "=" + Instant.now().toEpochMilli());
        }
        arguments.add(contextDirectory.toString());
        return List.copyOf(arguments);
    }

    /**
     * Tells whether an image is present locally.
     *
     * @param image Image name, with or without a tag.
     * @return {@code true} if podman knows the image.
     */
    @Override
    public boolean has(final String image) {
        return settings.runner().run(settings.podman("image", "exists", image)).successful();
    }

    /**
     * Returns the id an image name resolves to now.
     *
     * @param image Image name or tag.
     * @return Image id, or empty if there is no such image.
     */
    @Override
    public Optional<String> id(final String image) {
        final CommandResult result =
                settings.runner()
                        .run(settings.podman("image", "inspect", "--format", "{{.Id}}", image));
        return result.successful() && !result.trimmedOutput().isBlank()
                ? Optional.of(result.trimmedOutput())
                : Optional.empty();
    }

    @Override
    public Optional<String> digest(final String image) {
        final CommandResult result =
                settings.runner()
                        .run(settings.podman("image", "inspect", "--format", "{{.Digest}}", image));
        return result.successful() && result.trimmedOutput().matches("sha256:[0-9a-f]{64}")
                ? Optional.of(result.trimmedOutput())
                : Optional.empty();
    }

    /**
     * Returns when an image was built.
     *
     * @param image Image name, tag or id.
     * @return The time, ISO-8601, or empty when there is no such image.
     */
    @Override
    public Optional<String> built(final String image) {
        final CommandResult result =
                settings.runner()
                        .run(
                                settings.podman(
                                        "image",
                                        "inspect",
                                        "--format",
                                        "{{.Created.Format \"2006-01-02T15:04:05Z07:00\"}}",
                                        image));
        return result.successful() && !result.trimmedOutput().isBlank()
                ? Optional.of(result.trimmedOutput())
                : Optional.empty();
    }

    /**
     * Removes a project image, if it is there.
     *
     * <p>An image that is not there is the outcome asked for, not a failure - the same rule as
     * removing a container. A project whose image was never built, or was pruned, must not make a
     * deletion look as though it went wrong.
     *
     * @param image Image name.
     * @return {@code true} if podman removed something.
     */
    @Override
    public boolean remove(final String image) {
        return settings.runner().run(settings.podman("rmi", "--force", image)).successful();
    }

    @Override
    public boolean removeUnused(final String image) {
        return settings.runner().run(settings.podman("rmi", image)).successful();
    }

    /**
     * Lists the project images Porelo has built, by name.
     *
     * <p>One call rather than {@link #has} per project. Anything reporting on every project asks
     * this once: a subprocess per project is a cost nothing on screen explains, and the interface
     * re-asks for the project list after every task start and every approval.
     *
     * @return Image names, as {@code porelo/<project>}, possibly empty.
     */
    @Override
    public Set<String> list() {
        return names(settings.runner().run(listing()));
    }

    @Override
    public Map<String, Optional<String>> recipes() {
        final Map<String, Optional<String>> recipes = new LinkedHashMap<>();
        for (final String image : names(settings.listing(listing()))) {
            recipes.put(image, recipe(settings.runner().run(inspection(image)).orFail()));
        }
        return recipes;
    }

    private Command listing() {
        return settings.podman("images", "--format", "{{.Repository}}");
    }

    private static Set<String> names(final CommandResult listed) {
        return listed.standardOutput()
                .lines()
                .map(String::strip)
                // podman names an image it built here 'localhost/porelo/<project>'. Kept only when
                // it began 'porelo/', not one was found: every project read as never prepared, and
                // an unfollow never named its image.
                .map(name -> name.startsWith(LOCAL) ? name.substring(LOCAL.length()) : name)
                .filter(name -> name.startsWith("porelo/"))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    /**
     * Returns what an image records about the recipe it was built from.
     *
     * <p>Empty when there is no such image, and also when the image predates the label - an older
     * image cannot be called stale on the strength of a label nobody wrote, so it reads as built
     * and unknown rather than as out of date.
     *
     * @param image Image name or tag.
     * @return The recipe fingerprint, or empty.
     */
    @Override
    public Optional<String> recipe(final String image) {
        final CommandResult result = settings.runner().run(inspection(image));
        return result.successful() ? recipe(result) : Optional.empty();
    }

    private Command inspection(final String image) {
        return settings.podman(
                "image",
                "inspect",
                "--format",
                "{{index .Labels \"org.fuin.porelo.recipe\"}}",
                image);
    }

    private static Optional<String> recipe(final CommandResult result) {
        final String label = result.trimmedOutput();
        // podman prints "<no value>" for a label an image does not carry.
        return label.isBlank() || label.startsWith("<") ? Optional.empty() : Optional.of(label);
    }

    /**
     * Returns what an image records about the settings it was built with.
     *
     * @param image Image name, tag or id.
     * @return The settings, or empty when there is no such image or it recorded none it can say.
     */
    @Override
    public Optional<ImageSettings> settings(final String image) {
        final CommandResult result =
                settings.runner()
                        .run(
                                settings.podman(
                                        "image",
                                        "inspect",
                                        "--format",
                                        "{{index .Labels \"" + ImageSettings.LABEL + "\"}}",
                                        image));
        return result.successful() ? ImageSettings.parse(result.trimmedOutput()) : Optional.empty();
    }

    @Override
    public java.util.OptionalLong hostUser(final String id, final String user) {
        // Asked of the image itself: which number its agent has is the image's own business.
        final CommandResult asked =
                settings.runner()
                        .run(
                                settings.podman(
                                        "run",
                                        "--rm",
                                        "--pull=never",
                                        "--network=none",
                                        "--cap-drop=ALL",
                                        "--security-opt=no-new-privileges",
                                        "--entrypoint=id",
                                        id,
                                        "-u",
                                        user));
        final String inside = asked.trimmedOutput();
        if (!asked.successful() || !inside.matches("[0-9]{1,10}")) {
            return java.util.OptionalLong.empty();
        }
        final CommandResult mapped =
                settings.runner()
                        .run(settings.podman("info", "--format", "{{json .Host.IDMappings}}"));
        return mapped.successful()
                ? mapped(mapped.trimmedOutput(), Long.parseLong(inside))
                : java.util.OptionalLong.empty();
    }

    /** Reads podman's own mapping of the numbers inside a container to this host's. */
    private static java.util.OptionalLong mapped(final String mappings, final long inside) {
        try {
            if (org.fuin.porelo.contracts.base.Json.parse(mappings) instanceof Map<?, ?> map
                    && map.get("uidmap") instanceof List<?> ranges) {
                for (final Object each : ranges) {
                    if (each instanceof Map<?, ?> range) {
                        final long first = number(range.get("container_id"));
                        if (inside >= first && inside - first < number(range.get("size"))) {
                            return java.util.OptionalLong.of(
                                    number(range.get("host_id")) + inside - first);
                        }
                    }
                }
            }
        } catch (final RuntimeException ex) {
            // Not what podman writes: then nothing is known.
            return java.util.OptionalLong.empty();
        }
        return java.util.OptionalLong.empty();
    }

    private static long number(final @Nullable Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        throw new IllegalArgumentException("not a number: " + value);
    }
}
