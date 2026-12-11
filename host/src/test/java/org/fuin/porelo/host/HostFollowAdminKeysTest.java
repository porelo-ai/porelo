package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** A host admin's pinned keys stand beside their own, and root's door closes only behind one. */
class HostFollowAdminKeysTest {
    @TempDir Path directory;
    FollowFixture f;

    @BeforeEach
    void host() throws Exception {
        f = new FollowFixture(directory);
    }

    private static Map<String, Object> backup(String login, int number) {
        final Map<String, Object> admin = FollowFixture.admin(login, number);
        admin.put("backup", true);
        return admin;
    }

    @Test
    void anAdminsPinnedAndBackupKeysStandBesideTheirPersonKey() throws Exception {
        f.answer.put(
                "admins",
                new ArrayList<>(List.of(FollowFixture.admin("alice", 5), backup("alice", 6))));
        f.run();
        final String file = f.read("/etc/ssh/authorized_keys/alice");
        assertThat(file)
                .contains(FollowFixture.key(1))
                .contains(FollowFixture.key(5))
                .contains(FollowFixture.key(6));
        assertThat(file.lines()).hasSize(3);
        assertThat(f.adminsGroup).containsExactly("alice");
    }

    @Test
    void aKeyThatIsBothThePersonsAndThePinnedIsWrittenOnce() throws Exception {
        f.run();
        assertThat(f.read("/etc/ssh/authorized_keys/alice").lines())
                .singleElement()
                .satisfies(line -> assertThat(line).endsWith(FollowFixture.key(1)));
    }

    @Test
    void rootsFileIsEmptiedOnceAGroupMemberWithAKeyIsWritten() throws Exception {
        f.write("/etc/ssh/authorized_keys/root", FollowFixture.key(1) + "\n");
        f.run();
        assertThat(f.adminsGroup).containsExactly("alice");
        assertThat(f.read("/etc/ssh/authorized_keys/alice")).contains(FollowFixture.key(1));
        assertThat(f.read("/etc/ssh/authorized_keys/root")).isEmpty();
    }

    @Test
    void rootKeepsThePinnedKeysWhileNoAdminHasAnAccount() throws Exception {
        final List<Object> persons = new ArrayList<>(List.of(FollowFixture.card("alice", 1)));
        ((Map<String, Object>) persons.getFirst()).put("revoked", true);
        persons.add(FollowFixture.card("bob", 2));
        persons.add(FollowFixture.card("charlie", 3));
        f.answer.put("persons", persons);
        f.write("/etc/ssh/authorized_keys/root", "");
        f.run();
        assertThat(f.adminsGroup).isEmpty();
        assertThat(f.read("/etc/ssh/authorized_keys/root")).isEqualTo(FollowFixture.key(1) + "\n");
    }

    @Test
    void anAdminWithoutALoginShellLeavesRootsDoorOpen() throws Exception {
        f.shells.put("alice", "/usr/sbin/nologin");
        f.write("/etc/ssh/authorized_keys/root", "");
        f.run();
        assertThat(f.adminsGroup).containsExactly("alice");
        assertThat(f.read("/etc/ssh/authorized_keys/root")).isEqualTo(FollowFixture.key(1) + "\n");
    }

    @Test
    void aPassThatCannotFetchGivesRootItsKeysBackOnceNoAdminsKeyIsValid() throws Exception {
        f.run();
        assertThat(f.read("/etc/ssh/authorized_keys/root")).isEmpty();
        // alice's card, and with it every key line of hers, expired; the forge cannot be reached.
        f.now = java.time.Instant.parse("2028-11-03T00:00:00Z");
        f.override =
                argv -> argv.contains("fetch") ? new HostPrograms.Result(69, "unreachable") : null;
        org.assertj.core.api.Assertions.catchThrowable(f::run);
        assertThat(f.read("/etc/ssh/authorized_keys/root")).isEqualTo(FollowFixture.key(1) + "\n");
    }

    @Test
    void anAdminWhoseRightEndedLosesTheGroupAndThePinnedKeyAloneWhileAnotherKeepsBoth()
            throws Exception {
        f.answer.put(
                "admins",
                new ArrayList<>(
                        List.of(FollowFixture.admin("alice", 1), FollowFixture.admin("bob", 8))));
        f.run();
        assertThat(f.adminsGroup).containsExactly("alice", "bob");
        assertThat(f.read("/etc/ssh/authorized_keys/bob")).contains(FollowFixture.key(8));

        f.answer.put("admins", new ArrayList<>(List.of(FollowFixture.admin("alice", 1))));
        f.next("b");
        f.run();
        assertThat(f.adminsGroup).containsExactly("alice");
        assertThat(f.read("/etc/ssh/authorized_keys/bob"))
                .contains(FollowFixture.key(2))
                .doesNotContain(FollowFixture.key(8));
        assertThat(f.read("/etc/ssh/authorized_keys/alice")).contains(FollowFixture.key(1));
        assertThat(f.read("/etc/ssh/authorized_keys/root")).isEmpty();
    }
}
