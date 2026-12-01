package org.fuin.porelo.clearance;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.freedesktop.dbus.connections.impl.DBusConnection;
import org.freedesktop.dbus.connections.impl.DBusConnectionBuilder;
import org.freedesktop.dbus.types.UInt32;
import org.freedesktop.dbus.types.Variant;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * DesktopPrompt against a session bus of the test's own, on the JVM and in an image built with the
 * jars' own metadata: dbus-java's proxies, signal classes, service providers and JNI reach are all
 * taken on the way to an answer.
 *
 * <p>The bus runs from a configuration of the test's own: it listens in the test's directory and
 * activates no service, so neither the account's desktop nor its notification daemon is reached.
 */
class NativeDesktopPromptTest {

    private static final String ADDRESS = "DBUS_SESSION_BUS_ADDRESS";

    private static final String PATH = "/org/freedesktop/Notifications";

    private static final UInt32 SHOWN = new UInt32(7);

    @TempDir Path directory;

    private @Nullable Process bus;

    private @Nullable DBusConnection service;

    @BeforeEach
    void startAPrivateSessionBus() throws Exception {
        final Path config = directory.resolve("bus.conf");
        Files.writeString(
                config,
                """
                <!DOCTYPE busconfig PUBLIC "-//freedesktop//DTD D-Bus Bus Configuration 1.0//EN"
                 "http://www.freedesktop.org/standards/dbus/1.0/busconfig.dtd">
                <busconfig>
                  <type>session</type>
                  <listen>unix:path=%s</listen>
                  <auth>EXTERNAL</auth>
                  <policy context="default">
                    <allow send_destination="*"/>
                    <allow receive_sender="*"/>
                    <allow own="*"/>
                  </policy>
                </busconfig>
                """
                        .formatted(directory.resolve("bus")),
                StandardCharsets.UTF_8);
        final Path errors = directory.resolve("bus.err");
        final ProcessBuilder builder =
                new ProcessBuilder(
                                "dbus-daemon",
                                "--config-file=" + config,
                                "--nofork",
                                "--nopidfile",
                                "--print-address=1")
                        .redirectError(errors.toFile());
        // Nothing of the account's desktop reaches the bus.
        builder.environment().keySet().retainAll(List.of("PATH", "HOME", "LANG"));
        final Process started = builder.start();
        bus = started;
        final String address =
                CompletableFuture.supplyAsync(() -> firstLine(started)).get(10, TimeUnit.SECONDS);
        assertThat(address)
                .as("the private bus's address; its errors: %s", Files.readString(errors))
                .isNotBlank();
        // dbus-java reads the address from this property before the environment, so the account's
        // own session bus is never reached.
        System.setProperty(ADDRESS, address.strip());
        // Not shared: DesktopPrompt opens, authenticates and closes a connection of its own.
        final DBusConnection connection =
                DBusConnectionBuilder.forSessionBus().withShared(false).build();
        service = connection;
        connection.requestBusName("org.freedesktop.Notifications");
    }

    @AfterEach
    void stopTheBus() throws InterruptedException {
        System.clearProperty(ADDRESS);
        final DBusConnection connection = service;
        final Process process = bus;
        try {
            if (connection != null) {
                connection.disconnect();
            }
        } finally {
            if (process != null) {
                process.destroy();
                if (!process.waitFor(5, TimeUnit.SECONDS)) {
                    process.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
                }
            }
        }
    }

    @Test
    void anAnswerOnTheBusReachesTheQuestion() throws Exception {
        final DBusConnection connection = service;
        assertThat(connection).as("the notification service's connection").isNotNull();
        final AtomicBoolean asked = new AtomicBoolean();
        final AtomicBoolean done = new AtomicBoolean();
        final AtomicReference<@Nullable Throwable> failed = new AtomicReference<>();
        connection.exportObject(PATH, new AllowingNotifications(asked));
        // The signal is sent until the question is done: the prompt only takes it once it knows
        // which notification it showed, which is after Notify has answered.
        final Thread clicks =
                Thread.ofPlatform().daemon().start(() -> click(connection, asked, done, failed));

        final Verdict verdict;
        try (DesktopPrompt prompt = new DesktopPrompt(Duration.ofSeconds(20))) {
            verdict =
                    prompt.ask(
                            new ClearanceRequest(
                                    "myproject", "shell", "1.1.1.1:443", "1.1.1.1", "tcp"));
        } finally {
            done.set(true);
            clicks.join();
        }

        assertThat(failed.get()).as("the answering side's failure").isNull();
        assertThat(asked).as("the notification was shown").isTrue();
        assertThat(verdict)
                .as("the click on allow, as the prompt took it")
                .isEqualTo(Verdict.ALLOW);
    }

    private static void click(
            final DBusConnection connection,
            final AtomicBoolean asked,
            final AtomicBoolean done,
            final AtomicReference<@Nullable Throwable> failed) {
        try {
            while (!done.get() && !Thread.currentThread().isInterrupted()) {
                if (asked.get()) {
                    connection.sendMessage(
                            new DesktopPrompt.Notifications.ActionInvoked(
                                    PATH, SHOWN, DesktopPrompt.ALLOW));
                }
                Thread.sleep(50);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception | Error ex) {
            // Handed to the test, which would otherwise see only the prompt's timeout.
            failed.set(ex);
        }
    }

    private static String firstLine(final Process process) {
        try {
            final BufferedReader out =
                    new BufferedReader(
                            new InputStreamReader(
                                    process.getInputStream(), StandardCharsets.UTF_8));
            final String line = out.readLine();
            return line == null ? "" : line;
        } catch (IOException ex) {
            throw new IllegalStateException("Cannot read the private bus's address", ex);
        }
    }

    /** The desktop's notification service, answering every question with a click on allow. */
    private static final class AllowingNotifications implements DesktopPrompt.Notifications {

        private final AtomicBoolean asked;

        AllowingNotifications(final AtomicBoolean asked) {
            this.asked = asked;
        }

        @Override
        public UInt32 Notify(
                final String appName,
                final UInt32 replacesId,
                final String appIcon,
                final String summary,
                final String body,
                final List<String> actions,
                final Map<String, Variant<?>> hints,
                final int timeout) {
            asked.set(true);
            return SHOWN;
        }

        @Override
        public void CloseNotification(final UInt32 id) {
            // Nothing is shown, so nothing closes.
        }

        @Override
        public String getObjectPath() {
            return PATH;
        }
    }
}
