package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.assertj.core.api.SoftAssertions;
import org.fuin.porelo.app.PoreloCli;
import org.fuin.porelo.app.RegistryCheckout;
import org.fuin.porelo.app.TestCredentials;
import org.fuin.porelo.app.TestOrganization;
import org.fuin.porelo.app.account.CredentialSecrets;
import org.fuin.porelo.app.account.FollowCredential;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CredentialDeclarations;
import org.fuin.porelo.app.model.CredentialSeams;
import org.fuin.porelo.build.stub.StubReader;
import org.fuin.porelo.client.PoreloClient;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.vault.KernelKeyring;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * {@code porelo} and {@code porelo-client} make the same changes: each runs the same calls, as a
 * program of its own, from the same state of the account and of the organization. The person's key
 * is in a real ssh-agent, the forge is the stub adapter, and a {@code git} on the path puts the
 * organization's repository in place of its address, so nothing leaves the machine.
 *
 * <p>Slow: 47 cases took 717 seconds on the build machine under load, as every call of either
 * program starts a JVM of its own.
 */
@Tag("slow")
class ClientChangesTest {

    private static final String TOKEN = "stub-token";

    private static final String SSH_ADDRESS = "git@forge.example.org:acme/organization.git";

    private static final Pattern REVISION = Pattern.compile("\"revision\":\"([0-9a-f]+)\"");

    private static final Pattern PASSING =
            Pattern.compile(
                    "[0-9a-f]{64}|[0-9a-f]{40}|bk-[0-9-]+-[0-9a-f]{8}"
                            + "|[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9:.]+Z"
                            + "|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");

    @TempDir Path dir;

    private RegistryCheckout machine;

    private TestOrganization organization;

    private BothPrograms programs;

