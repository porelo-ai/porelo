package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Holds every server on a Unix socket to the opener that labels it. Where SELinux runs, a socket
 * made without the label refuses a task's container and a client started by a person, with
 * everything else looking right, and no run on another machine shows it.
 *
 * <p>A source scan: every {@code new HttpServer.Settings(...)} of the main sources names {@code
 * SocketContext::openUnixSocket}, and a file that takes the library's usual settings makes such
 * settings of its own from them.
 */
class ServerSocketLabelTest {

    private static final String OPENER = "SocketContext::openUnixSocket";

    private static final Pattern MADE = Pattern.compile("new HttpServer\\.Settings\\(([^;]*);");

    private static final Pattern USUAL = Pattern.compile("HttpServer\\.Settings\\.of\\(");

    @Test
    void everyServerOpensItsSocketWithTheLabel() throws IOException {
        // Prevents a task's container, or a person's client, being refused where SELinux runs.
        final Path root = RepositoryFiles.root();
        final List<String> serving = new ArrayList<>();
        final List<String> unlabelled = new ArrayList<>();
        for (final Path file : RepositoryFiles.of(root)) {
            final String path = root.relativize(root.resolve(file)).toString();
            if (!path.endsWith(".java")
                    || !path.contains("/src/main/java/")
                    // Test tooling, never shipped.
                    || path.startsWith("testing/")) {
                continue;
            }
            final String source = Files.readString(root.resolve(file), StandardCharsets.UTF_8);
            if (source.contains("HttpServer.Settings")) {
                serving.add(path);
                if (unlabelled(source)) {
                    unlabelled.add(path);
                }
            }
        }

        assertThat(serving)
                .as("the files that make a server's settings")
                .contains(
                        "daemon/src/main/java/org/fuin/porelo/daemon/PoreloDaemon.java",
                        "daemon/src/main/java/org/fuin/porelo/daemon/McpTaskSockets.java",
                        "clearance/src/main/java/org/fuin/porelo/clearance/ClearanceService.java",
                        "wire-adapter/src/main/java/org/fuin/porelo/wire/adapter/AdapterHttp.java");
        assertThat(unlabelled).as("those that open the socket without the label").isEmpty();
    }

    @Test
    void theScanFindsEachWayToLeaveTheLabelOut() {
        final String labelled = "new HttpServer.Settings(socket, routes, " + OPENER + ");";

        assertThat(unlabelled("x = " + labelled)).isFalse();
        assertThat(unlabelled("x = HttpServer.Settings.of(socket, routes); y = " + labelled))
                .isFalse();
        assertThat(unlabelled("x = new HttpServer.Settings(socket, routes, null);")).isTrue();
        assertThat(unlabelled(labelled + " x = new HttpServer.Settings(socket, routes, null);"))
                .isTrue();
        assertThat(unlabelled("HttpServer.bind(HttpServer.Settings.of(socket, routes));")).isTrue();
        assertThat(unlabelled("x = new HttpServer.Settings(socket, null /* " + OPENER + " */);"))
                .isTrue();
        assertThat(unlabelled("HttpServer.Settings settings(Path socket);")).isFalse();
    }

    private static boolean unlabelled(final String source) {
        final String code = JavaSource.withoutComments(source);
        boolean made = false;
        final Matcher settings = MADE.matcher(code);
        while (settings.find()) {
            made = true;
            if (!settings.group(1).contains(OPENER)) {
                return true;
            }
        }
        return !made && USUAL.matcher(code).find();
    }
}
