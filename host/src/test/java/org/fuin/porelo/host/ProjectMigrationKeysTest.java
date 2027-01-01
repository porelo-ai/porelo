package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import org.fuin.porelo.build.api.ForgeAdminRefused;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Guards the permissions and ownership of keys changed with the person's central token. */
class ProjectMigrationKeysTest {
    ProjectFixture host;
    static final String TITLE = "porelo host build-host project alpha";

    @BeforeEach
    void setup() throws Exception {
        host = new ProjectFixture(Files.createTempDirectory(Path.of("target"), "migration-keys-"));
        host.add();
    }

    private ProjectFixture.Answer migrate() {
        return host.runInput(
                "migrate",
                Json.write(
                        Map.of(
                                "address",
                                ProjectFixture.ADDRESS,
                                "token",
                                ProjectFixture.CENTRAL_TOKEN)),
                "alpha");
    }

    private Map<String, Object> key(long id, String title, String key, boolean readOnly) {
        return new LinkedHashMap<>(
                Map.of("id", id, "title", title, "key", key, "read_only", readOnly));
    }

    @Test
    void an_added_key_can_only_read() {
        host.adding =
                readOnly ->
                        assertThat(readOnly).as("a host's deploy key must never write").isTrue();
        final var answer = migrate();
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(host.centralKeys)
                .as("only one read key is installed")
                .singleElement()
                .satisfies(
                        key ->
                                assertThat(key.get("read_only"))
                                        .as("central has read access only")
                                        .isEqualTo(true));
    }

    // Harm: the forge reads central with a user name of another forge, and no migration works.
    @Test
    void the_forge_reads_central_with_the_user_name_of_centrals_adapter() {
        host.centralUser = "another-user";
        final var answer = migrate();
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(host.migratedAs).isEqualTo("another-user");
    }

    @Test
    void only_a_listed_read_key_under_our_title_is_removed() {
        host.centralKeys.add(key(7, TITLE, "stale", true));
        host.centralKeys.add(key(8, "another host", "another", true));
        final var answer = migrate();
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(host.centralKeys)
                .as("another host's key is kept")
                .anyMatch(k -> k.get("id").equals(8L));
        assertThat(host.centralKeys)
                .as("our stale read key is gone")
                .noneMatch(k -> k.get("id").equals(7L));
        assertThat(host.centralCalls)
                .as("only our listed stale key was removed")
                .filteredOn(s -> s.startsWith("remove"))
                .containsExactly("remove acme/code 7");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void a_write_key_under_our_title_is_refused_and_kept(boolean sameKey) {
        host.centralKeys.add(key(7, TITLE, sameKey ? ProjectFixture.KEY : "stale", false));
        final var answer = migrate();
        assertThat(answer.code()).as(answer.err()).isEqualTo(sameKey ? 69 : 65);
        assertThat(host.centralCalls)
                .as("no key is changed after a write key is found")
                .allMatch(s -> s.startsWith("list"));
        assertThat(host.centralKeys).as("the write key remains").hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"another title", "write"})
    void take_off_does_not_remove_an_id_that_no_longer_belongs_to_our_read_key(String change)
            throws Exception {
        host.readKeys();
        if (change.equals("write")) host.centralKeys.getFirst().put("read_only", false);
        else
            Files.writeString(
                    host.manifest(), Files.readString(host.manifest()).replace(TITLE, change));
        final var answer = host.off(ProjectFixture.CENTRAL_TOKEN);
        assertThat(answer.code()).as(answer.err()).isEqualTo(65);
        assertThat(host.centralCalls)
                .as("a recorded id never bypasses the list's ownership guard")
                .allMatch(s -> s.startsWith("list"));
        assertThat(Files.exists(host.keyPath())).as("local recovery key is kept").isTrue();
    }

