package org.fuin.porelo.app.organization;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialSeams;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.credential.Credential;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

/** Shared fixtures for the split command tests. */
abstract class ClientChangesSupport {

    static final String TOKEN = "stub-token";

    static final String SSH_ADDRESS = "git@forge.example.org:acme/organization.git";

    static final Pattern REVISION = Pattern.compile("\"revision\":\"([0-9a-f]+)\"");

    static final Pattern PASSING =
            Pattern.compile(
                    "[0-9a-f]{64}|[0-9a-f]{40}|bk-[0-9-]+-[0-9a-f]{8}"
                            + "|[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z"
                            + "|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    @TempDir Path dir;

    RegistryCheckout machine;

    TestOrganization organization;

    BothPrograms programs;

    String base = "";

    @BeforeEach
    void account() throws Exception {
        machine = new RegistryCheckout(dir);
        programs = new BothPrograms(dir);
        programs.startThemselves();
        organization = new TestOrganization(machine);
        organization.git("config", "receive.denyCurrentBranch", "updateInstead");
        organization.filed("michael");
        organization.filed("alice");
        organization
                .writes()
                .addProject(organization.change("michael", "michael", "demo"), "demo", "michael");
        final Path card = machine.paths.xdg().config().resolve("identity/card");
        Files.createDirectories(card.getParent());
        Files.writeString(card, organization.card("michael"));
        Files.writeString(dir.resolve("bob.card"), machine.card("bob", "bob"));
        Files.writeString(dir.resolve("alice.card"), machine.card("alice", "bob"));
        Files.writeString(dir.resolve("bob.pub"), machine.key("bob") + "\n");
        Files.writeString(dir.resolve("michael.pub"), machine.key("michael") + "\n");
        Files.writeString(dir.resolve("host.pub"), machine.key("hank") + "\n");
        Files.writeString(dir.resolve("pin"), "michael " + machine.key("michael") + "\n");
        Files.writeString(
                dir.resolve("signers"),
                "michael namespaces=\"git\" " + machine.key("michael") + "\n");
        Files.writeString(
                dir.resolve("known-hosts"), "forge.example.org " + machine.key("hank") + "\n");
        Files.writeString(
                dir.resolve("host.yml"),
                "adapter: git\nsettings:\n  repository: "
                        + SSH_ADDRESS
                        + "\n  forge_adapter: stub-forge\n");
        Files.writeString(
                dir.resolve("fetched.json"),
                Json.write(
                        Map.of(
                                "revision",
                                "0".repeat(40),
                                "projects",
                                List.of(
                                        Map.of(
                                                "project",
                                                "demo",
                                                "members",
                                                List.of(),
                                                "signing_keys",
                                                List.of(
                                                        Map.of(
                                                                "login",
                                                                "michael",
                                                                "key",
                                                                machine.key("michael"),
                                                                "valid_from",
                                                                "2026-01-01",
                                                                "valid_until",
                                                                "2030-01-01")))))));
        for (final String each : List.of("acme/demo.git", "fresh/organization.git")) {
            organization.git(
                    "init",
                    "-q",
                    "--bare",
                    "--initial-branch=main",
                    dir.resolve("repositories").resolve(each).toString());
        }
        machine.agent("michael", "bob");
        programs.variable("SSH_AUTH_SOCK", dir.resolve("agent.sock").toString());
        programs.variable("PORELO_TEST_TOKEN", TOKEN);
        forge();
        git();
        host();
        scan();
        CredentialSeams.recordOnly(
                new CredentialDeclarations(machine.context()),
                new Credential(
                        "forge",
                        Credential.Instance.at("stub-forge", "https://forge.example.org/"),
                        null,
                        new Credential.Holder("PERSON", null),
                        null,
                        "token",
                        Map.of(),
                        Map.of(),
                        Credential.Source.ENVIRONMENT,
                        "PORELO_TEST_TOKEN",
                        null,
                        false));
        base = organization.git("rev-parse", "main");
        programs.keep();
    }

    @AfterEach
    void close() throws IOException {
        programs.close();
        machine.close();
    }

    /** Installs the stub forge as a program that knows this organization's people. */
    void forge() throws Exception {
        final Map<String, Object> keys = new LinkedHashMap<>();
        // Bob's key is the next one of the other two, whom a change replaces a key of.
        for (final String login : List.of("michael", "alice", "bob")) {
            final List<String> listed = List.of(machine.key(login), machine.key("bob"));
            keys.put(login, Map.of("authentication", listed, "signing", listed));
        }
        final Path answers = dir.resolve("forge-answers.json");
        Files.writeString(
                answers,
                Json.write(
                        Map.ofEntries(
                                Map.entry("token", TOKEN),
                                Map.entry("gitAddresses", List.of("https://<host>/")),
                                Map.entry(
                                        "accounts",
                                        Map.of(
                                                StubReader.tokenKey(TOKEN),
                                                Map.of(
                                                        "porelo/forgeAccountId", "77",
                                                        "porelo/forgeAccountName", "michael"))),
                                Map.entry(
                                        "pullRequests",
                                        Map.of(
                                                TestOrganization.ADDRESS,
                                                List.of(),
                                                TestOrganization.ADDRESS.replace(".git", ""),
                                                List.of())),
                                Map.entry(
                                        "deployKeys",
                                        Map.of(
                                                TestOrganization.ADDRESS,
                                                List.of(),
                                                TestOrganization.ADDRESS.replace(".git", ""),
                                                List.of())),
                                Map.entry(
                                        "directory",
                                        Map.of(
                                                "keys",
                                                keys,
                                                "profiles",
                                                Map.of(
                                                        "michael",
                                                        Map.of(
                                                                "login", "michael", "name",
                                                                "Michael")),
                                                "hostKeys",
                                                Map.of(
                                                        "https://forge.example.org/",
                                                        List.of(machine.key("hank"))),
                                                "roles",
                                                Map.of(
                                                        "acme",
                                                        Map.of(
                                                                "michael", "owner", "alice",
                                                                "owner", "*", "member"),
                                                        "fresh",
                                                        Map.of("michael", "owner")))))));
        final Path folder =
                Files.createDirectories(
                        machine.paths.adapterRoots().getFirst().resolve("stub-forge"));
        program(
                folder.resolve("adapter"),
                "export "
                        + StubReader.ANSWERS
                        + "='"
                        + answers
                        + "'\nexec '"
                        + Path.of(System.getProperty("java.home"), "bin/java")
                        + "' -XX:TieredStopAtLevel=1 -XX:+UseSerialGC"
                        + " --enable-native-access=ALL-UNNAMED -cp '"
                        + System.getProperty("java.class.path")
                        + "' "
                        + StubReader.class.getName()
                        + " \"$@\" 2>>'"
                        + dir.resolve("adapter.err")
                        + "'\n");
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
    }

    /** Puts the organization's repository in place of its address, for git alone. */
    void git() throws Exception {
        program(
                Files.createDirectories(dir.resolve("path")).resolve("git"),
                "helper=\nfor argument do\n"
                        + "    shift\n"
                        + "    case \"$argument\" in\n"
                        + "    credential.https://forge.example.org*.helper=!*)"
                        + " helper=$argument ;;\n"
                        + "    '"
                        + TestOrganization.ADDRESS
                        + "' | '"
                        + SSH_ADDRESS
                        + "') argument='"
                        + organization.repo
                        + "' ;;\n"
                        + "    https://forge.example.org/*.git)"
                        + " argument='"
                        + dir.resolve("repositories")
                        + "'/\"${argument#https://forge.example.org/}\" ;;\n"
                        + "    esac\n"
                        + "    set -- \"$@\" \"$argument\"\n"
                        + "done\n"
                        // As git does at the forge's own question, which nothing here asks.
                        + "if [ -n \"$helper\" ]; then\n"
                        + "    printf 'protocol=https\\nhost=forge.example.org\\n\\n'"
                        + " | GIT_TERMINAL_PROMPT=0 /usr/bin/git -c \"$helper\" credential fill"
                        + " 2>>'"
                        + dir.resolve("helper.err")
                        + "' | /usr/bin/grep -qx 'password="
                        + TOKEN
                        + "' || { echo 'fatal: Authentication failed' >&2; exit 128; }\n"
                        + "    echo lent >>'"
                        + dir.resolve("lent")
                        + "'\n"
                        + "fi\n"
                        + "[ -z \"${GIT_ALLOW_PROTOCOL:-}\" ] || export GIT_ALLOW_PROTOCOL=file\n"
                        + "exec /usr/bin/git \"$@\"\n");
    }

    /** Answers the one key a host shows, as ssh-keyscan prints it. */
    void scan() throws Exception {
        program(
                dir.resolve("path/ssh-keyscan"),
                "for argument do :; done\n"
                        + "printf '%s %s\\n' \"$argument\" '"
                        + machine.key("hank")
                        + "'\n");
    }

    /** Plays a host that asks for the certificate of a task's key and shows what it was given. */
    void host() throws Exception {
        program(
                dir.resolve("path/ssh"),
                "printf '%s\\n' \"$@\"\n"
                        + "end=$(date -u -d '+1 hour' +%Y-%m-%dT%H:%M:%SZ)\n"
                        + "printf '{\"certify\":{\"key\":\"%s\",\"principal\":\"task:demo:fix\","
                        + "\"key_id\":\"porelo task fix by michael\",\"valid_before\":\"%s\","
                        + "\"certifiers\":[\"%s\"]}}\\n' '"
                        + machine.key("hank")
                        + "' \"$end\" '"
                        + machine.key("michael")
                        + "'\n"
                        + "read -r certificate\n"
                        + "printf '%s\\n' \"$certificate\" | ssh-keygen -L -f - |"
                        + " grep -A 1 -E 'Signing CA|Key ID|Principals'\n");
    }

    static void program(final Path file, final String text) throws Exception {
        Files.writeString(file, "#!/bin/sh\n" + text);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }

    /** What the calls of one program answered, and what the organization holds after them. */
    List<String> after(final Class<?> program, final List<String> calls) throws Exception {
        programs.restore();
        final List<String> said = new ArrayList<>();
        String revision = "";
        for (final String call : calls) {
            final boolean token = call.endsWith(" < token");
            final String[] arguments =
                    call.replace(" < token", "")
                            .replace("{dir}", dir.toString())
                            .replace("{base}", base)
                            .replace("{revision}", revision)
                            .replace("{hank}", machine.key("hank").replace(' ', '\u00a0'))
                            .replace("{pin}", machine.pin("hank"))
                            .split(" ");
            for (int i = 0; i < arguments.length; i++) {
                arguments[i] = arguments[i].replace('\u00a0', ' ');
            }
            final BothPrograms.Answer answer =
                    programs.askWith(token ? TOKEN : "", program, arguments);
            final Matcher named = REVISION.matcher(answer.out());
            revision = named.find() ? named.group(1) : revision;
            said.add(call + " = " + answer.exit());
            said.add(sorted(answer.out()));
            said.add(answer.err());
        }
        said.add(organization.git("log", "--format=%s", "main"));
        said.add(organization.git("ls-tree", "-r", "--name-only", "main"));
        for (final String each : List.of("acme/demo.git", "fresh/organization.git")) {
            said.add(
                    organization.git(
                            "--git-dir=" + dir.resolve("repositories").resolve(each),
                            "log",
                            "--all",
                            "--name-only",
                            "--format=%s"));
        }
        return settled(said);
    }

    /** An answer's fields in one order: a program writes some of them in the order of a hash. */
    static String sorted(final String out) {
        try {
            return String.valueOf(ordered(Json.parse(out.strip())));
        } catch (RuntimeException ex) {
            return out;
        }
    }

    static @Nullable Object ordered(final @Nullable Object value) {
        if (value instanceof Map<?, ?> map) {
            final Map<String, @Nullable Object> sorted = new TreeMap<>();
            map.forEach((name, each) -> sorted.put(String.valueOf(name), ordered(each)));
            return sorted;
        }
        return value instanceof List<?> list
                ? list.stream().map(ClientChangesTest::ordered).toList()
                : value;
    }

    /** The answers with each revision, id and time named by when it first came. */
    static List<String> settled(final List<String> said) {
        final Map<String, String> names = new LinkedHashMap<>();
        final List<String> settled = new ArrayList<>();
        for (final String each : said) {
            final Matcher passing = PASSING.matcher(each);
            settled.add(
                    passing.replaceAll(
                            found ->
                                    names.computeIfAbsent(
                                            found.group(), name -> "passing-" + names.size())));
        }
        return settled;
    }

    String read(final String name) throws IOException {
        return Files.exists(dir.resolve(name)) ? Files.readString(dir.resolve(name)) : "";
    }

    /** What the forge's adapter wrote beside its answers, for the words of a failure. */
    String adapterSaid() throws IOException {
        final Path said = dir.resolve("adapter.err");
        return Files.exists(said) ? said + ": " + Files.readString(said) : "nothing from it";
    }

    static List<String> calls(final String sequence) {
        return List.of(
                sequence.replace("--id ID", "--id 11111111-2222-3333-4444-555555555555")
                        .split("; "));
    }
}
