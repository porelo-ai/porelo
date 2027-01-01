package org.fuin.porelo.runtime.recording;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.fuin.porelo.runtime.PinnedBinary;
import org.fuin.porelo.runtime.container.BuildContainers;
import org.fuin.porelo.runtime.container.ContainerRuntime;
import org.fuin.porelo.runtime.container.Guarantee;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.RuntimeFacts;
import org.fuin.porelo.runtime.container.RuntimeHost;
import org.fuin.porelo.runtime.container.TaskCommands;
import org.fuin.porelo.runtime.container.TaskContainers;
import org.fuin.porelo.runtime.container.TaskFiles;
import org.fuin.porelo.runtime.container.TaskImages;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.runtime.container.TaskProcesses;
import org.fuin.porelo.runtime.container.TaskRestarts;
import org.fuin.porelo.runtime.container.TaskSessions;
import org.jspecify.annotations.Nullable;

/**
 * A container runtime in memory, for tests of Porelo's areas: it starts, lists and stops tasks
 * without a process, records what it was asked, and knows no runtime's flags. Its roles share one
 * {@link State}, so a task one role made is the task the others see.
 */
public final class RecordingRuntime implements ContainerRuntime {

    /** What the runtime holds, shared by its roles; a test sets it up and reads it back. */
    public static final class State {

        /** The tasks by container name, in the order they were made. */
        public final Map<String, Task> tasks = new LinkedHashMap<>();

        /** The images by name. */
        public final Map<String, Image> images = new LinkedHashMap<>();

        /**
         * What was asked, one line per call: the role's method and its container or image. A
         * command that asks from several threads adds to it from each.
         */
        public final List<String> asked = java.util.Collections.synchronizedList(new ArrayList<>());

        /** The login containers by name, held apart from the tasks as Porelo keeps them apart. */
        public final Map<String, Task> logins = new LinkedHashMap<>();

        /** How many containers and images it made, which gives each one an id of its own. */
        public int made;

        /** The version it reports. */
        public String version = "0.0.0-recording";

        /** The promises it says it keeps for a task; every one unless a test takes one away. */
        public final Set<Guarantee> guarantees = EnumSet.allOf(Guarantee.class);

        /** Whether it starts a stopped task again; it does unless a test says otherwise. */
        public boolean restarts = true;

        /** Why it says it cannot keep Porelo's promises, or {@code null} when it is supported. */
        public @Nullable String unsupported;

        /** Whether it gives its containers an SELinux label. */
        public boolean selinuxLabels;

        /** Whether a container can have folders of this machine mounted. */
        public boolean sharesFolders = true;

        /** The address a container reaches this host at, or {@code null} when it cannot be told. */
        public @Nullable String hostAddress = "169.254.1.2";

        /**
         * How a rootless container reaches the network, or {@code null} when it cannot be asked.
         */
        public @Nullable String rootlessNetwork = "pasta";

        /** Where it keeps its images' layers, or {@code null} when it does not say. */
        public java.nio.file.@Nullable Path layers;

        /** The number a task's user has on this host, or {@code null} when it does not say. */
        public @Nullable Long hostUser;

        /** What a probe of a task's network block answers; holding unless a test says otherwise. */
        public ProbeResult probe = new ProbeResult.Holds();

        /** What the last probe of a task's network block was asked to try. */
        public TaskNetwork.@Nullable Target probed;

        /** What a probe does instead of answering {@link #probe}, where a test sets it. */
        public java.util.function.@Nullable Supplier<ProbeResult> probing;

        /**
         * The container calls the runtime refuses, by method ({@code create}, {@code start}, {@code
         * remove}, {@code forceRemove}), each with why; none unless a test names them.
         */
        public final Map<String, String> refusing = new LinkedHashMap<>();

        /**
         * What runs while a container call is under way, by method ({@code create}, {@code start},
         * {@code remove}, {@code forceRemove}, {@code agentExit}), before the call takes effect or
         * is refused: what another process does meanwhile.
         */
        public final Map<String, Runnable> during = new LinkedHashMap<>();

        /**
         * What runs once a container call has answered, by method ({@code poreloTasks}): what
         * another process does right after, which the answer already given does not show.
         */
        public final Map<String, Runnable> after = new LinkedHashMap<>();

        /** Tells the parts of an image while one is built, or {@code null} to tell none. */
        public java.util.function.@Nullable Consumer<
                        org.fuin.porelo.runtime.container.ImageProgress>
                building;

        /** What each container made was described with, in the order they were made. */
        public final List<org.fuin.porelo.runtime.ContainerDescription> described =
                new ArrayList<>();

        /**
         * Decides, for each question about a run, whether the runtime answers it; {@code null}
         * answers each one.
         */
        public java.util.function.@Nullable BooleanSupplier asking;

        /** What the archive of a path holds, instead of the file there, by path. */
        public final Map<String, byte[]> archives = new LinkedHashMap<>();

        /** Whether a running container's files are reached from outside. */
        public boolean archivesWhileRunning = true;

        /** The folder of this machine that is a container's root while it is looked at, by id. */
        public final Map<String, java.nio.file.Path> roots = new LinkedHashMap<>();

        /** Answers a program run beside the containers, by what it reads; none unless set. */
        public java.util.function.@Nullable Function<
                        String, org.fuin.porelo.core.process.CommandResult>
                beside;

        /** Where each task's container runs, or {@code null} to run none beside a task. */
        public BuildContainers.@Nullable Place place;

        /** Records a call. */
        void ask(final String line) {
            asked.add(line);
        }
    }

    /** One task container. */
    public static final class Task {

        /** Its name. */
        public final String name;

        /** The id the runtime gave it. */
        public final String id;

        /** Whether it runs. */
        public volatile boolean running;

