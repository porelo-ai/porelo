package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;

import io.cucumber.java.After;
import java.io.IOException;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.fuin.porelo.machines.Ssh;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Tests the command that ends the adapters a stopped command left behind. The whole sweep is only
 * ever run on a test machine; here its path matching runs in bash against plain strings, and the
 * rest is read as text.
 */
class AdapterSweepTest {

    private static final String HOME = "/home/someone";

    @Test
    void matchesAnAdapterInTheDefaultDataDirectory() throws Exception {
        assertThat(matches(null, HOME + "/.local/share/porelo/adapters/stub/adapter"))
                .as("an adapter under ~/.local/share with XDG_DATA_HOME unset")
                .isTrue();
    }

    @Test
    void matchesAnAdapterUnderAnAbsoluteXdgDataHome() throws Exception {
        assertThat(matches("/data", "/data/porelo/adapters/stub/adapter"))
                .as("an adapter under an absolute XDG_DATA_HOME")
                .isTrue();
    }

    @Test
    void ignoresARelativeXdgDataHome() throws Exception {
        assertThat(matches("data", HOME + "/.local/share/porelo/adapters/stub/adapter"))
                .as("a relative XDG_DATA_HOME falls back to ~/.local/share, as Porelo does")
                .isTrue();
    }

    @Test
    void matchesUnderAnXdgDataHomeWithATrailingSlash() throws Exception {
        assertThat(matches("/data/", "/data/porelo/adapters/stub/adapter"))
                .as("the trailing slash of XDG_DATA_HOME is no part of the path the process shows")
                .isTrue();
    }

    @Test
    void matchesAPackagedAdapter() throws Exception {
        assertThat(matches("/data", "/usr/libexec/porelo/adapters/stub/adapter"))
                .as("an adapter a package installed")
                .isTrue();
    }

    @Test
    void refusesAnAdapterInANestedDirectory() throws Exception {
        assertThat(matches("/data", "/data/porelo/adapters/stub/inner/adapter"))
                .as("Porelo runs an adapter only one directory below the adapters directory")
                .isFalse();
        assertThat(matches("/data", "/usr/libexec/porelo/adapters/stub/inner/adapter"))
                .as("the same depth rule for a packaged adapter")
                .isFalse();
    }

    @Test
    void refusesAnEmptyAdapterName() throws Exception {
        assertThat(matches("/data", "/data/porelo/adapters//adapter"))
                .as("an adapter directory with no name")
                .isFalse();
        assertThat(matches("/data", "/usr/libexec/porelo/adapters//adapter"))
                .as("a packaged adapter directory with no name")
                .isFalse();
    }

    @Test
    void refusesAnotherFileOrPlace() throws Exception {
        assertThat(matches("/data", "/data/porelo/adapters/stub/helper"))
                .as("a file beside the adapter")
                .isFalse();
        assertThat(matches("/data", "/opt/porelo/adapters/stub/adapter"))
                .as("an adapters directory Porelo does not read")
                .isFalse();
    }

    @Test
    void selectsOnlyTheAccountsProcessesWhoseParentIsInit() {
        // A running command's adapters have that command as their parent and the daemon's have
        // the daemon: neither is ever an orphan of parent 1.
        assertThat(AdapterSweep.COMMAND)
                .as("the sweep's selection")
                .contains("ps -u \"$(id -u)\" -o pid=")
                .contains("[ \"$parent\" = 1 ] && ids=\"$ids $i\"")
                .contains("[ \"$(ps -o ppid= -p \"$1\" 2>/dev/null | tr -d ' ')\" = 1 ]")
                .contains("readlink \"/proc/$1/exe\"");
    }

    @Test
    void selectsOnlyServingAdapters() {
        assertThat(AdapterSweep.COMMAND)
                .as("the sweep's mode check")
                .contains("[ \"$w\" = serve ]")
                .contains("[ $m = 1 ] && [ $s = 1 ]");
    }

    @Test
    void killsOnlyWhatQualifiedAtTheCheckRightBeforeIt() {
        final String command = AdapterSweep.COMMAND;
        final int wait = command.indexOf("sleep 0.1");
        final int check = command.indexOf("orphan \"$i\"", wait);
        final int kill = command.indexOf("kill -KILL -- $l");

        assertThat(command).as("TERM by PID first").contains("kill -TERM -- $p");
        assertThat(command).as("a grace of five seconds").contains("seq 50");
        assertThat(wait).as("the wait in the loop").isPositive();
        assertThat(check).as("a check after the wait, not before it").isGreaterThan(wait);
        assertThat(kill).as("KILL by PID after the last check").isGreaterThan(check);
    }

    @Test
    void killsNothingByAPattern() {
        assertThat(AdapterSweep.COMMAND)
                .as("the sweep ends processes by PID only")
                .doesNotContain("pkill")
                .doesNotContain("killall")
                .doesNotContain("kill -- -")
                .doesNotContain("kill 0")
                .doesNotContain("kill -9");
    }

