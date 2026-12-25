package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.After;
import io.cucumber.java.Scenario;
import io.cucumber.java.en.Given;
import io.cucumber.java.en.When;
import java.io.IOException;
import java.util.Optional;
import org.fuin.porelo.machines.Ssh;

/**
 * Steps for a scenario that holds with whatever program podman runs the account's containers: the
 * one of the machine, or gVisor's {@code runsc}, which the run fetches; and the start of a task
 * without an agent, the kind whose scenarios run with both.
 *
 * <p><strong>Podman's own setting, never Porelo's.</strong> Porelo has no option for the program
 * and names none, so a scenario runs with gVisor when a file of its own in the account's {@code
 * containers.conf.d} says so. The file is taken out at the scenario's end, after its tasks are
 * removed, which podman does with the program they were made with; an account's own {@code
 * containers.conf} is never touched. A machine that is given back with the file left in place is
 * what the next scenario's step takes out first.
 *
 * <p><strong>One pinned build.</strong> The account takes gVisor's own package, checks its digest
 * before anything is unpacked, and keeps the programs in a directory named by their release.
 */
public final class ContainerRuntimeSteps {

    /** After the tasks are removed, whose hooks have the usual order. */
    static final int ORDER = 150;

    /** The gVisor release the run fetches, moved together with its digest. */
    static final String RELEASE = "20261224.0";

    /** The sha256 of that release's package for x86-64. */
    static final String SHA256 = "41d82f93ba4b38e21a9d51991da115dec60c6bfe7399f3a64fc26b231537428f";

    /** Where that release's package lies. */
    static final String URL =
            "https://storage.googleapis.com/gvisor/releases/pool/"
                    + RELEASE
                    + "/binary-amd64/runsc.deb";

    /** Sets {@code conf} to the scenario's own file among the account's podman settings. */
    private static final String CONF =
            "conf=\"${XDG_CONFIG_HOME:-$HOME/.config}/containers/containers.conf.d"
                    + "/90-porelo-acceptance-runtime.conf\"; ";

    /** Takes the scenario's file out. */
    static final String RESTORE = CONF + "rm -f -- \"$conf\"";

    /** How long a start may take: an image may be built first. */
    private static final int START_SECONDS = 900;

    private final World world;

    private final ScenarioTasks tasks;

    /** Whether the scenario's file may be in place. */
    private boolean changed;

    /**
     * Creates the steps over the scenario's world.
     *
     * @param world The scenario's world.
     * @param tasks The tasks the scenario's steps started.
     */
    public ContainerRuntimeSteps(World world, ScenarioTasks tasks) {
        this.world = world;
        this.tasks = tasks;
    }

    /**
     * Has podman run the containers the account makes from here on with a program.
     *
     * @param program {@code crun}, which has to be the machine's own setting, or {@code runsc}.
     * @throws IOException If the machine cannot be reached.
     */
    @Given("podman runs this account's containers with {word}")
    public void podmanRunsContainersWith(String program) throws IOException {
        final String command =
                switch (program) {
                    case "crun" -> RESTORE;
                    case "runsc" -> install(URL, SHA256) + " && " + configure();
                    default ->
                            throw new IllegalArgumentException(
                                    "No program this suite runs containers with: " + program);
                };
        changed = true;
        final Ssh.Output prepared = world.run("bash -c " + Shell.quote(command));
        assertThat(prepared.status())
                .as("%s could not be prepared:%n%s", program, prepared.all())
                .isZero();
        final Ssh.Output named = world.run("podman info --format '{{.Host.OCIRuntime.Name}}'");
        assertThat(named.out().strip())
                .as("the program podman runs containers with:%n%s", named.all())
                .endsWith(program);
    }

    /**
     * Takes the scenario's setting out again, whether it passed or not.
     *
     * @param scenario The scenario that ended.
     * @throws IOException If the machine cannot be reached: every later scenario of the account
     *     would run with the wrong program and pass for the wrong reason.
     */
    @After(order = ORDER)
    public void restore(Scenario scenario) throws IOException {
        if (changed) {
            final Ssh.Output restored = world.run("bash -c " + Shell.quote(RESTORE));
            assertThat(restored.status())
                    .as("podman's setting could not be taken out:%n%s", restored.all())
                    .isZero();
            changed = false;
        }
    }

