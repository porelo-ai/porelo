package org.fuin.porelo.gate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Tests for {@link SignedArrivals}, with commits git signed through certificates. */
class SignedArrivalsTest {

    private static final String PRINCIPAL = "task:demo:fix-1a2b";

    @TempDir Path dir;

    private Path mirror;

    private Path work;

    private String base;

    @BeforeEach
    void repositories() throws Exception {
        keygen("person");
        keygen("task");
        keygen("stranger");
        mirror = dir.resolve("mirror.git");
        work = dir.resolve("work");
        run(dir, "git", "init", "-q", "--bare", mirror.toString());
        run(dir, "git", "init", "-q", "-b", "main", work.toString());
        base = commit("base", null, null);
        run(work, "git", "push", "-q", mirror.toString(), "main:refs/heads/main");
        Files.writeString(
                dir.resolve("allowed"),
                "task:demo:* cert-authority,namespaces=\"git\" "
                        + Files.readString(dir.resolve("person.pub")));
    }

    @Test
    void a_commit_signed_through_its_task_certificate_is_accepted_while_it_holds()
            throws Exception {
        certify("person", PRINCIPAL, "+1d");
        final String signed = commit("work", "task-cert.pub", null);

        assertThat(arrivals(Instant.now()).judge(base, signed)).isNull();
    }

    @Test
    void an_unsigned_commit_a_plain_key_or_another_principal_is_refused_naming_the_commit()
            throws Exception {
        final String unsigned = commit("unsigned", null, null);
        assertThat(arrivals(Instant.now()).judge(base, unsigned))
                .contains(unsigned)
                .contains("not signed");

        final String plain = commit("plain", "task.pub", null);
        assertThat(arrivals(Instant.now()).judge(unsigned, plain)).contains(plain);

        certify("person", "task:demo:another", "+1d");
        final String other = commit("other", "task-cert.pub", null);
        assertThat(arrivals(Instant.now()).judge(plain, other)).contains(other);

        Files.delete(dir.resolve("task-cert.pub"));
        certify("stranger", PRINCIPAL, "+1d");
        final String stranger = commit("stranger", "task-cert.pub", null);
        assertThat(arrivals(Instant.now()).judge(other, stranger)).contains(stranger);
    }

    @Test
    void an_openssh_older_than_nine_one_reads_the_arrival_time_in_utc() throws Exception {
        certify("person", PRINCIPAL, "+1d");
        final String signed = commit("work", "task-cert.pub", null);
        final Path older = Files.createDirectory(dir.resolve("older")).resolve("ssh-keygen");
        Files.writeString(
                older,
                """
                #!/bin/sh
                case "$*" in
                  *verify-time=*[zZ]*) echo 'Invalid "verify-time" option' >&2; exit 255 ;;
                esac
                [ "$TZ" = UTC ] || { echo "not in UTC: $TZ" >&2; exit 254; }
                exec ssh-keygen "$@"
                """);
        assertThat(older.toFile().setExecutable(true)).as("the stand-in can run").isTrue();

        assertThat(
                        new SignedArrivals(
                                        mirror,
                                        PRINCIPAL,
                                        dir.resolve("allowed"),
                                        new GitSubprocess(),
                                        Clock.systemUTC(),
                                        older.toString())
                                .judge(base, signed))
                .as("a time ending in Z is refused before OpenSSH 9.1")
                .isNull();
    }

    @Test
    void a_commit_is_judged_by_its_arrival_not_by_the_date_it_carries() throws Exception {
        certify("person", PRINCIPAL, "-1h:+1h");
        // Dated inside the certificate's hour, arriving after it: refused, naming the expiry.
        final String dated = commit("late", "task-cert.pub", Instant.now().toString());

        assertThat(arrivals(Instant.now()).judge(base, dated)).isNull();
        assertThat(arrivals(Instant.now().plusSeconds(2 * 3600)).judge(base, dated))
                .contains(dated)
                .contains("expired")
                .contains("git commit --amend --no-edit");

        // Dated long before the certificate, arriving while it holds: accepted.
        final String old = commit("old", "task-cert.pub", "2001-01-01T00:00:00Z");
        assertThat(arrivals(Instant.now()).judge(dated, old)).isNull();
    }