    @Test
    void parsesAsBashWithoutRunningAnything() throws Exception {
        // 'bash -n' reads the command and runs none of it.
        final Process bash =
                new ProcessBuilder("bash", "-n", "-c", AdapterSweep.COMMAND)
                        .redirectErrorStream(true)
                        .start();
        final String said =
                new String(bash.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(bash.waitFor(20, TimeUnit.SECONDS)).as("bash -n ended").isTrue();
        assertThat(bash.exitValue()).as("bash -n said: %s", said).isZero();
    }

    @Test
    void readsHowManyItEnded() {
        final Ssh.Output out = new Ssh.Output("banner\nadapter sweep ended 3\n", "", 0);

        assertThat(AdapterSweep.report(out))
                .as("the count, from the line after a banner")
                .isEqualTo("adapter sweep ended 3 adapter processes");
    }

    @Test
    void saysWhenTheSweepItselfFailed() {
        final Ssh.Output out = new Ssh.Output("", "adapter sweep: ps failed\n", 1);

        assertThat(AdapterSweep.report(out))
                .as("a failed sweep, with what it said")
                .startsWith("adapter sweep failed with 1")
                .contains("ps failed");
    }

    @Test
    void takesASweepThatNamedNoCountAsFailed() {
        final Ssh.Output out = new Ssh.Output("banner\n", "", 0);

        assertThat(AdapterSweep.report(out))
                .as("status 0 without the count is no sweep that ran")
                .startsWith("adapter sweep failed with 0")
                .doesNotStartWith(AdapterSweep.ENDED);
    }

    @Test
    void theSweepHasALimitOfItsOwn() {
        assertThat(AdapterSweep.LIMIT)
                .as("a sweep waits five seconds at most and must not hold a run for long")
                .isLessThan(Duration.ofMinutes(2));
    }

    @Test
    void theHookRunsAfterEveryOtherAfterHookOfTheKit() throws Exception {
        // Cucumber runs an After hook of a higher order first, so the lowest runs last: after the
        // terminal is closed and every hook that may still start or drop a porelo command.
        final Method sweep =
                PoreloSteps.class.getMethod(
                        "endTheOrphanedAdapters", io.cucumber.java.Scenario.class);
        final int sweepOrder = sweep.getAnnotation(After.class).order();
        final List<Method> others = afterHooksOfTheKit();
        others.remove(sweep);

        assertThat(others)
                .as("the kit's other After hooks, found by reading its classes")
                .hasSizeGreaterThan(10);
        for (final Method other : others) {
            assertThat(sweepOrder)
                    .as("the sweep runs after %s", other)
                    .isLessThan(other.getAnnotation(After.class).order());
        }
    }

    /** Returns every method of the kit's own classes that carries an {@code @After}. */
    private static List<Method> afterHooksOfTheKit() throws Exception {
        final Path classes =
                Path.of(
                        PoreloSteps.class
                                .getProtectionDomain()
                                .getCodeSource()
                                .getLocation()
                                .toURI());
        final List<Method> hooks = new ArrayList<>();
        try (Stream<Path> files = Files.walk(classes)) {
            for (final Path file : files.filter(f -> f.toString().endsWith(".class")).toList()) {
                final String name =
                        classes.relativize(file)
                                .toString()
                                .replace(file.getFileSystem().getSeparator(), ".")
                                .replaceFirst("\\.class$", "");
                final Class<?> type =
                        Class.forName(name, false, AdapterSweepTest.class.getClassLoader());
                for (final Method method : type.getDeclaredMethods()) {
                    if (method.isAnnotationPresent(After.class)) {
                        hooks.add(method);
                    }
                }
            }
        }
        return hooks;
    }

    /**
     * Runs the sweep's path matching in bash against one path; no process is started but bash.
     *
     * @param xdg {@code XDG_DATA_HOME}, or {@code null} for unset.
     * @param path The path to match.
     * @return Whether the sweep takes it for an adapter.
     */
    private static boolean matches(@Nullable String xdg, String path)
            throws IOException, InterruptedException {
        final ProcessBuilder builder =
                new ProcessBuilder(
                                "bash",
                                "-c",
                                AdapterSweep.MATCHING + "adapter \"$1\"",
                                "bash",
                                path)
                        .redirectErrorStream(true);
        builder.environment().put("HOME", HOME);
        if (xdg == null) {
            builder.environment().remove("XDG_DATA_HOME");
        } else {
            builder.environment().put("XDG_DATA_HOME", xdg);
        }
        final Process bash = builder.start();
        final String said =
                new String(bash.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertThat(bash.waitFor(20, TimeUnit.SECONDS)).as("bash ended").isTrue();
        assertThat(said).as("bash wrote nothing while matching %s", path).isEmpty();
        return bash.exitValue() == 0;
    }
}
