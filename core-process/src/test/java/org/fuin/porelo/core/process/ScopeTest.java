package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class ScopeTest {

    @Test
    void requiredLimitsRefuseEveryUnboundedFallback() {
        assertThatThrownBy(
                        () ->
                                Scope.required(
                                        "scanner",
                                        List.of("porelo"),
                                        List.of("MemoryMax=256M"),
                                        SESSION::get,
                                        path -> false,
                                        path -> true))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(
                        () ->
                                Scope.required(
                                        "scanner",
                                        List.of("porelo"),
                                        List.of("MemoryMax=256M"),
                                        SESSION::get,
                                        path -> true,
                                        path -> false))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(
                        () ->
                                Scope.required(
                                        "scanner",
                                        List.of("porelo"),
                                        List.of("MemoryMax=256M"),
                                        Map.of(Scope.SWITCH, Scope.OFF)::get,
                                        path -> true,
                                        path -> true))
                .isInstanceOf(IllegalStateException.class);
        assertThat(
                        Scope.required(
                                "scanner",
                                List.of("porelo"),
                                List.of("MemoryMax=256M"),
                                SESSION::get,
                                path -> true,
                                path -> true))
                .contains("--scope", "--property=MemoryMax=256M");
    }

    private static final Map<String, String> SESSION =
            Map.of("XDG_RUNTIME_DIR", "/run/user/1008", "PATH", "/home/alice/.local/bin:/usr/bin");

    @Test
    void aRequiredScopeUsesTheFixedLauncherNeverOneFromThePath() {
        // The caller's PATH names a writable directory first, holding a systemd-run of its own.
        final Path planted = Path.of("/home/alice/.local/bin/systemd-run");
        assertThat(
                        Scope.required(
                                "scanner",
                                List.of("porelo"),
                                List.of("MemoryMax=256M"),
                                SESSION::get,
                                path -> true,
                                path -> true))
                .first()
                .isEqualTo("/usr/bin/systemd-run");
        assertThatThrownBy(
                        () ->
                                Scope.required(
                                        "scanner",
                                        List.of("porelo"),
                                        List.of("MemoryMax=256M"),
                                        SESSION::get,
                                        path -> true,
                                        planted::equals))
                .isInstanceOf(IllegalStateException.class);
        // A scope that is not required still finds its launcher through PATH, as it did.
        assertThat(
                        Scope.around(
                                "x",
                                List.of("porelo"),
                                List.of(),
                                SESSION::get,
                                path -> true,
                                path -> true))
                .first()
                .isEqualTo("/home/alice/.local/bin/systemd-run");
    }

    @Test
    void runsATasksProcessesInAScopeOfTheirOwnWhenThereIsAUserManager() {
        final List<String> wrapped =
                Scope.around(
                        "porelo porelo-p-t gate",
                        List.of("porelo", "gate", "serve"),
                        List.of(),
                        SESSION::get,
                        path -> path.equals(Path.of("/run/user/1008/systemd/private")),
                        path -> path.equals(Path.of("/usr/bin/systemd-run")));

        assertThat(wrapped)
                .containsExactly(
                        "/usr/bin/systemd-run",
                        "--user",
                        "--scope",
                        "--quiet",
                        "--collect",
                        "--slice=porelo.slice",
                        "--description=porelo porelo-p-t gate",
                        "--expand-environment=no",
                        "--",
                        "porelo",
                        "gate",
                        "serve");
    }

    @Test
    void aHelperLeadsASessionOfItsOwnUnderTheIdItWasStartedWith() throws Exception {
        // The kernel and a shell hang up the terminal's session and group; a scope is neither.
        final Process helper =
                new ProcessBuilder(
                                Scope.helper(
                                        "porelo test helper",
                                        List.of("sh", "-c", "echo $$ $(ps -o sid= -p $$)")))
                        .start();

        final String[] said =
                new String(helper.getInputStream().readAllBytes(), StandardCharsets.UTF_8)
                        .strip()
                        .split(" +");

        assertThat(helper.waitFor(10, TimeUnit.SECONDS)).isTrue();
        assertThat(said)
                .as("its process id and its session, both the id it was started with")
                .containsExactly(Long.toString(helper.pid()), Long.toString(helper.pid()));
    }

    // Harm: a gate or a broker that keeps porelod's own score is spared, and porelod is ended.
    @Test
    void aHelperIsStartedThroughWhatPutsItsScoreBackInItsOwnSession() {
        assertThat(
                        Scope.helper(
                                List.of("porelo", "gate"),
                                command -> OomScore.putBack(command, "100", path -> true)))
                .containsExactly(
                        Scope.SETSID, "/usr/bin/choom", "-n", "200", "--", "porelo", "gate");
    }

    @Test
    void aScopeCarriesTheLimitsItIsGivenSoWhatItStartsIsHeldByThemToo() {
        // A task's gate and every git it starts ran with no limit of their own, taking from porelod
        // and every task.
        final List<String> wrapped =
                Scope.around(
                        "porelo porelo-p-t gate",
                        List.of("porelo", "gate", "serve"),
                        List.of("MemoryMax=1G", "TasksMax=256"),
                        SESSION::get,
                        path -> path.equals(Path.of("/run/user/1008/systemd/private")),
                        path -> path.equals(Path.of("/usr/bin/systemd-run")));

        assertThat(wrapped)
                .containsSequence(
                        "--property=MemoryMax=1G",
                        "--property=TasksMax=256",
                        Scope.VERBATIM,
                        "--",
                        "porelo");
    }

    @Test
    void everyScopeHandsItsCommandsArgumentsOnUnexpanded() {
        // Since systemd 254, systemd-run expands $VAR, ${VAR} and $$ in the command it starts
        // unless told not to; an older one refuses the option and starts nothing.
        final List<String> command = List.of("printf", "%s", "$HOME${USER}$$");
        final List<String> around =
                Scope.around("x", command, List.of(), SESSION::get, path -> true, path -> true);
        final List<String> required =
                Scope.required(
                        "x",
                        command,
                        List.of("MemoryMax=256M"),
                        SESSION::get,
                        path -> true,
                        path -> true);

        for (final List<String> wrapped : List.of(around, required)) {
            final int end = wrapped.indexOf("--");
            assertThat(wrapped.subList(0, end)).contains("--expand-environment=no");
            assertThat(wrapped.subList(end + 1, wrapped.size()))
                    .as("the command itself, unchanged")
                    .isEqualTo(command);
        }
    }

    @Test
    void aScopedCommandReadsDollarSignsBackUnchanged() throws Exception {
        // Live: needs a user manager and a systemd-run to ask, as the scanner tests do. The unit
        // tests switch scopes off for everything else, so the switch is left out here.
        final String runtime = System.getenv("XDG_RUNTIME_DIR");
        assumeTrue(
                runtime != null && Files.exists(Path.of(runtime, "systemd", "private")),
                "no user manager");
        final List<String> command = List.of("printf", "%s", "$HOME$$");
        final List<String> wrapped =
                Scope.around(
                        "porelo scope test",
                        command,
                        List.of(),
                        name -> Scope.SWITCH.equals(name) ? null : System.getenv(name),
                        Files::exists,
                        Files::isExecutable);
        assumeTrue(wrapped.size() > command.size(), "no systemd-run");

        final Process process =
                new ProcessBuilder(wrapped).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        process.getOutputStream().close();
        final String output;
        try {
            // Waited for first, so a scope that never ends fails the test instead of hanging it;
            // what it writes is a few bytes, far below the pipe's buffer.
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("the scope ended").isTrue();
            output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            process.destroyForcibly();
        }

        assertThat(process.exitValue()).as("systemd-run and printf succeeded: %s", output).isZero();
        assertThat(output).isEqualTo("$HOME$$");
    }

    @Test
    void aScopedCommandKeepsTheLaunchersPid() throws Exception {
        // Live, guarded as the dollar-sign test above is. Pins what Scope's Javadoc says: the
        // command runs under the PID systemd-run was started with. Fails if the command ran
        // under another PID, as a forked child would.
        final String runtime = System.getenv("XDG_RUNTIME_DIR");
        assumeTrue(
                runtime != null && Files.exists(Path.of(runtime, "systemd", "private")),
                "no user manager");
        // The shell's own read builtin opens /proc/self/stat, so self is the command's PID.
        final List<String> command =
                List.of("sh", "-c", "read pid rest < /proc/self/stat; echo \"$pid\"");
        final List<String> wrapped =
                Scope.around(
                        "porelo scope test",
                        command,
                        List.of(),
                        name -> Scope.SWITCH.equals(name) ? null : System.getenv(name),
                        Files::exists,
                        Files::isExecutable);
        assumeTrue(wrapped.size() > command.size(), "no systemd-run");

        final Process process =
                new ProcessBuilder(wrapped).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        process.getOutputStream().close();
        final String output;
        try {
            // Waited for first, so a scope that never ends fails the test instead of hanging it;
            // what it writes is a few bytes, far below the pipe's buffer.
            assertThat(process.waitFor(30, TimeUnit.SECONDS)).as("the scope ended").isTrue();
            output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } finally {
            process.destroyForcibly();
        }

        assertThat(process.exitValue()).as("systemd-run and sh succeeded: %s", output).isZero();
        assertThat(output.strip()).isEqualTo(Long.toString(process.pid()));
    }

    @Test
    void leavesTheCommandAsItIsWithoutAUserManager() {
        // A container, or a machine without systemd: what it did before, rather than a start that
        // fails.
        assertThat(
                        Scope.around(
                                "x",
                                List.of("porelo"),
                                List.of(),
                                SESSION::get,
                                path -> false,
                                path -> true))
                .containsExactly("porelo");
    }

    @Test
    void leavesTheCommandAsItIsWithoutSystemdRun() {
        assertThat(
                        Scope.around(
                                "x",
                                List.of("porelo"),
                                List.of(),
                                SESSION::get,
                                path -> true,
                                path -> false))
                .containsExactly("porelo");
    }

    @Test
    void leavesTheCommandAsItIsWithoutARuntimeDirectory() {
        assertThat(
                        Scope.around(
                                "x",
                                List.of("porelo"),
                                List.of(),
                                Map.of("PATH", "/usr/bin")::get,
                                path -> true,
                                path -> true))
                .containsExactly("porelo");
    }

    @Test
    void leavesTheCommandAsItIsWhenScopesAreSwitchedOff() {
        final java.util.Map<String, String> off = new java.util.HashMap<>(SESSION);
        off.put(Scope.SWITCH, Scope.OFF);

        assertThat(
                        Scope.around(
                                "x",
                                List.of("porelo"),
                                List.of(),
                                off::get,
                                path -> true,
                                path -> true))
                .containsExactly("porelo");
    }
}
