package org.fuin.porelo.build.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * What the directory and administration clients make of answers an adapter wrote by hand: nothing
 * the typed server would send, and nothing that may reach a person or a decision unchecked.
 */
class RawForgeAnswersTest {

    private static final String API = "https://forge.example/";

    private static final String REPOSITORY = "https://forge.example/o/r";

    /** A distinctive stand-in for a lent token, so a leak is found by text. */
    private static final String SECRET = "ghp_sentinel123";

    private static final ForgeAccess TOKEN = new ForgeAccess(API, SECRET);

    @TempDir Path directory;

    private static Map<String, Object> frame(final Object parameters) {
        return Map.of("parameters", parameters);
    }

    private static Map<String, Object> entry(
            final String need, final Object permission, final String state) {
        final Map<String, Object> entry = new java.util.LinkedHashMap<>();
        entry.put("need", need);
        entry.put("permission", permission);
        entry.put("state", state);
        return entry;
    }

    @SafeVarargs
    private static List<Object> reach(final Map<String, Object>... entries) {
        return List.of(frame(Map.of("reach", List.of(entries))));
    }

    private InstalledDirectoryReader directory(final Map<String, List<Object>> answers)
            throws IOException {
        return new InstalledDirectoryReader(
                RawForgeAdapter.NAME,
                Catalogs.of(RawForgeAdapter.install(directory, answers), RawForgeAdapter.NAME),
                directory.resolve("d.sock"));
    }

    private InstalledAdminWriter admin(final Map<String, List<Object>> answers) throws IOException {
        return new InstalledAdminWriter(
                RawForgeAdapter.NAME,
                Catalogs.of(RawForgeAdapter.install(directory, answers), RawForgeAdapter.NAME),
                directory.resolve("a.sock"));
    }

    private static List<Object> fourReady(final Object permissionOfWorkflows) {
        return reach(
                entry("members", "read:org", "ready"),
                entry("administration", "repo", "ready"),
                entry("contents", "repo", "ready"),
                entry("workflows", permissionOfWorkflows, "missing"));
    }

    @Test
    void aReachPermissionHoldingTheLentTokenIsRejectedNotPassedOn() throws IOException {
        try (InstalledDirectoryReader reader =
                directory(Map.of(DirectoryProtocol.REACH, fourReady("workflow for " + SECRET)))) {
            assertThatThrownBy(() -> reader.reach(TOKEN, "o", "r"))
                    .as("a permission naming the token is no permission")
                    .isInstanceOf(BuildReaderException.class)
                    .satisfies(
                            ex ->
                                    assertThat(String.valueOf(ex.getMessage()))
                                            .doesNotContain(SECRET));
        }
    }

