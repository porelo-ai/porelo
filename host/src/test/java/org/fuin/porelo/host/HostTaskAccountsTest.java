package org.fuin.porelo.host;

import static org.assertj.core.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class HostTaskAccountsTest {
    @TempDir Path directory;
    private HostTaskFixture host;

    @BeforeEach
    void prepare() throws Exception {
        host = new HostTaskFixture(directory);
    }

    private HostReadFixture.Answer start(String certificate) {
        return host.run(certificate, "task", "start", "t1");
    }

    private String cert(
            String signer,
            String key,
            List<String> principals,
            String valid,
            boolean type,
            String id)
            throws Exception {
        return host.certificate(signer, key, principals, valid, type, id);
    }

    @Test
    void aCurrentCertificateIsRecordedPrivatelyAndItsGateTokenAnsweredAlone() throws Exception {
        final String certificate = host.certificate();
        final var answer = start(certificate);
        assertThat(answer.code()).as(answer.err()).isZero();
        assertThat(answer.out()).matches("[0-9a-f]{40}");
        assertThat(host.names("porelo-alice")).containsExactly("porelo-task-alpha_t1");
        final var token = host.tokens.get("porelo-alice").values().iterator().next();
        assertThat(token.secret()).isEqualTo(answer.out());
        assertThat(token.scopes()).isEqualTo("write:repository,read:package");
        final Path record = host.record("t1");
        assertThat((int) Files.getAttribute(record, "unix:mode") & 0777).isEqualTo(0600);
        assertThat((int) Files.getAttribute(record.getParent(), "unix:mode") & 0777)
                .isEqualTo(0700);
        assertThat((int) Files.getAttribute(record.getParent().getParent(), "unix:mode") & 0777)
                .isEqualTo(0700);
        assertThat(
                        (int)
                                        Files.getAttribute(
                                                record.getParent().getParent().getParent(),
                                                "unix:mode")
                                & 0777)
                .isEqualTo(0700);
        assertThat(Files.readString(record))
                .contains(
                        "\"valid_after\":\"2026-10-30T00:00:00Z\"",
                        "\"valid_before\":\"2026-10-31T00:00:00Z\"",
                        "task:alpha:t1")
                .contains(certificate.strip().split(" ")[1]);
        assertThat(HostJson.object(HostJson.parse(Files.readString(record))))
                .containsEntry("fingerprint", host.fingerprint("task"))
                .containsEntry("signed_by", host.fingerprint("alice"))
                .containsEntry("key_id", "porelo task t1 by alice")
                .containsEntry("principals", List.of("task:alpha:t1"));
        host.noSecrets(answer);
    }

    @ParameterizedTest
    @CsvSource({
        "task:default:t1,0",
        "task:alpha:t1,0",
        "task:beta:t1,65",
        "task:host-admin:t1,65",
        "task:t1,65",
        "task:alpha:t1;task:beta:t1,65",
        "task:Alpha:t1,65",
        "task::t1,65",
        "task:alpha:t2,65",
        "task:alpha:t1;alice,65"
    })
    void onlyOnePrincipalOfThisTaskAndAnAdmittedProjectPasses(String principals, int code)
            throws Exception {
        final var answer =
                start(
                        cert(
                                "alice",
                                "task",
                                List.of(principals.split(";")),
                                "20261030000000Z:20261031000000Z",
                                false,
                                "porelo task t1 by alice"));
        assertThat(answer.code()).as(answer.err()).isEqualTo(code);
        assertThat(Files.exists(host.record(principals.split(":")[1], "t1"))).isEqualTo(code == 0);
        assertThat(host.calls.stream().anyMatch(call -> call.getFirst().equals("systemd-run")))
                .isEqualTo(code == 0);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "signer",
                "task",
                "expired",
                "future",
                "forever",
                "host",
                "signature",
                "revoked",
                "absent",
                "plain",
                "long",
                "two",
                "empty"
            })
    void certificatesThatCannotAuthorizeThisTaskProduceNoRecordOrToken(String defect)
            throws Exception {
        String certificate =
                switch (defect) {
                    case "signer" ->
                            cert(
                                    "bob",
                                    "task",
                                    List.of("task:alpha:t1"),
                                    "20261030000000Z:20261031000000Z",
                                    false,
                                    "porelo task t1 by bob");
                    case "task" ->
                            cert(
                                    "alice",
                                    "task",
                                    List.of("task:alpha:t2"),
                                    "20261030000000Z:20261031000000Z",
                                    false,
                                    "porelo task t2 by alice");
                    case "expired" ->
                            cert(
                                    "alice",
                                    "task",
                                    List.of("task:alpha:t1"),
                                    "20261029000000Z:20261030115959Z",
                                    false,
                                    "porelo task t1 by alice");
                    case "future" ->
                            cert(
                                    "alice",
                                    "task",
                                    List.of("task:alpha:t1"),
                                    "20261030120001Z:20261031000000Z",
                                    false,
                                    "porelo task t1 by alice");
                    case "forever" ->
                            cert(
                                    "alice",
                                    "task",
                                    List.of("task:alpha:t1"),
                                    "20261030000000Z:forever",
                                    false,
                                    "porelo task t1 by alice");
                    case "host" ->
                            cert(
                                    "alice",
                                    "task",
                                    List.of("task:alpha:t1"),
                                    "20261030000000Z:20261031000000Z",
                                    true,
                                    "porelo task t1 by alice");
                    case "plain" -> Files.readString(host.keys.resolve("task.pub"));
                    case "long" -> host.certificate().strip() + " " + "x".repeat(16384);
                    case "two" -> host.certificate().repeat(2);
                    case "empty" -> "";
                    default -> host.certificate();
                };
        if (defect.equals("revoked")) host.organization(host.alice, true, false);
        if (defect.equals("absent")) host.organization(host.alice, false, true);
        if (defect.equals("signature")) {
            final String[] words = certificate.split(" ");
            final byte[] blob = java.util.Base64.getDecoder().decode(words[1]);
            blob[blob.length - 5] ^= 1;
            certificate =
                    words[0] + " " + java.util.Base64.getEncoder().encodeToString(blob) + "\n";
            host.judgementCode = 65;
        }
        final var before = host.snapshot();
        final var answer = start(certificate);
        // No certificate at all asks for a start without one, which a host not in test mode
        // refuses as a refusal, not as wrong use.
        final boolean usage = List.of("plain", "long", "two").contains(defect);
        assertThat(answer.code()).as(answer.err()).isEqualTo(usage ? 64 : 65);
        assertThat(answer.out()).isEmpty();
        assertThat(host.record("t1")).doesNotExist();
        assertThat(host.requests).isEmpty();
        assertThat(host.calls).noneMatch(call -> call.contains("generate-access-token"));
        assertThat(host.snapshot()).isEqualTo(before);
    }

    @Test
    void retriesRotateTheTokenAndNeverReplaceTheRecordedCertificate() throws Exception {
        final String certificate = host.certificate();
        final var first = start(certificate);
        final String record = Files.readString(host.record("t1"));
        final var second = start(certificate);
        assertThat(second.code()).as(second.err()).isZero();
        assertThat(first.out()).isNotEqualTo(second.out());
        assertThat(host.names("porelo-alice")).containsExactly("porelo-task-alpha_t1");
        final var refused =
                start(
                        cert(
                                "alice",
                                "other-task",
                                List.of("task:alpha:t1"),
                                "20261030000000Z:20261031000000Z",
                                false,
                                "porelo task t1 by alice"));
        assertThat(refused.code()).isEqualTo(65);
        assertThat(Files.readString(host.record("t1"))).isEqualTo(record);
        assertThat(host.tokens.get("porelo-alice").values())
                .extracting(HostTaskFixture.Token::secret)
                .containsExactly(second.out());
    }

    @Test
    void aTaskKeyCannotBeRecordedForASecondTask() throws Exception {
        assertThat(start(host.certificate()).code()).isZero();
        final String other =
                cert(
                        "alice",
                        "task",
                        List.of("task:alpha:t2"),
                        "20261030000000Z:20261031000000Z",
                        false,
                        "porelo task t2 by alice");
        assertThat(host.run(other, "task", "start", "t2").code()).isEqualTo(65);
        assertThat(host.record("t2")).doesNotExist();
        assertThat(host.names("porelo-alice")).containsExactly("porelo-task-alpha_t1");
    }

    private Path ended(String project, String key) throws Exception {
        return host.record(project, "x")
                .getParent()
                .resolve("ended")
                .resolve(
                        host.fingerprint(key)
                                        .substring("SHA256:".length())
                                        .replace('/', '_')
                                        .replace('+', '-')
                                + ".json");
    }

    private String certificateOf(String key) throws Exception {
        return cert(
                "alice",
                key,
                List.of("task:alpha:t1"),
                "20261030000000Z:20261031000000Z",
                false,
                "porelo task t1 by alice");
    }

    @Test
    void anEndedTasksNameTakesANewCertificateAtOnce() throws Exception {
        final String first = host.fingerprint("task");
        assertThat(start(certificateOf("task")).code()).isZero();
        assertThat(host.run("", "task", "end", "alpha", "t1").code()).isZero();
        final String second = certificateOf("other-task");
        assertThat(start(second).code()).as("the name is free once the task ended").isZero();
        assertThat(host.record("t1")).exists();
        assertThat(ended("alpha", "task")).exists();
        assertThat(host.run("", "task", "show", first).out())
                .as("the ended task's record is shown by its fingerprint")
                .contains("\"ended\":true", first);
        assertThat(host.run("", "task", "show", host.fingerprint("other-task")).out())
                .doesNotContain("\"ended\"");
        assertThat(host.run("", "task", "end", "alpha", "t1").code())
                .as("the live record is the new task's")
                .isZero();
    }

    @Test
    void showPrefersALiveRecordOverAnEndedOneOfTheSameCertificate() throws Exception {
        final String first = host.fingerprint("task");
        assertThat(start(certificateOf("task")).code()).isZero();
        assertThat(host.run("", "task", "end", "alpha", "t1").code()).isZero();
        assertThat(start(certificateOf("task")).code()).as("the same certificate again").isZero();
        assertThat(host.record("t1")).exists();
        assertThat(ended("alpha", "task")).exists();
        assertThat(host.run("", "task", "show", first).out()).doesNotContain("\"ended\"");
    }

    @Test
    void aStagedLeftoverInTheEndedDirectoryFailsNeitherStartNorShow() throws Exception {
        assertThat(start(certificateOf("task")).code()).isZero();
        assertThat(host.run("", "task", "end", "alpha", "t1").code()).isZero();
        Files.writeString(
                ended("alpha", "task").resolveSibling(ProjectFiles.STAGED_PREFIX + "left"),
                "{",
                java.nio.charset.StandardCharsets.UTF_8);
        Files.setPosixFilePermissions(
                ended("alpha", "task").resolveSibling(ProjectFiles.STAGED_PREFIX + "left"),
                java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        assertThat(start(certificateOf("other-task")).code()).isZero();
        assertThat(host.run("", "task", "show", host.fingerprint("task")).code()).isZero();
    }

    @Test
    void aTaskNameStaysTakenWhileTheEarlierTaskIsNotEnded() throws Exception {
        assertThat(start(certificateOf("task")).code()).isZero();
        final var refused = start(certificateOf("other-task"));
        assertThat(refused.code()).isEqualTo(65);
        assertThat(refused.err()).contains("is recorded already, with another certificate");
    }

    @Test
    void anEndedTaskGrantsNoPushAndIsNotRecordedToEndAgain() throws Exception {
        assertThat(start(certificateOf("task")).code()).isZero();
        assertThat(host.run("", "task", "end", "alpha", "t1").code()).isZero();
        assertThat(new HostTasks(host.tree.files()).read()).isEmpty();
        assertThat(new HostTasks(host.tree.files()).readAll()).hasSize(1);
        assertThat(host.run("", "task", "end", "alpha", "t1").code()).isEqualTo(65);
    }

    @Test
    void endingOneTaskLeavesItsRecordAndEveryOtherToken() throws Exception {
        assertThat(start(host.certificate()).code()).isZero();
        host.add("porelo-alice", "porelo-task-alpha_t2");
        host.add("alice", "person");
        assertThat(host.run("", "task", "end", "alpha", "t1"))
                .isEqualTo(new HostReadFixture.Answer(0, "{\"task\":\"t1\",\"ended\":true}\n", ""));
        assertThat(host.names("porelo-alice")).containsExactly("porelo-task-alpha_t2");
        assertThat(host.names("alice")).containsExactly("person");
        assertThat(host.record("t1")).doesNotExist();
        assertThat(ended("alpha", "task")).exists();
        assertThat(host.run("", "task", "end", "alpha", "missing").code()).isEqualTo(65);
        assertThat(host.run("", "task", "end", "beta", "t1").code())
                .as("another project's task of that name is not recorded")
                .isEqualTo(65);
    }

    private String shell(String key, String project) throws Exception {
        return cert(
                "alice",
                key,
                List.of("task:" + project + ":shell"),
                "20261030000000Z:20261031000000Z",
                false,
                "porelo task shell by alice");
    }

    @Test
    void twoProjectsTasksOfOneNameKeepTheirRecordsAndTokensThroughEachOthersStartAndEnd()
            throws Exception {
        host.tree.person("alice", "member=alpha developer\nmember=beta developer\n", "");
        final var a = host.run(shell("task", "alpha"), "task", "start", "shell");
        assertThat(a.code()).as(a.err()).isZero();
        final var b = host.run(shell("other-task", "beta"), "task", "start", "shell");
        assertThat(b.code()).as(b.err()).isZero();
        assertThat(host.names("porelo-alice"))
                .as("b's start dropped no token of a's")
                .containsExactly("porelo-task-alpha_shell", "porelo-task-beta_shell");
        assertThat(host.requests)
                .noneMatch(request -> request.startsWith("DELETE /admin/users/porelo-alice/"));
        assertThat(host.record("alpha", "shell")).exists();
        assertThat(host.record("beta", "shell")).exists();

        assertThat(host.run("", "task", "end", "alpha", "shell"))
                .isEqualTo(
                        new HostReadFixture.Answer(0, "{\"task\":\"shell\",\"ended\":true}\n", ""));
        assertThat(host.names("porelo-alice")).containsExactly("porelo-task-beta_shell");
        assertThat(
                        host.requests.stream()
                                .filter(
                                        request ->
                                                request.startsWith(
                                                        "DELETE /admin/users/porelo-alice/")))
                .as("a's end dropped a's token alone")
                .hasSize(1);
        assertThat(HostJson.object(HostJson.parse(Files.readString(host.record("beta", "shell")))))
                .containsEntry("principals", List.of("task:beta:shell"));
        assertThat(host.record("alpha", "shell")).as("an end moves its record").doesNotExist();
        assertThat(ended("alpha", "task")).as("an end keeps its record").exists();
        assertThat(host.oldRecord("shell")).doesNotExist();
    }

    @Test
    void aTaskRecordedInTheOldLayoutIsStillListedAndEndedByItsOldToken() throws Exception {
        assertThat(start(host.certificate()).code()).isZero();
        Files.move(host.record("t1"), host.oldRecord("t1"));
        Files.delete(host.record("t1").getParent());
        host.tokens.get("porelo-alice").clear();
        host.add("porelo-alice", "porelo-task-t1");
        host.add("porelo-alice", "porelo-task-alpha_t2");

        final var listed = new HostTasks(host.tree.files()).read();
        assertThat(listed)
                .singleElement()
                .satisfies(
                        task -> {
                            assertThat(task.login()).isEqualTo("alice");
                            assertThat(task.project()).isNull();
                            assertThat(task.name()).isEqualTo("t1");
                            assertThat(task.token()).isEqualTo("porelo-task-t1");
                        });
        assertThat(host.run(Map.of(), "", "task", "show", host.fingerprint("task")).code())
                .isZero();

        assertThat(host.run("", "task", "end", "beta", "t1").code())
                .as("the old record is alpha's, not beta's")
                .isEqualTo(65);
        assertThat(host.names("porelo-alice"))
                .containsExactly("porelo-task-alpha_t2", "porelo-task-t1");
        assertThat(host.run("", "task", "end", "alpha", "t1"))
                .isEqualTo(new HostReadFixture.Answer(0, "{\"task\":\"t1\",\"ended\":true}\n", ""));
        assertThat(host.names("porelo-alice")).containsExactly("porelo-task-alpha_t2");
        assertThat(host.oldRecord("t1")).doesNotExist();
        assertThat(ended("alpha", "task")).exists();
    }

    @Test
    void aForgelessHostStillRecordsATaskAndRefusesAPersonToken() throws Exception {
        host.tree.put("/etc/porelo-host/forge.conf", "host=workshop\n");
        assertThat(start(host.certificate())).isEqualTo(new HostReadFixture.Answer(0, "", ""));
        assertThat(host.record("t1")).exists();
        assertThat(host.calls).noneMatch(call -> call.contains("podman"));
        assertThat(host.run("", "forge", "issue-token").code()).isEqualTo(69);
    }

    @ParameterizedTest
    @ValueSource(strings = {"root", "person", "project", "record"})
    void taskLinksNeverRedirectAPublicationOrRead(String part) throws Exception {
        final String certificate = host.certificate();
        assertThat(start(certificate).code()).isZero();
        final Path sentinel = Files.writeString(directory.resolve("sentinel"), "untouched");
        final Path outside = Files.createDirectory(directory.resolve("outside"));
        final Path target =
                switch (part) {
                    case "root" -> host.record("t1").getParent().getParent().getParent();
                    case "person" -> host.record("t1").getParent().getParent();
                    case "project" -> host.record("t1").getParent();
                    default -> host.record("t1");
                };
        Files.move(target, target.resolveSibling(target.getFileName() + ".saved"));
        Files.createSymbolicLink(target, part.equals("record") ? sentinel : outside);
        final int calls = host.calls.size();
        assertThat(start(certificate).code()).isEqualTo(73);
        assertThat(host.run("", "task", "end", "alpha", "t1").code()).isEqualTo(73);
        assertThat(Files.readString(sentinel)).isEqualTo("untouched");
        assertThat(host.calls.subList(calls, host.calls.size()))
                .noneMatch(call -> call.contains("generate-access-token"));
    }

    @Test
    void rotatingTheOrganizationKeyInvalidatesEarlierCertificates() throws Exception {
        final String certificate = host.certificate();
        host.organization(host.bob, false, false);
        final var before = host.snapshot();
        assertThat(start(certificate).code()).isEqualTo(65);
        assertThat(host.snapshot()).isEqualTo(before);
        assertThat(host.requests).isEmpty();
    }

    @Test
    void theIsolatedJudgeIsBoundByTheHostsCertificateDays() throws Exception {
        final String certificate = host.certificate();
        assertThat(start(certificate).code()).isZero();
        host.limits =
                new HostLimits(org.fuin.porelo.wire.LimitFactors.DEFAULT, 30, 1, 10_000_000_000L);
        assertThat(start(certificate).code()).as("a retry is judged again").isZero();
        assertThat(
                        host.calls.stream()
                                .filter(args -> args.getFirst().equals("systemd-run"))
                                .map(args -> args.get(args.indexOf("--most-days") + 1)))
                .as("host.yml's certificate_days, and today's 7 without it")
                .containsExactly("7", "30");
    }

    @Test
    void theIsolatedJudgeGetsOnlyTheCurrentPublicKeyKrlAndCertificateInput() throws Exception {
        final String certificate = host.certificate();
        assertThat(start(certificate).code()).isZero();
        final var call =
                host.calls.stream()
                        .filter(args -> args.getFirst().equals("systemd-run"))
                        .findFirst()
                        .orElseThrow();
        assertThat(call)
                .startsWith(
                        "systemd-run",
                        "--pipe",
                        "--wait",
                        "--quiet",
                        "--collect",
                        "--expand-environment=no")
                .contains(
                        "DynamicUser=yes",
                        "PrivateNetwork=yes",
                        "ProtectHome=yes",
                        "--keys",
                        "/run/credentials/porelo-host-task-check.service/keys",
                        "--krl",
                        "/run/credentials/porelo-host-task-check.service/revoked.krl");
        assertThat(call).doesNotContain(certificate.strip().split(" ")[1]);
        assertThat(host.checkedKeys).isEqualTo(host.alice + "\n");
        assertThat(host.checkedKrl).isEqualTo("fixture KRL");
        assertThat(host.checkedInput)
                .isEqualTo(
                        String.join(" ", java.util.Arrays.copyOf(certificate.strip().split(" "), 2))
                                + "\n");
        assertThat(host.inputBuffers).allSatisfy(bytes -> assertThat(bytes).containsOnly((byte) 0));
        try (var left = Files.list(host.tree.path("/run/porelo-host/sync"))) {
            assertThat(left).isEmpty();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"refused", "fingerprint", "signed_by", "project", "invalid", "array"})
    void noRecordOrTokenFollowsARefusedOrMismatchedJudgement(String response) throws Exception {
        final String certificate = host.certificate();
        switch (response) {
            case "refused" -> {
                host.judgementCode = 65;
                host.judgementError = "porelo: the key id names another login";
            }
            case "invalid" -> host.judgement = "not json";
            case "array" -> host.judgement = "[]";
            default -> {
                final String encoded = certificate.split(" ")[1];
                final Path path =
                        Files.writeString(
                                directory.resolve("inspection.pub"),
                                HostCertificate.KIND + " " + encoded);
                final var result =
                        new HostPrograms(
                                        java.time.Duration.ofSeconds(10),
                                        65536,
                                        org.fuin.porelo.wire.TestPrograms::find)
                                .run(
                                        List.of(
                                                "/usr/bin/env",
                                                "TZ=UTC",
                                                "/usr/bin/ssh-keygen",
                                                "-L",
                                                "-f",
                                                path.toString()));
                final var fields = HostCertificate.read(result.output());
                final var answer =
                        new java.util.HashMap<String, Object>(
                                Map.of(
                                        "fingerprint",
                                        fields.fingerprint(),
                                        "signed_by",
                                        fields.signedBy(),
                                        "project",
                                        "alpha"));
                answer.put(response, "different");
                host.judgement = org.fuin.porelo.contracts.base.Json.write(answer);
            }
        }
        final var refused = start(certificate);
        assertThat(refused.code()).isEqualTo(response.equals("refused") ? 65 : 69);
        if (response.equals("refused"))
            assertThat(refused.err()).contains("the key id names another login");
        assertThat(host.record("t1")).doesNotExist();
        assertThat(host.calls).noneMatch(args -> args.contains("generate-access-token"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"missing", "link", "writable", "unreadable"})
    void anUnavailableOrUnsafeKrlStopsBeforeTheJudge(String defect) throws Exception {
        final Path krl = host.tree.path("/etc/ssh/porelo-revoked.krl");
        switch (defect) {
            case "missing" -> Files.delete(krl);
            case "link" -> {
                Files.move(krl, krl.resolveSibling("other.krl"));
                Files.createSymbolicLink(krl, Path.of("other.krl"));
            }
            case "writable" -> host.tree.overrides.put(krl, Map.of("mode", 0100666));
            default ->
                    Files.setPosixFilePermissions(
                            krl,
                            java.nio.file.attribute.PosixFilePermissions.fromString("-w-------"));
        }
        assertThat(start(host.certificate()).code()).isEqualTo(69);
        assertThat(host.calls).noneMatch(args -> args.getFirst().equals("systemd-run"));
        assertThat(host.record("t1")).doesNotExist();
    }

    @ParameterizedTest
    @ValueSource(strings = {"host-admin", "beta developer", "alphabet developer"})
    void anotherMembershipCannotAuthorizeThisProject(String member) throws Exception {
        host.tree.person("alice", "member=" + member + "\n", "");
        assertThat(start(host.certificate()).code()).isEqualTo(65);
        assertThat(host.calls).noneMatch(args -> args.getFirst().equals("systemd-run"));
    }

    @Test
    void aProjectAdminIsAMemberForTaskAuthorization() throws Exception {
        host.tree.person("alice", "member=alpha project-admin\n", "");
        assertThat(start(host.certificate()).code()).isZero();
        assertThat(host.record("t1")).exists();
    }

    @ParameterizedTest
    @ValueSource(strings = {"porelo", "systemd-run"})
    void missingJudgementProgramsRefuseBeforeInspection(String command) throws Exception {
        host.missing.add(command);
        assertThat(start(host.certificate()).code()).isEqualTo(69);
        assertThat(host.calls).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "task",
                "task start",
                "task start T1",
                "task start ../t1",
                "task start t1 extra",
                "task end",
                "task end t1",
                "task end alpha t1 extra",
                "task end Alpha t1",
                "task end al_pha t1",
                "task end alpha T1",
                "task --drop t1",
                "forge issue-token alice",
                "task sweep now"
            })
    void malformedCallsNeverReachRecordsOrTheForge(String arguments) throws Exception {
        final var before = host.snapshot();
        assertThat(host.run("", arguments.split(" ")).code()).isEqualTo(64);
        assertThat(host.snapshot()).isEqualTo(before);
        assertThat(host.calls).isEmpty();
    }

    @Test
    void rootWithoutASudoPersonCannotStartOrEndATask() {
        assertThat(host.run(Map.of(), "", "task", "start", "t1").code()).isEqualTo(64);
        assertThat(host.run(Map.of(), "", "task", "end", "alpha", "t1").code()).isEqualTo(64);
        assertThat(host.calls).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"AA,64", "AAA,64", "AAAA=,64", "AAAA,0", "AAA=,0", "AA==,0"})
    void certificateInputRequiresExactlyPaddedBase64(String encoded, int code) {
        final String line = HostCertificate.KIND + " " + encoded;
        if (code == 0) {
            assertThat(
                            HostCertificate.line(
                                    line.getBytes(java.nio.charset.StandardCharsets.US_ASCII)))
                    .isEqualTo(line);
        } else {
            assertThatThrownBy(
                            () ->
                                    HostCertificate.line(
                                            line.getBytes(
                                                    java.nio.charset.StandardCharsets.US_ASCII)))
                    .isInstanceOfSatisfying(
                            HostRefusal.class, ex -> assertThat(ex.exitCode()).isEqualTo(64));
        }
    }

    @Test
    void duplicateOrImplicitlyRevokedOrganizationRowsNeverAuthorizeATask() throws Exception {
        final String certificate = host.certificate();
        for (String persons :
                List.of(
                        "[{\"login\":\"alice\",\"ssh\":\"" + host.alice + "\"}]",
                        "[{\"login\":\"alice\",\"ssh\":\""
                                + host.alice
                                + "\",\"revoked\":false},{\"login\":\"alice\",\"ssh\":\""
                                + host.alice
                                + "\",\"revoked\":false}]")) {
            host.tree.put(
                    "/etc/porelo-host/organization/applied.json",
                    "{\"commit\":\""
                            + "a".repeat(40)
                            + "\",\"projects\":[],\"persons\":"
                            + persons
                            + ",\"revoked\":[]}");
            assertThat(start(certificate).code()).isEqualTo(65);
        }
        assertThat(host.calls).isEmpty();
    }
}