        /** Its labels. */
        public final Map<String, String> labels = new LinkedHashMap<>();

        /** The image it was made from, or {@code null}. */
        public @Nullable String image;

        /** Its files by path, as text. */
        public final Map<String, String> files = new LinkedHashMap<>();

        /** The lines its session shows; empty without a session. */
        public final List<String> screen = new ArrayList<>();

        /** Whether its session lives. */
        public boolean session;

        /** The program its screen answers with: one that gives back what it is told. */
        public List<String> relayed = List.of("cat");

        /** Whether Porelo recorded this id for the name when it made it. */
        public boolean recorded = true;

        /** The id of the image it was made from, or {@code null}. */
        public @Nullable String imageId;

        /** Which run of it this is: each start counts one more. */
        public int run;

        /** The host's process id of its init process while it runs. */
        public long pid = 4242;

        /** When its init process started; a restarted container has another. */
        public long started = 100;

        /** Since when a listing says it is as it is, ISO-8601, or "" when it does not say. */
        public String since = "";

        /** Its processes while it runs, each by the words of its command line. */
        public final List<List<String>> processes = new ArrayList<>();

        /** How many paths it has that its image does not. */
        public long added;

        /** Whether its session cannot be asked about, so its state is unknown. */
        public boolean unanswered;

        /** How its session's agent ended, or {@code null} while it goes on. */
        public org.fuin.porelo.runtime.container.@Nullable AgentExit exit;

        /** Whether the kernel ended its first process for memory. */
        public boolean endedForMemory;

        /** Whether its session's shell said it returned. */
        public boolean returned;

        /** What its session received, in order: each typed line, and {@code Enter} per press. */
        public final List<String> received = new ArrayList<>();

        /** How a command answers, by its program's name; any other answers nothing with 0. */
        public final Map<String, Reply> answers = new LinkedHashMap<>();

        /** What happens to the task while a command of an unattended run goes on, or nothing. */
        public @Nullable Runnable meanwhile;

        /** The commands that reached it, in order. */
        public final List<Run> runs = java.util.Collections.synchronizedList(new ArrayList<>());

        /** What the check of a pinned program answers, by its name; one not here is unchecked. */
        public final Map<String, PinnedBinary.Answer> pinned = new LinkedHashMap<>();

        /** The paths that are links; a path below one leads through it. */
        public final Set<String> links = new LinkedHashSet<>();

        /** The paths that are there but no regular file, such as its directories. */
        public final Set<String> directories = new LinkedHashSet<>();

        /** The mode of each file a write left, by path. */
        public final Map<String, String> modes = new LinkedHashMap<>();

        /** The user that wrote each file a write left, by path. */
        public final Map<String, String> owners = new LinkedHashMap<>();

        /**
         * Creates it.
         *
         * @param name Its name.
         * @param id Its id.
         */
        public Task(final String name, final String id) {
            this.name = name;
            this.id = id;
        }
    }

    /**
     * How a command answers in a task.
     *
     * @param exit Its exit code.
     * @param output What it prints on standard output.
     * @param duration How long it runs before answering, without waiting in the test.
     */
    public record Reply(int exit, String output, Duration duration) {

        /**
         * A command that answers at once.
         *
         * @param exit Its exit code.
         * @param output What it prints on standard output.
         */
        public Reply(final int exit, final String output) {
            this(exit, output, Duration.ZERO);
        }
    }

    /**
     * One command as it reached a task.
     *
     * @param user The user it ran as.
     * @param command The program and its arguments.
     * @param environment The variables it was given for itself.
     * @param input What it was given on standard input, or {@code null} for nothing.
     * @param detached Whether it was started and left to run.
     */
    public record Run(
            String user,
            List<String> command,
            Map<String, String> environment,
            @Nullable String input,
            boolean detached) {}

    /** One image. */
    public static final class Image {

        /** Its name. */
        public final String name;

        /** Its id. */
        public final String id;

        /** Its labels. */
        public final Map<String, String> labels = new LinkedHashMap<>();

        /** When it was built, ISO-8601, or {@code null}. */
        public @Nullable String built;

        /**
         * Creates it.
         *
         * @param name Its name.
         * @param id Its id.
         */
        public Image(final String name, final String id) {
            this.name = name;
            this.id = id;
        }
    }

    private final State state = new State();

    /**
     * Returns what it holds.
     *
     * @return The state.
     */
    public State state() {
        return state;
    }

    @Override
    public TaskContainers containers() {
        return new RecordingContainers(state);
    }

    @Override
    public Optional<TaskRestarts> restarts() {
        return state.restarts ? Optional.of(new RecordingRestarts(state)) : Optional.empty();
    }

    @Override
    public TaskCommands commands() {
        return new RecordingCommands(state);
    }

    @Override
    public TaskFiles files() {
        return new RecordingFiles(state);
    }

    @Override
    public TaskSessions sessions() {
        return new RecordingSessions(state);
    }

    @Override
    public Optional<TaskImages> images() {
        return Optional.of(new RecordingImages(state));
    }

    @Override
    public RuntimeFacts facts() {
        return new RecordingFacts(state);
    }

    @Override
    public Optional<TaskProcesses> processes() {
        return Optional.of(new RecordingProcesses(state));
    }

    @Override
    public Optional<RuntimeHost> host() {
        return Optional.of(new RecordingHost(state));
    }

    @Override
    public Optional<BuildContainers> buildContainers() {
        return Optional.ofNullable(state.place).map(RecordingBuildContainers::new);
    }

    @Override
    public TaskNetwork network() {
        return (container, target, listening) -> {
            state.ask("network.probe " + container);
            state.probed = target;
            final java.util.function.Supplier<ProbeResult> probing = state.probing;
            return probing == null ? state.probe : probing.get();
        };
    }
}