    @Test
    void take_off_uses_the_recorded_title_after_the_host_name_changes() throws Exception {
        host.readKeys();
        host.write("/etc/porelo-host/forge.conf", "account=forge\nhost=renamed-host\n");
        final var answer = host.off(ProjectFixture.CENTRAL_TOKEN);
        assertThat(answer.code())
                .as("a host rename does not change ownership of its recorded key: " + answer.err())
                .isZero();
        assertThat(host.centralCalls)
                .as("the recorded title authorizes only the listed key")
                .containsExactly("list acme/code", "remove acme/code 1", "list acme/code");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void an_unlisted_id_keeps_recovery_material_and_names_what_is_left(boolean withToken)
            throws Exception {
        host.readKeys();
        host.centralKeys.clear();
        final var entries = (java.util.List<?>) HostJson.parse(Files.readString(host.manifest()));
        final var kept = ProjectFixture.copy((java.util.Map<?, ?>) entries.getFirst());
        kept.put("taken_off", true);
        final var answer = host.off(withToken ? ProjectFixture.CENTRAL_TOKEN : null);
        assertThat(answer.out())
                .as("an unlisted id cannot be reported as plain success")
                .contains("left_at_central", TITLE, ProjectFixture.ADDRESS);
        assertThat(Files.readString(host.keyPath()))
                .as("absence from a list does not prove the private key can be discarded")
                .isEqualTo("fixture private material");
        assertThat(Files.readString(Path.of(host.keyPath() + ".pub")))
                .as("the public recovery key is kept")
                .isEqualTo(ProjectFixture.KEY + "\n");
        assertThat(HostJson.parse(Files.readString(host.manifest())))
                .as("the key remains identifiable for recovery, its repository said to be gone")
                .isEqualTo(java.util.List.of(kept));
        assertThat(host.centralCalls)
                .as("an unlisted id sends no write")
                .containsExactlyElementsOf(
                        withToken ? java.util.List.of("list acme/code") : java.util.List.of());
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1})
    void an_invalid_stale_id_is_never_sent_for_removal(long id) {
        host.centralKeys.add(key(id, TITLE, "stale", true));
        final var answer = migrate();
        assertThat(answer.code()).as("malformed adapter ids fail before any write").isEqualTo(69);
        assertThat(host.centralCalls)
                .as("the complete list is checked before deleting stale keys")
                .containsExactly("list acme/code");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void an_expired_follow_still_settles_an_unknown_write_or_reports_it_unknown(boolean listFails) {
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        final Clock clock =
                new Clock() {
                    @Override
                    public ZoneId getZone() {
                        return ZoneOffset.UTC;
                    }

                    @Override
                    public Clock withZone(ZoneId zone) {
                        return this;
                    }

                    @Override
                    public Instant instant() {
                        return now.get();
                    }
                };
        host.centralSession = api -> api.until(clock, Instant.EPOCH.plusMillis(200));
        host.adding =
                readOnly -> {
                    now.set(Instant.EPOCH.plusSeconds(1));
                    if (listFails)
                        host.centralFailure =
                                new ForgeAdminRefused(ForgeAdminRefused.Reason.UNREACHABLE);
                    try {
                        new CountDownLatch(1).await();
                        throw new AssertionError(
                                "the write is cut off only by the follow deadline");
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    }
                };
        final var answer = migrate();
        if (listFails) {
            assertThat(answer.err())
                    .as("failure to settle preserves the unknown write outcome")
                    .contains("did not say whether the change was made");
        } else {
            assertThat(answer.code())
                    .as("settling has its own budget after follow expires: " + answer.err())
                    .isZero();
        }
        assertThat(host.centralCalls)
                .as("the write is never resent and settlement is attempted once")
                .containsExactly("list acme/code", "add acme/code", "list acme/code");
    }

    @Test
    void take_off_re_lists_and_refuses_a_key_that_still_shows() throws Exception {
        host.readKeys();
        host.holdDeployKey = true;
        final var answer = host.off(ProjectFixture.CENTRAL_TOKEN);
        assertThat(answer.code()).as(answer.err()).isEqualTo(69);
        assertThat(host.centralCalls)
                .as("the delete is followed by a list")
                .containsExactly("list acme/code", "remove acme/code 1", "list acme/code");
        assertThat(Files.exists(host.keyPath()))
                .as("an unconfirmed deletion keeps recovery material")
                .isTrue();
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void an_unknown_add_is_settled_by_one_list_without_resending(boolean applied) {
        host.unknownAdd = true;
        host.applyUnknown = applied;
        final var answer = migrate();
        assertThat(answer.code()).as(answer.err()).isEqualTo(applied ? 0 : 69);
        assertThat(host.centralCalls)
                .as("an unknown write is sent once and read once")
                .containsExactly("list acme/code", "add acme/code", "list acme/code");
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void an_unknown_removal_is_settled_by_one_list_without_resending(boolean applied)
            throws Exception {
        host.readKeys();
        host.unknownRemove = true;
        host.applyUnknown = applied;
        final var answer = host.off(ProjectFixture.CENTRAL_TOKEN);
        assertThat(answer.code()).as(answer.err()).isEqualTo(applied ? 0 : 69);
        assertThat(host.centralCalls)
                .as("an unknown delete is never retried")
                .containsExactly("list acme/code", "remove acme/code 1", "list acme/code");
    }
}