    @Test
    void aReachPermissionThatIsNoTextIsRejectedNeverRenderedAsNull() throws IOException {
        try (InstalledDirectoryReader reader =
                directory(Map.of(DirectoryProtocol.REACH, fourReady(null)))) {
            assertThatThrownBy(() -> reader.reach(TOKEN, "o", "r"))
                    .isInstanceOf(BuildReaderException.class);
        }
        try (InstalledDirectoryReader reader =
                directory(Map.of(DirectoryProtocol.REACH, fourReady("two\nlines")))) {
            assertThatThrownBy(() -> reader.reach(TOKEN, "o", "r"))
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void aReachAnswerWithOneNeedIsRejectedNeverReadyForTheOthers() throws IOException {
        try (InstalledDirectoryReader reader =
                directory(
                        Map.of(
                                DirectoryProtocol.REACH,
                                reach(entry("members", "read:org", "ready"))))) {
            assertThatThrownBy(() -> reader.reach(TOKEN, "o", "r"))
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void aReachAnswerNamingANeedTwiceIsRejectedEvenAtFourEntries() throws IOException {
        try (InstalledDirectoryReader reader =
                directory(
                        Map.of(
                                DirectoryProtocol.REACH,
                                reach(
                                        entry("members", "read:org", "ready"),
                                        entry("members", "read:org", "ready"),
                                        entry("contents", "repo", "ready"),
                                        entry("workflows", "workflow", "ready"))))) {
            assertThatThrownBy(() -> reader.reach(TOKEN, "o", "r"))
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void eachNeedOnceIsAReachInTheContractsOrder() throws IOException {
        try (InstalledDirectoryReader reader =
                directory(
                        Map.of(
                                DirectoryProtocol.REACH,
                                reach(
                                        entry("workflows", "workflow", "missing"),
                                        entry("contents", "repo", "ready"),
                                        entry("administration", "repo", "unknown"),
                                        entry("members", "read:org", "ready"))))) {
            assertThat(reader.reach(TOKEN, "o", "r"))
                    .extracting(TokenReach::need)
                    .containsExactly(
                            TokenReach.Need.MEMBERS,
                            TokenReach.Need.ADMINISTRATION,
                            TokenReach.Need.CONTENTS,
                            TokenReach.Need.WORKFLOWS);
        }
    }

    @SafeVarargs
    private static List<Object> keys(final Map<String, Object>... rows) {
        return List.of(frame(Map.of("keys", List.of(rows))));
    }

    private static Map<String, Object> row(final String field, final Object value) {
        final Map<String, Object> row = new java.util.LinkedHashMap<>();
        row.put("id", "7");
        row.put("title", "t");
        row.put("key", "ssh-ed25519 AAAA");
        row.put("readOnly", Boolean.TRUE);
        row.put(field, value);
        return row;
    }

    @Test
    void aDeployKeyRowWithoutItsKeyOrIdIsMalformedNeverAKeyNamedNull() throws IOException {
        final Map<String, Object> noKey = row("key", null);
        noKey.remove("key");
        final Map<String, Object> noId = row("id", null);
        noId.remove("id");
        final Map<String, Object> noTitle = row("title", null);
        noTitle.remove("title");
        for (final Map<String, Object> bad : List.of(noKey, noId, noTitle)) {
            try (InstalledAdminWriter writer =
                    admin(Map.of(AdminProtocol.DEPLOY_KEYS, keys(bad)))) {
                assertThatThrownBy(() -> writer.deployKeys(TOKEN, REPOSITORY))
                        .as("a row of %s", bad.keySet())
                        .isInstanceOf(BuildReaderException.class);
            }
        }
    }

    @Test
    void aDeployKeyIdThatIsNotATextIsMalformedFractionalOrNot() throws IOException {
        final List<Object> ids = new ArrayList<>(List.of(7.5, 7, true, List.of("7")));
        for (final Object id : ids) {
            try (InstalledAdminWriter writer =
                    admin(Map.of(AdminProtocol.DEPLOY_KEYS, keys(row("id", id))))) {
                assertThatThrownBy(() -> writer.deployKeys(TOKEN, REPOSITORY))
                        .as("an id of %s", id)
                        .isInstanceOf(BuildReaderException.class);
            }
        }
    }

    @Test
    void aWellFormedRowIsKeptAsItWasSaid() throws IOException {
        try (InstalledAdminWriter writer =
                admin(Map.of(AdminProtocol.DEPLOY_KEYS, keys(row("title", "t"))))) {
            assertThat(writer.deployKeys(TOKEN, REPOSITORY))
                    .containsExactly(new DeployKey("7", "t", "ssh-ed25519 AAAA", true));
        }
    }

    @Test
    void anAddedKeyAnswerWithoutAnIdIsMalformedNeverTheIdNull() throws IOException {
        try (InstalledAdminWriter writer =
                admin(
                        Map.of(
                                AdminProtocol.ADD_DEPLOY_KEY,
                                List.of(frame(Map.of("added", true)))))) {
            assertThatThrownBy(
                            () ->
                                    writer.addDeployKey(
                                            TOKEN, REPOSITORY, "t", "ssh-ed25519 AAAA", true))
                    .isInstanceOf(BuildReaderException.class);
        }
    }

    @Test
    void anAdaptersRawFailureNamingTheTokenIsToldWithoutItWhateverTheFrame() throws IOException {
        final Map<String, List<Object>> answers =
                Map.of(
                        DirectoryProtocol.REVISION,
                        List.of(
                                Map.of(
                                        "error",
                                        "org.example.Failed",
                                        "parameters",
                                        Map.of("why", "denied for " + SECRET))),
                        DirectoryProtocol.MEMBERSHIP,
                        List.of(
                                Map.of(
                                        "error",
                                        "org.fuin.porelo.Directory2.NoSuchOrganization",
                                        "parameters",
                                        Map.of("said", SECRET))));
        try (InstalledDirectoryReader reader = directory(answers)) {
            assertThatThrownBy(() -> reader.revision(TOKEN, REPOSITORY))
                    .isInstanceOf(BuildReaderException.class)
                    .satisfies(
                            ex ->
                                    assertThat(String.valueOf(ex.getMessage()))
                                            .contains("[token]")
                                            .doesNotContain(SECRET));
            assertThatThrownBy(() -> reader.membership(TOKEN, "o", null))
                    .satisfies(
                            ex ->
                                    assertThat(String.valueOf(ex.getMessage()))
                                            .doesNotContain(SECRET));
        }
    }
}
