package org.fuin.porelo.acceptance;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.fuin.porelo.machines.Ssh;

/** Runs a scenario's commands here, in a home of the test's own, as the machine's shell would. */
record LocalScript(Path home) implements ForgeStub.Script {

    @Override
    public Ssh.Output run(final String command) throws IOException {
        return run(command, "");
    }

    @Override
    public Ssh.Output run(final String command, final String stdin) throws IOException {
        final ProcessBuilder builder = new ProcessBuilder("bash", "-c", command);
        final Map<String, String> environment = builder.environment();
        environment.put("HOME", home.toString());
        environment.put("XDG_CONFIG_HOME", home.resolve("config").toString());
        environment.put("GIT_CONFIG_NOSYSTEM", "1");
        environment.put("GIT_CONFIG_GLOBAL", "/dev/null");
        final Process process = builder.start();
        try (OutputStream in = process.getOutputStream()) {
            in.write(stdin.getBytes(StandardCharsets.UTF_8));
        }
        final String out =
                new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        final String err =
                new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
        try {
            return new Ssh.Output(out, err, process.waitFor());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", ex);
        }
    }
}