    @Test
    void only_commits_new_to_the_mirror_are_judged() throws Exception {
        certify("person", PRINCIPAL, "+1d");
        final String signed = commit("work", "task-cert.pub", null);

        assertThat(arrivals(Instant.now()).judge(SignedArrivals.ZERO, signed))
                .as("the unsigned base is the mirror's own branch, not this push's")
                .isNull();

        final String unsigned = commit("unsigned", null, null);
        final String again = commit("again", "task-cert.pub", null);
        assertThat(arrivals(Instant.now()).judge(signed, again))
                .as("an unsigned commit below a signed tip is still judged")
                .contains(unsigned);
    }

    @Test
    void work_another_task_landed_is_left_out_only_where_the_task_was_started_on_it()
            throws Exception {
        certify("person", "task:demo:blocker", "+1d");
        final String landed = commit("blocker", "task-cert.pub", null);
        run(work, "git", "push", "-q", mirror.toString(), "HEAD:refs/porelo/landed/blocker/main");
        Files.delete(dir.resolve("task-cert.pub"));
        certify("person", PRINCIPAL, "+1d");
        final String own = commit("own", "task-cert.pub", null);

        assertThat(arrivals(Instant.now()).judge(SignedArrivals.ZERO, own))
                .as("a task not started on it brings a commit another task signed")
                .contains(landed);
        assertThat(
                        arrivals(Instant.now())
                                .leavingOut(List.of(landed))
                                .judge(SignedArrivals.ZERO, own))
                .as("its own commit is the only one judged")
                .isNull();
    }

    @Test
    void a_commit_on_top_of_the_base_that_is_not_the_tasks_own_is_refused() throws Exception {
        certify("person", "task:demo:blocker", "+1d");
        final String blocker = commit("blocker", "task-cert.pub", null);
        final String foreign = commit("foreign", "task-cert.pub", null);
        Files.delete(dir.resolve("task-cert.pub"));
        certify("person", PRINCIPAL, "+1d");
        final String own = commit("own", "task-cert.pub", null);

        assertThat(
                        arrivals(Instant.now())
                                .leavingOut(List.of(blocker))
                                .judge(SignedArrivals.ZERO, own))
                .contains(foreign);
    }

