package org.fuin.porelo.app.organization;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.app.account.AccountPaths;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.core.config.XdgPaths;
import org.fuin.porelo.organization.OrganizationQuestions;
import org.fuin.porelo.organization.OrganizationQuestions.Member;
import org.fuin.porelo.organization.OrganizationQuestions.Person;
import org.fuin.porelo.organization.access.FetchAccess;
import org.fuin.porelo.organization.access.ProjectFiles;
import org.fuin.porelo.vault.VaultFile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A speculative copy grants no authority when the completed check changes its owner or address. */
class ProjectShowSourceTest {
    private static final String ADDRESS = "https://forge.example/acme/demo.git";
    private static final Member MEMBER = new Member("reader", "developer", false);
    private static final Person PERSON =
            new Person(
                    "reader",
                    "Reader",
                    "reader@example.org",
                    "key",
                    "fingerprint",
                    "trusted",
                    LocalDate.MAX,
                    false,
                    "");
    @TempDir Path directory;
    private AccountContext machine;
    private OrganizationForge organization;
    private Path settings;

    @BeforeEach
    void settings() throws Exception {
        final XdgPaths paths =
                new XdgPaths(
                        directory.resolve("config"),
                        directory.resolve("state"),
                        directory.resolve("cache"),
                        directory.resolve("data"),
                        directory.resolve("run"));
        final AccountPaths accountPaths =
                (AccountPaths)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {AccountPaths.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("xdg")) return paths;
                                    throw new AssertionError(method.getName());
                                });
        machine =
                (AccountContext)
                        Proxy.newProxyInstance(
                                getClass().getClassLoader(),
                                new Class<?>[] {AccountContext.class},
                                (proxy, method, args) -> {
                                    if (method.getName().equals("paths")) return accountPaths;
                                    throw new AssertionError(method.getName());
                                });
        settings = OrganizationForge.file(machine);
        Files.createDirectories(settings.getParent());
        Files.writeString(
                settings,
                "adapter: git\nsettings:\n  repository: git@forge.example:acme/organization.git\n");
        organization = OrganizationForge.stated(machine).orElseThrow();
    }

    private OrganizationQuestions state(String changed) {
        return (OrganizationQuestions)
                Proxy.newProxyInstance(
                        getClass().getClassLoader(),
                        new Class<?>[] {OrganizationQuestions.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "whole" -> !changed.equals("incomplete");
                                    case "getProjects" ->
                                            changed.equals("removed")
                                                    ? List.of()
                                                    : List.of(
                                                            new OrganizationQuestions.Project(
                                                                    "demo",
                                                                    List.of(),
                                                                    List.of("reader"),
                                                                    "admin",
                                                                    true,
                                                                    null));
                                    case "getProjectRepository" ->
                                            Optional.of(
                                                    changed.equals("address")
                                                            ? ADDRESS + "-changed"
                                                            : ADDRESS);
                                    case "getProjectMembers" ->
                                            Optional.of(
                                                    List.of(
                                                            changed.equals("member")
                                                                    ? new Member(
                                                                            "reader", "admin",
                                                                            false)
                                                                    : MEMBER));
                                    case "getPersons" ->
                                            changed.equals("revoked") ? List.of() : List.of(PERSON);
                                    case "signingKeys" -> List.of();
                                    default -> throw new AssertionError(method.getName());
                                });
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "address",
                "member",
                "removed",
                "revoked",
                "incomplete",
                "organization",
                "login"
            })
    void aChangedCheckDiscardsTheCopyUnreadBeforeTheOrdinaryRead(String changed) throws Exception {
        final Path scratch = Files.createDirectory(directory.resolve("scratch"));
        final AtomicBoolean judged = new AtomicBoolean();
        final ProjectShowFetch fetching =
                new ProjectShowFetch(
                        () ->
                                new ProjectFiles.Fetched() {
                                    public ProjectFiles.Read judge(
                                            List<OrganizationQuestions.SigningKey> keys) {
                                        judged.set(true);
                                        throw new AssertionError("obsolete copy was judged");
                                    }

                                    public void close() throws java.io.IOException {
                                        Files.delete(scratch);
                                    }
                                });
        final ProjectShowSource.Source source =
                ProjectShowSource.Source.of("demo", "reader", state("same"));
        try (ProjectShowSource early = new ProjectShowSource(organization, source, fetching)) {
            if (changed.equals("organization"))
                Files.writeString(
                        settings,
                        "adapter: git\nsettings:\n  repository: git@forge.example:other/organization.git\n");
            assertThat(
                            early.read(
                                    machine,
                                    state(changed),
                                    changed.equals("login") ? "another" : "reader",
                                    List.of()))
                    .isNull();
            assertThat(scratch)
                    .as("fallback cannot run alongside the abandoned fetch")
                    .doesNotExist();
        }
        assertThat(judged).isFalse();
    }

    /** Harm: with a vault, as most people have one, every project page would wait twice again. */
    @Test
    void anOpenVaultLetsTheFetchBeginAndAShutOneDoesNot() {
        assertThat(ProjectShowSource.shut(vault(true, true))).isFalse();
        assertThat(ProjectShowSource.shut(vault(true, false))).isTrue();
        assertThat(ProjectShowSource.shut(vault(false, false))).isFalse();
    }

    /** Harm: a question of git's appears in the middle of the check, for a copy nobody may use. */
    @Test
    void theEarlyFetchAsksNobodyAndKeepsWhatItWasLent() {
        final AtomicBoolean closed = new AtomicBoolean();
        final FetchAccess.Lease lent =
                new FetchAccess.Lease() {
                    @Override
                    public Map<String, String> environment() {
                        return Map.of("KEPT", "yes", "GIT_TERMINAL_PROMPT", "1");
                    }

                    @Override
                    public List<String> arguments() {
                        return List.of("-c", "kept=yes");
                    }

                    @Override
                    public Set<String> lent() {
                        return Set.of("value");
                    }

                    @Override
                    public void close() {
                        closed.set(true);
                    }
                };
        try (FetchAccess.Lease quiet = ProjectShowSource.askingNobody(lent)) {
            assertThat(quiet.environment())
                    .containsEntry("KEPT", "yes")
                    .containsEntry("GIT_TERMINAL_PROMPT", "0")
                    .containsEntry("SSH_ASKPASS_REQUIRE", "never");
            assertThat(quiet.arguments()).containsExactly("-c", "kept=yes");
            assertThat(quiet.lent()).containsExactly("value");
        }
        assertThat(closed).isTrue();
    }

    private static AccountContext vault(final boolean exists, final boolean open) {
        return (AccountContext)
                Proxy.newProxyInstance(
                        ProjectShowSourceTest.class.getClassLoader(),
                        new Class<?>[] {AccountContext.class},
                        (proxy, method, args) ->
                                switch (method.getName()) {
                                    case "hasVault" -> exists;
                                    case "openerWithoutMoving" ->
                                            open
                                                    ? Optional.of(
                                                            VaultFile.Opener.passphrase(
                                                                    "x".toCharArray()))
                                                    : Optional.empty();
                                    default -> throw new AssertionError(method.getName());
                                });
    }
}