    private String base = "";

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
    private void forge() throws Exception {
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
                        + "' --enable-native-access=ALL-UNNAMED -cp '"
                        + System.getProperty("java.class.path")
                        + "' "
                        + StubReader.class.getName()
                        + " \"$@\" 2>>'"
                        + dir.resolve("adapter.err")
                        + "'\n");
        Files.setPosixFilePermissions(folder, PosixFilePermissions.fromString("rwx------"));
    }

    /** Puts the organization's repository in place of its address, for git alone. */
    private void git() throws Exception {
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
    private void scan() throws Exception {
        program(
                dir.resolve("path/ssh-keyscan"),
                "for argument do :; done\n"
                        + "printf '%s %s\\n' \"$argument\" '"
                        + machine.key("hank")
                        + "'\n");
    }

    /** Plays a host that asks for the certificate of a task's key and shows what it was given. */
    private void host() throws Exception {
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

    private static void program(final Path file, final String text) throws Exception {
        Files.writeString(file, "#!/bin/sh\n" + text);
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
    }

    /** What the calls of one program answered, and what the organization holds after them. */
    private List<String> after(final Class<?> program, final List<String> calls) throws Exception {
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
    private static String sorted(final String out) {
        try {
            return String.valueOf(ordered(Json.parse(out.strip())));
        } catch (RuntimeException ex) {
            return out;
        }
    }

    private static @Nullable Object ordered(final @Nullable Object value) {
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
    private static List<String> settled(final List<String> said) {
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

    @ParameterizedTest
    @ValueSource(
            strings = {
                "org --refresh --json",
                "org owner add alice --json; org owner remove alice --json",
                "org owner add alice --id ID --json; org owner add alice --id ID --json",
                "org admin add alice --json; org admin remove alice --json",
                "org person replace alice --card {dir}/alice.card --json",
                "org person revoke alice --json",
                "org person proposals --json",
                "org join --json",
                "org owner add alice --json; org leave --json",
                "org project add shop --admin michael --json; org project admin shop alice --json;"
                        + " org project remove shop --json",
                "org host add wharf6 --admin michael --json;"
                        + " org host change wharf6 --address 192.0.2.7 --ssh-port 22 --host-key"
                        + " {hank} --json; org host admin add wharf6 alice --json;"
                        + " org host admin remove wharf6 alice --json;"
                        + " org host-card wharf6 --json; org host remove wharf6 --json",
                "project create-repository demo --json;"
                        + " project sign demo --json; project sign demo --yes"
                        + " --base {revision} --json;"
                        + " project verify --repository {dir}/repositories/acme/demo.git --signers"
                        + " {dir}/signers --json; org host add wharf6 --admin michael --json;"
                        + " org host carry wharf6 demo --json; org host uncarry wharf6 demo --json",
                "project member add demo alice --role developer --json;"
                        + " project member role demo alice admin --json;"
                        + " project member lock demo alice --json;"
                        + " project member unlock demo alice --json;"
                        + " project member remove demo alice --json",
                "org signers --state {dir}/fetched.json --project demo --json",
                "org host add wharf6 --admin michael --json; org fetch --host wharf6 --settings"
                        + " {dir}/host.yml --ssh-key {dir}/host.pub --known-hosts"
                        + " {dir}/known-hosts --pin {dir}/pin --json",
                "org add-read-key --settings {dir}/host.yml --key {dir}/host.pub --json < token;"
                        + " org remove-read-key --settings {dir}/host.yml --key {dir}/host.pub"
                        + " --json < token",
                "org create https://forge.example.org/other/organization.git --check --json",
                "org create https://forge.example.org/fresh/organization.git --replace"
                        + " --forge-adapter stub-forge --json",
                "setup --organization https://forge.example.org/acme/organization.git --replace"
                        + " --forge-adapter stub-forge --json",
                "credentials trust-host wharf6 --json; credentials trust-host wharf6 --fingerprint"
                        + " {pin} --json",
                "task certify fix --host michael@wharf6 --project demo",
                "identity keys --json",
                "identity renew --json",
                "identity rotate --key {dir}/bob.pub --json",
                "identity revoke --lost --key {dir}/bob.pub --dry-run --json",
                "project open demo --json",
                "project init {dir}/registry --json"
            })
    void aChangeIsMadeTheSame(final String sequence) throws Exception {
        final List<String> calls = calls(sequence);

        final List<String> porelo = after(PoreloCli.class, calls);
        final List<String> client = after(PoreloClient.class, calls);

        final SoftAssertions both = new SoftAssertions();
        for (int i = 0; i < calls.size(); i++) {
            both.assertThat(porelo.get(3 * i))
                    .as("%s%s%s", porelo.get(3 * i + 1), porelo.get(3 * i + 2), adapterSaid())
                    .endsWith(" = 0");
        }
        both.assertThat(client).isEqualTo(porelo);
        both.assertAll();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "org owner add alice --json; org admin add alice --base {base} --json",
                "org join --withdraw --json",
                "org person accept alice --json",
                "org person decline alice --json",
                "org host refresh wharf6 --json",
                "project address demo https://forge.example.org/acme/moved.git --json",
                "project repository change demo app --review optional --json",
                "project repository remove demo app --json",
                "project sign-repository-file demo app --yes --json",
                "project repository add demo app --upstream"
                        + " https://forge.example.org/up/app.git --json",
                "project review demo required --json",
                "identity propose --json",
                "identity create --login michael --name Michael --key {dir}/bob.pub --json",
                "identity backup-key --organization --out {dir}/backup --json"
            })
    void aChangeThatIsRefusedIsRefusedTheSame(final String sequence) throws Exception {
        final List<String> calls = calls(sequence);

        final List<String> porelo = after(PoreloCli.class, calls);

        assertThat(porelo.get(3 * (calls.size() - 1))).as("%s", porelo).doesNotEndWith(" = 0");
        assertThat(after(PoreloClient.class, calls)).isEqualTo(porelo);
    }

    @Test
    void aProposalIsTheSameWithAVault() throws Exception {
        final Path vault = machine.paths.vault().vaultFile();
        Files.createDirectories(vault.getParent());
        Files.writeString(vault, "shut");
        Files.move(dir.resolve("kept"), dir.resolve("kept-before"));
        programs.keep();
        final List<String> calls = calls("identity propose --json");

        final List<String> porelo = after(PoreloCli.class, calls);

        assertThat(porelo.getFirst()).as("%s", porelo).endsWith(" = 0");
        assertThat(after(PoreloClient.class, calls)).isEqualTo(porelo);
    }

    @Test
    void anEmptyComputerIsSetUpTheSame() throws Exception {
        Files.delete(machine.paths.xdg().config().resolve("identity/card"));
        Files.delete(machine.paths.xdg().config().resolve("organization.yml"));
        Files.move(dir.resolve("kept"), dir.resolve("kept-before"));
        programs.keep();
        final List<String> calls =
                calls(
                        "setup --organization "
                                + TestOrganization.ADDRESS
                                + " --forge-adapter stub-forge --json; identity keys --json;"
                                + " identity show --json");

        final List<String> porelo = after(PoreloCli.class, calls);

        for (int i = 0; i < calls.size(); i++) {
            assertThat(porelo.get(3 * i))
                    .as("%s%s%s", porelo.get(3 * i + 1), porelo.get(3 * i + 2), adapterSaid())
                    .endsWith(" = 0");
        }
        assertThat(after(PoreloClient.class, calls)).isEqualTo(porelo);
    }

    // Harm: the Build is red when midnight falls between the two programs' runs.
    @Test
    void theDayTheProgramsRanOnTellsThemNotApart() {
        final LocalDate day = LocalDate.of(2026, 12, 27);
        final BothPrograms.Answer before =
                BothPrograms.answer(0, "{\"created\":\"2026-12-27\"}", "", day, day);
        final LocalDate next = day.plusDays(1);

        for (final LocalDate began : List.of(day, next)) {
            assertThat(BothPrograms.answer(0, "{\"created\":\"2026-12-28\"}", "", began, next))
                    .isEqualTo(before);
        }
        assertThat(BothPrograms.answer(0, "{\"created\":\"2026-12-26\"}", "", day, next))
                .as("another day than the one it ran on")
                .isNotEqualTo(before);
        final String moment = "2026-12-27T23:59:59Z bk-2026-12-27-22b7eeb7";
        assertThat(BothPrograms.answer(0, moment, "", day, next).out())
                .as("a moment and an id")
                .isEqualTo(moment);
    }

    @Test
    void anIdentityIsMadeTheSame() throws Exception {
        Files.delete(machine.paths.xdg().config().resolve("identity/card"));
        Files.move(dir.resolve("kept"), dir.resolve("kept-before"));
        programs.keep();
        final List<String> calls =
                calls(
                        "identity create --login bob --name Bob --key {dir}/bob.pub"
                                + " --json; identity show --json");

        final List<String> porelo = after(PoreloCli.class, calls);

        assertThat(porelo.getFirst()).as("%s", porelo).endsWith(" = 0");
        assertThat(after(PoreloClient.class, calls)).isEqualTo(porelo);
    }

    @ParameterizedTest
    @ValueSource(classes = {PoreloCli.class, PoreloClient.class})
    void gitGetsTheTokenFromTheProgramThatLendsIt(final Class<?> program) throws Exception {
        final BothPrograms.Answer answer = programs.ask(program, "org", "--refresh", "--json");

        assertThat(answer.exit()).as("%s%s", answer.out(), answer.err()).isZero();
        assertThat(dir.resolve("lent")).as("git asked the program's own helper").exists();
        assertThat(answer.out() + answer.err() + read("helper.err")).doesNotContain(TOKEN);
    }

    @ParameterizedTest
    @ValueSource(classes = {PoreloCli.class, PoreloClient.class})
    void aTokenOfTheOpenVaultReachesGitThroughTheProgramsOwnHelper(final Class<?> program)
            throws Exception {
        assumeTrue(KernelKeyring.available(), KernelKeyring::unavailable);
        final char[] passphrase = "test-passphrase".toCharArray();
        final PoreloContext context = machine.context();
        final Credential record =
                TestCredentials.of(
                        "vaulted",
                        "token",
                        "https://git.example.org/",
                        "michael",
                        "git",
                        Credential.Source.VAULT);
        CredentialSeams.recordOnly(new CredentialDeclarations(context), record);
        context.vault()
                .write(
                        Map.of(record.vaultName(), CredentialSecrets.bind(record, "vault-token")),
                        passphrase);
        // Where 'vault unlock' keeps it: a passphrase typed in one process lends git nothing.
        final KernelKeyring unlocked = new KernelKeyring(context.paths().vault().vaultKeyringKey());
        unlocked.store(passphrase);
        final Path binary = programs.binary(program);
        final String before = System.setProperty("porelo.binary", binary.toString());
        try (FollowCredential lent =
                FollowCredential.open(
                        context,
                        "https://git.example.org/acme/a.git",
                        "test",
                        () -> new NeedCredentials(context))) {
            final List<String> command = new ArrayList<>(List.of("/usr/bin/git"));
            command.addAll(lent.arguments());
            command.addAll(List.of("credential", "fill"));
            assertThat(command)
                    .as("no token on git's command line")
                    .noneMatch(each -> each.contains("vault-token"));
            final ProcessBuilder start =
                    new ProcessBuilder(command)
                            .redirectOutput(dir.resolve("filled").toFile())
                            .redirectError(dir.resolve("helper.err").toFile());
            start.environment().putAll(lent.environment());
            start.environment().put("GIT_TERMINAL_PROMPT", "0");
            final Process git = start.start();
            try (OutputStream asked = git.getOutputStream()) {
                asked.write(
                        "protocol=https\nhost=git.example.org\n\n"
                                .getBytes(StandardCharsets.UTF_8));
            }

            assertThat(git.waitFor(60, TimeUnit.SECONDS)).isTrue();
            assertThat(git.exitValue()).as(read("helper.err")).isZero();
        } finally {
            unlocked.forget();
            if (before == null) {
                System.clearProperty("porelo.binary");
            } else {
                System.setProperty("porelo.binary", before);
            }
        }

        assertThat(Files.readAllLines(dir.resolve("filled")))
                .contains("username=michael", "password=vault-token");
        assertThat(read("helper.err")).doesNotContain("vault-token");
    }

    private String read(final String name) throws IOException {
        return Files.exists(dir.resolve(name)) ? Files.readString(dir.resolve(name)) : "";
    }

    /** What the forge's adapter wrote beside its answers, for the words of a failure. */
    private String adapterSaid() throws IOException {
        final Path said = dir.resolve("adapter.err");
        return Files.exists(said) ? said + ": " + Files.readString(said) : "nothing from it";
    }

    private static List<String> calls(final String sequence) {
        return List.of(
                sequence.replace("--id ID", "--id 11111111-2222-3333-4444-555555555555")
                        .split("; "));
    }
}