    /**
     * Starts a task without an agent on its project's own work and leaves it running; it becomes
     * the scenario's task.
     *
     * @param task The task's name.
     * @param project The project, which is also its repository.
     * @throws IOException If the machine cannot be reached.
     */
    @When("a task called {string} is started in {string} without an agent and left running")
    public void startedWithoutAnAgent(String task, String project) throws IOException {
        final Ssh.Output output = world.run(startCommand(task, project));
        world.output(output);
        final Optional<World.Task> started = started(output);
        assertThat(started)
                .as("the task %s did not start:%n%s", task, world.redact(output.all()))
                .isPresent();
        tasks.started(task, started.orElseThrow().container());
        world.task(started.orElseThrow());
    }

    /**
     * Reads the task out of what its start answered.
     *
     * @param output What the start printed.
     * @return The task with its state directory, or empty when it did not start.
     */
    static Optional<World.Task> started(Ssh.Output output) {
        return output.status() == 0
                ? LiveTaskSteps.task(output.out(), output.all())
                : Optional.empty();
    }

    /**
     * Builds the command that starts a task without an agent.
     *
     * @param task The task's name.
     * @param project The project, which is also its repository.
     * @return The command.
     */
    static String startCommand(String task, String project) {
        return "timeout "
                + START_SECONDS
                + " porelo task start "
                + Shell.quote(ScenarioTasks.name(task))
                + " --project "
                + Shell.quote(ScenarioTasks.name(project))
                + " --repository "
                + Shell.quote(ScenarioTasks.name(project))
                + " --no-agent --detach --json";
    }

    /**
     * Builds the script that puts gVisor's programs into the account, where they are not yet.
     *
     * <p>Unpacked by Python, which every test machine has, since only one of the two systems has a
     * tool for this kind of package. The programs lie in one directory, as {@code runsc} looks for
     * its others beside itself, and the directory gets its name only once it is whole.
     *
     * @param url The package's address.
     * @param sha256 Its digest.
     * @return The script, which leaves {@code dir} set to the directory.
     */
    static String install(String url, String sha256) {
        return """
                fail() { printf 'runsc: %s\\n' "$1" >&2; exit 1; }
                umask 077
                base="${XDG_DATA_HOME:-$HOME/.local/share}/porelo-acceptance"
                dir="$base/runsc-RELEASE"
                if [ ! -x "$dir/runsc" ]; then
                  mkdir -p "$base" && work=$(mktemp -d "$base/.runsc.XXXXXX") || fail 'no work directory'
                  trap 'rm -rf -- "$work"' EXIT
                  curl -fsSL --proto '=https' --tlsv1.2 --connect-timeout 30 --speed-limit 1024 --speed-time 60 \
                      --max-time 600 --retry 4 --retry-max-time 900 --retry-connrefused -o "$work/package" URL \
                      || fail 'the download failed'
                  [ "$(sha256sum "$work/package" | cut -d' ' -f1)" = SHA256 ] \
                      || fail 'the package differs from the pinned one; nothing was unpacked'
                  python3 -I - "$work/package" "$work" <<'PYTHON' || fail 'the package could not be unpacked'
                import io, sys, tarfile
                data = open(sys.argv[1], "rb").read()
                assert data[:8] == b"!<arch>\\n", "not a package"
                at, found = 8, None
                while at + 60 <= len(data):
                    name, size = data[at:at + 16].decode().strip().rstrip("/"), int(data[at + 48:at + 58])
                    if name.startswith("data.tar"):
                        found = data[at + 60:at + 60 + size]
                    at += 60 + size + size % 2
                with tarfile.open(fileobj=io.BytesIO(found)) as archive:
                    archive.extractall(sys.argv[2] + "/root", filter="data")
                PYTHON
                  [ -x "$work/root/usr/bin/runsc" ] || fail 'the package holds no runsc'
                  mv -T -- "$work/root/usr/bin" "$dir" || fail "cannot place $dir"
                fi"""
                .replace("RELEASE", RELEASE)
                .replace("URL", Shell.quote(url))
                .replace("SHA256", Shell.quote(sha256));
    }

    /**
     * Builds the script that has podman use the installed programs.
     *
     * <p>Rootless, {@code runsc} may not make control groups, so it is told to leave them alone;
     * and SELinux knows no label its processes may run under, so where it is on, they get none.
     *
     * @return The script, for after {@link #install}.
     */
    static String configure() {
        return CONF
                + """
                mkdir -p "${conf%/*}" && {
                  if [ -e /sys/fs/selinux/enforce ]; then printf '[containers]\\nlabel = false\\n'; fi
                  printf '[engine]\\nruntime = "runsc"\\n'
                  printf '[engine.runtimes]\\nrunsc = ["%s/runsc"]\\n' "$dir"
                  printf '[engine.runtimes_flags]\\nrunsc = ["ignore-cgroups"]\\n'
                } > "$conf\"""";
    }
}
