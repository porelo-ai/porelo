package org.fuin.porelo.host;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import org.fuin.porelo.core.feature.FeatureLocks;
import org.fuin.porelo.core.feature.Features;

/**
 * The git port of this host's own forge, held while a token goes there: while it is held no removal
 * frees the port for another account to listen on.
 */
final class ProjectForgePort {
    private final ProjectRecords records;
    private final FeatureLocks features;

    /** What git does with the forge's address while the forge is held. */
    @FunctionalInterface
    interface Work<T> {
        T run(String address) throws IOException;
    }

    ProjectForgePort(ProjectFiles files, FeatureLocks features) {
        this.records = new ProjectRecords(files);
        this.features = features;
    }

    static String port(ProjectRecords records, Map<String, String> values) {
        final String port =
                ProjectRecords.setting(values, "git_port", "[1-9][0-9]{0,4}", records.conf(), 69);
        if (Integer.parseInt(port) > 65535) {
            throw new HostRefusal(69, records.conf() + " names no valid git_port");
        }
        return port;
    }

    /**
     * Holds the forge for one git command alone.
     *
     * @param name The repository's name.
     * @param port The port read when the caller began.
     * @param began What began then, as the refusal of another port names it.
     */
    <T> T held(String project, String name, String port, String began, Work<T> work)
            throws IOException {
        final AutoCloseable held = hold(name);
        try {
            // Hold first: a removal cannot replace the port between this reading and the work.
            final String now;
            try {
                now = port(records, records.values(records.conf(), 69));
            } catch (HostRefusal ex) {
                throw new HostRefusal(69, name + ": " + ex.getMessage());
            }
            if (!port.equals(now)) {
                throw new HostRefusal(
                        69,
                        name
                                + ": "
                                + records.conf()
                                + " names another git_port than when "
                                + began
                                + " began");
            }
            return work.run("http://127.0.0.1:" + port + "/" + project + "/" + name + ".git");
        } finally {
            letGo(held);
        }
    }

    /** The environment that hands git a token for one server, which no redirect carries on. */
    static Map<String, String> credential(String user, char[] token) {
        final byte[] bytes = (user + ":" + new String(token)).getBytes(StandardCharsets.UTF_8);
        try {
            return Map.of(
                    "GIT_CONFIG_COUNT",
                    "2",
                    "GIT_CONFIG_KEY_0",
                    "http.extraHeader",
                    "GIT_CONFIG_VALUE_0",
                    "Authorization: Basic " + Base64.getEncoder().encodeToString(bytes),
                    "GIT_CONFIG_KEY_1",
                    "http.followRedirects",
                    "GIT_CONFIG_VALUE_1",
                    "false");
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    /** Whether an environment hands git a token, as {@link #credential} does. */
    static boolean carriesToken(Map<String, String> environment) {
        return "http.extraHeader".equals(environment.get("GIT_CONFIG_KEY_0"));
    }

    private AutoCloseable hold(String name) {
        final FeatureLocks.RequestOutcome outcome;
        try {
            outcome = features.forRequest(Features.FORGE);
        } catch (IOException ex) {
            throw new HostRefusal(
                    69,
                    name
                            + ": whether this host's forge is being taken out cannot be checked: "
                            + ex.getMessage());
        }
        return switch (outcome) {
            case FeatureLocks.ForRequest request -> request.lock();
            case FeatureLocks.BeingTakenOut _ ->
                    throw new HostRefusal(
                            69,
                            name
                                    + ": this host's forge is being taken out, so its token is sent"
                                    + " nowhere");
            case FeatureLocks.NotInstalled _ ->
                    throw new HostRefusal(
                            69,
                            name
                                    + ": "
                                    + features.lockFile(Features.FORGE)
                                    + " is missing, so this host's forge cannot be held; running"
                                    + " the installation again (up) makes it");
        };
    }

    private static void letGo(AutoCloseable held) {
        try {
            held.close();
        } catch (Exception ex) {
            // The descriptor is closed: the kernel let the lock go.
        }
    }
}