    @Test
    void only_a_full_commit_id_is_left_out_never_a_ref_that_may_move() {
        for (final String ref :
                List.of(
                        "refs/porelo/incoming/fix",
                        "refs/porelo/landed/",
                        "refs/porelo/landed/*",
                        "refs/porelo/base/fix",
                        "HEAD",
                        "0123456",
                        "--all")) {
            assertThatThrownBy(() -> arrivals(Instant.now()).leavingOut(List.of(ref)))
                    .as(ref)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    /**
     * Git leaves every signature header of either object format out of what a signature covers, so
     * a signature over a second such header is no signature of the commit git would accept.
     */
    @Test
    void a_commit_is_split_without_any_signature_header_as_git_splits_it() {
        final String raw =
                "tree 4b825dc642cb6eb9a060e54bf8d69288fbee4904\n"
                        + "author A <a@example.org> 1 +0000\n"
                        + "gpgsig-sha256 other\n"
                        + " other, continued\n"
                        + "committer A <a@example.org> 1 +0000\n"
                        + "gpgsig first\n"
                        + " first, continued\n"
                        + "gpgsig second\n"
                        + "mergetag object 1\n"
                        + " gpgsig of the tag\n"
                        + "\n"
                        + "message\n";

        final SignedArrivals.Signed signed =
                SignedArrivals.Signed.of(raw.getBytes(StandardCharsets.UTF_8));

        assertThat(signed).isNotNull();
        assertThat(new String(signed.payload(), StandardCharsets.UTF_8))
                .as("no signature header nor its continuation stays in what was signed")
                .isEqualTo(
                        "tree 4b825dc642cb6eb9a060e54bf8d69288fbee4904\n"
                                + "author A <a@example.org> 1 +0000\n"
                                + "committer A <a@example.org> 1 +0000\n"
                                + "mergetag object 1\n"
                                + " gpgsig of the tag\n"
                                + "\n"
                                + "message\n");
        assertThat(new String(signed.signature(), StandardCharsets.UTF_8))
                .as("the signature is the first header of the repository's format")
                .isEqualTo("first\nfirst, continued\n");
    }

    /**
     * Git leaves out every header whose name starts with {@code gpgsig}, with its continuation
     * lines, so a signature over one is no signature of the commit git would accept.
     */
    @Test
    void a_commit_is_split_without_any_header_starting_with_gpgsig_as_git_splits_it() {
        final String raw =
                "tree 4b825dc642cb6eb9a060e54bf8d69288fbee4904\n"
                        + "author A <a@example.org> 1 +0000\n"
                        + "committer A <a@example.org> 1 +0000\n"
                        + "gpgsig\n"
                        + " alone, continued\n"
                        + "gpgsig-other x\n"
                        + "gpgsig first\n"
                        + "gpgsigfoo y\n"
                        + " foo, continued\n"
                        + "gpgsig\tz\n"
                        + "encoding UTF-8\n"
                        + "\n"
                        + "message\n";

        final SignedArrivals.Signed signed =
                SignedArrivals.Signed.of(raw.getBytes(StandardCharsets.UTF_8));

        assertThat(signed).isNotNull();
        assertThat(new String(signed.payload(), StandardCharsets.UTF_8))
                .as("no header starting with gpgsig nor its continuation stays in what was signed")
                .isEqualTo(
                        "tree 4b825dc642cb6eb9a060e54bf8d69288fbee4904\n"
                                + "author A <a@example.org> 1 +0000\n"
                                + "committer A <a@example.org> 1 +0000\n"
                                + "encoding UTF-8\n"
                                + "\n"
                                + "message\n");
        assertThat(new String(signed.signature(), StandardCharsets.UTF_8))
                .as("only the format's own header is the signature, without another's lines")
                .isEqualTo("first\n");
    }

    private SignedArrivals arrivals(final Instant now) {
        return new SignedArrivals(
                mirror,
                PRINCIPAL,
                dir.resolve("allowed"),
                new GitSubprocess(),
                Clock.fixed(now, ZoneOffset.UTC));
    }

    /** Commits in the work tree and pushes it to the mirror as the task's incoming ref. */
    private String commit(final String message, final String signingKey, final String date)
            throws Exception {
        Files.writeString(work.resolve(message + ".txt"), message);
        run(work, "git", "add", message + ".txt");
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                "git",
                                "-c",
                                "user.name=Task",
                                "-c",
                                "user.email=task@example.org",
                                "-c",
                                "gpg.format=ssh"));
        if (signingKey != null) {
            command.addAll(
                    List.of(
                            "-c",
                            "user.signingkey=" + dir.resolve(signingKey),
                            "commit",
                            "-q",
                            "-S"));
        } else {
            command.addAll(List.of("-c", "commit.gpgsign=false", "commit", "-q"));
        }
        if (date != null) {
            command.add("--date=" + date);
        }
        command.addAll(List.of("-m", message));
        final ProcessBuilder builder = new ProcessBuilder(command).directory(work.toFile());
        if (date != null) {
            builder.environment().put("GIT_COMMITTER_DATE", date);
        }
        assertThat(builder.redirectErrorStream(true).start().waitFor()).as(message).isZero();
        final String head = output(work, "git", "rev-parse", "HEAD");
        run(work, "git", "push", "-q", "-f", mirror.toString(), "HEAD:refs/porelo/incoming/fix");
        return head;
    }

    private void keygen(final String name) throws Exception {
        run(
                dir,
                "ssh-keygen",
                "-q",
                "-t",
                "ed25519",
                "-N",
                "",
                "-C",
                name,
                "-f",
                dir.resolve(name).toString());
    }

    private void certify(final String ca, final String principal, final String validity)
            throws Exception {
        run(
                dir,
                "ssh-keygen",
                "-q",
                "-s",
                dir.resolve(ca).toString(),
                "-I",
                "porelo task fix-1a2b by alice",
                "-n",
                principal,
                "-V",
                validity,
                dir.resolve("task.pub").toString());
    }

    private static void run(final Path in, final String... command) throws Exception {
        final Process process =
                new ProcessBuilder(command)
                        .directory(in.toFile())
                        .redirectErrorStream(true)
                        .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .start();
        assertThat(process.waitFor()).as(String.join(" ", command)).isZero();
    }

    private static String output(final Path in, final String... command) throws Exception {
        final Process process = new ProcessBuilder(command).directory(in.toFile()).start();
        final String out = new String(process.getInputStream().readAllBytes()).strip();
        assertThat(process.waitFor()).isZero();
        return out;
    }
}
