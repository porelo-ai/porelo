package org.fuin.porelo.app.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloPaths;
import org.fuin.porelo.app.messaging.Conversations;
import org.fuin.porelo.app.messaging.TransportTestRunner;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.wire.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A project's row in a listing carries its conversation: the button that opens its room reads it. A
 * project the host carried and the person had not taken yet had none, so the room could not be
 * opened before a first task (2026-11-14).
 */
class ProjectRowConversationTest {

    @TempDir private Path dir;

    private PoreloContext context() {
        final XdgPaths xdg =
                XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        return new PoreloContext(
                new TransportTestRunner(),
                new PoreloPaths(xdg, dir.resolve("bin")),
                arguments -> 0);
    }

    /** Writes the host's file of a project, as a host carrying it for this person does. */
    private Path hostFiles(
            final @org.jspecify.annotations.Nullable String homeserver, final String room)
            throws IOException {
        final Path hostFiles = Files.createDirectories(dir.resolve("host-files"));
        final Map<String, @org.jspecify.annotations.Nullable Object> file =
                new java.util.LinkedHashMap<>();
        file.put("project", "demo");
        file.put("revision", "the-organizations");
        file.put("address", "git@forge.example.org:acme/demo.git");
        file.put("fetch_from", null);
        file.put("signing_keys", List.of());
        if (homeserver != null) {
            final Map<String, Object> settings = new java.util.LinkedHashMap<>();
            settings.put("homeserver", homeserver);
            if (room != null) {
                settings.put("room", room);
            }
            file.put("transport", Map.of("adapter", "chat", "settings", settings));
        }
        Files.writeString(hostFiles.resolve("demo.json"), Json.write(file));
        return hostFiles;
    }

    @Test
    void aCarriedProjectNotTakenHereListsItsTransportNotReadyYetAndNamesNoRoom()
            throws IOException {
        final Path hostFiles = hostFiles("unix:/run/porelo-chat/client.sock", "#demo:host");
        final ProjectInventory.Summary carried =
                ProjectInventory.Summary.builder()
                        .name("demo")
                        .securityClass(null)
                        .file(null)
                        .mirror(null)
                        .pending(0)
                        .tasks(0)
                        .running(0)
                        .build()
                        .asCarried();

        final Map<String, Object> messages = Conversations.ofProject(context(), carried, hostFiles);

        assertThat(messages).isNotNull();
        assertThat(messages)
                .containsEntry("transport", "chat")
                .as("settings are the transport's own and pass through unread: no room is named")
                .containsEntry("conversation", "")
                .containsEntry("room", "")
                .containsEntry("ready", false)
                .containsEntry("admitted", false);
        assertThat((String) messages.get("detail")).contains("set up");
    }

    @Test
    void aCarriedProjectWhoseHostNamesNoHomeserverHasNoConversation() throws IOException {
        final Path hostFiles = hostFiles(null, "#demo:host");
        final ProjectInventory.Summary carried =
                ProjectInventory.Summary.builder()
                        .name("demo")
                        .securityClass(null)
                        .file(null)
                        .mirror(null)
                        .pending(0)
                        .tasks(0)
                        .running(0)
                        .build()
                        .asCarried();

        assertThat(Conversations.ofProject(context(), carried, hostFiles)).isNull();
    }

    @Test
    void aFileThatDoesNotReadSaysSoInsteadOfDroppingTheConversation() throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(file, "project: [not a project\n");
        final ProjectInventory.Summary broken =
                ProjectInventory.Summary.builder()
                        .name("demo")
                        .securityClass(null)
                        .file(file.toString())
                        .mirror(null)
                        .pending(0)
                        .tasks(0)
                        .running(0)
                        .build();

        final Map<String, Object> messages =
                Conversations.ofProject(context(), broken, dir.resolve("no-host"));

        assertThat(messages).isNotNull();
        assertThat(messages).containsEntry("ready", false);
        assertThat((String) messages.get("detail")).contains("does not read");
    }

    @Test
    void theDetailOfAFileThatDoesNotReadNamesACommandTheTreeHas() throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(file, "project: [not a project\n");
        final ProjectInventory.Summary broken =
                ProjectInventory.Summary.builder()
                        .name("demo")
                        .securityClass(null)
                        .file(file.toString())
                        .mirror(null)
                        .pending(0)
                        .tasks(0)
                        .running(0)
                        .build();

        final Map<String, Object> messages =
                Conversations.ofProject(context(), broken, dir.resolve("no-host"));

        assertThat(messages).isNotNull();
        final java.util.regex.Matcher named =
                java.util.regex.Pattern.compile("'porelo ([a-z]+(?: [a-z]+)*)([^']*)'")
                        .matcher((String) messages.get("detail"));
        assertThat(named.find()).as("the detail quotes a porelo command").isTrue();
        final picocli.CommandLine root = org.fuin.porelo.app.PoreloCli.commandLine(context());
        picocli.CommandLine found = root;
        for (final String word : named.group(1).split(" ")) {
            found = found.getSubcommands().get(word);
            assertThat(found).as("the command tree has '%s'", named.group(1)).isNotNull();
        }
        final java.util.List<String> options =
                java.util.regex.Pattern.compile("--[a-z-]+")
                        .matcher(named.group(2))
                        .results()
                        .map(java.util.regex.MatchResult::group)
                        .toList();
        for (final String option : options) {
            assertThat(found.getCommandSpec().findOption(option))
                    .as("the command has the option %s", option)
                    .isNotNull();
        }
        assertThat(options)
                .as("the command it names only says why, it starts nothing")
                .contains("--dry-run");
    }

    @Test
    void aRefusedValueInTheFileNeverReachesTheDetail() throws IOException {
        // A project file's refusal quotes the value it refused, here a password in an address.
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                "project: {name: demo, security_class: online, central:"
                        + " \"https://forge.example.org/demo.git\"}\n"
                        + "image: {from: \"ubuntu:24.04\"}\n"
                        + "builds: {adapter: forge, address: \"https://forge.example.org/\", api:"
                        + " \"http://u:example-password@forge.example.org\"}\n");
        final ProjectInventory.Summary refused =
                ProjectInventory.Summary.builder()
                        .name("demo")
                        .securityClass(null)
                        .file(file.toString())
                        .mirror(null)
                        .pending(0)
                        .tasks(0)
                        .running(0)
                        .build();

        final Map<String, Object> messages =
                Conversations.ofProject(context(), refused, dir.resolve("no-host"));

        assertThat(messages).isNotNull();
        assertThat(messages.toString()).doesNotContain("example-password");
    }

    @Test
    void aFileWithoutAConversationStillHasNone() throws IOException {
        final Path file = dir.resolve("project.yml");
        Files.writeString(
                file,
                "project:\n  name: \"demo\"\n  security_class: \"guarded\"\nimage:\n  from:"
                        + " \"ubuntu:24.04\"\n");
        final ProjectInventory.Summary plain =
                ProjectInventory.Summary.builder()
                        .name("demo")
                        .securityClass(null)
                        .file(file.toString())
                        .mirror(null)
                        .pending(0)
                        .tasks(0)
                        .running(0)
                        .build();

        assertThat(Conversations.ofProject(context(), plain, dir.resolve("no-host"))).isNull();
    }
}
