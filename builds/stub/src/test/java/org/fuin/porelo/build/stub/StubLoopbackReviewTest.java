package org.fuin.porelo.build.stub;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.networknt.schema.InputFormat;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.Catalogs;
import org.fuin.porelo.build.api.ConversationPage;
import org.fuin.porelo.build.api.ForgeAccess;
import org.fuin.porelo.build.api.FoundPullRequest;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.review.ProfileCheck;
import org.fuin.porelo.build.api.review.SarifReading;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * A pull request on this machine's loopback forge, at plain http on {@code 127.0.0.1} with a port,
 * read and answered through the stub's socket as an https one is, and every call bound to the
 * origin of the instance it was lent for.
 */
class StubLoopbackReviewTest {

    private static final String TOKEN = "vault-token-5c2e";

    private static final String ORIGIN = "http://127.0.0.1:3000";

    private static final ForgeAccess LOOPBACK = new ForgeAccess(ORIGIN + "/", TOKEN);

    private static final String REPOSITORY = ORIGIN + "/shop/app";

    private static final String PR = REPOSITORY + "/pulls/42";

    private static final String HEAD = "4e1d2c3b4a5f6e7d8c9b0a1f2e3d4c5b6a7f8e9d";

    private static final String BASE = "9f8e7d6c5b4a39281706f5e4d3c2b1a098765432";

    private static final String THREAD = "1834527690";

    private static final String ANSWERS =
            """
            {"token": "%s",
             "openPullRequests": {"porelo/fix-login": "%s"},
             "reviews": {"%s": {
               "facts": {"repository": "%s", "head": "%s", "base": "%s",
                         "mergeBase": "%s", "state": "open", "approved": false},
               "pages": [%s]}}}
            """;

    private static final String PAGE =
            """
            {"version": "2.1.0", "$schema": "https://json.schemastore.org/sarif-2.1.0.json",
             "properties": {"porelo/profileVersion": "2", "porelo/documentKind": "page"},
             "runs": [{"tool": {"driver": {"name": "Porelo"}},
               "versionControlProvenance": [{"repositoryUri": "%s", "revisionId": "%s"}],
               "columnKind": "unicodeCodePoints",
               "properties": {"porelo/pullRequest": "%s", "porelo/baseRevisionId": "%s",
                              "porelo/completeness": "complete"},
               "results": [{"guid": "%s", "kind": "review", "level": "none",
                 "message": {"text": "Check the expiry first."},
                 "locations": [{"physicalLocation": {"artifactLocation": {"uri": "src/Login.java"},
                                                     "region": {"startLine": 41, "endLine": 43}}}],
                 "properties": {"porelo/anchorKind": "line", "porelo/diffSide": "new",
                                "porelo/threadId": "%s", "porelo/threadState": "open",
                                "porelo/sourceKind": "forge-account",
                                "porelo/forgeAccountId": "583231",
                                "porelo/forgeAccountName": "octocat"}}]}]}
            """;

    private static final JsonSchema PROFILE_2 = profile2();

    @TempDir Path directory;

    @Test
    void factsThePageAndAReplyAreReadAndWrittenAtTheLoopbackForge() throws Exception {
        try (InstalledReviewReader reader = reader(answers(REPOSITORY))) {
            assertThat(reader.pullRequest(LOOPBACK, PR).repository())
                    .as("the facts' repository")
                    .isEqualTo(REPOSITORY);
            assertThat(reader.pullRequestOf(LOOPBACK, REPOSITORY, "porelo/fix-login", null))
                    .as("the open pull request from the branch")
                    .isEqualTo(new FoundPullRequest(PR, 42L));

            final ConversationPage page = reader.comments(LOOPBACK, PR, null);
            final String text = new String(page.document(), StandardCharsets.UTF_8);
            assertThat(PROFILE_2.validate(text, InputFormat.JSON))
                    .as("the page holds to profile 2's schema")
                    .isEmpty();
            ProfileCheck.check(ProfileCheck.Channel.ADAPTER, SarifReading.read(page.document()));

            final byte[] reply = submission(THREAD);
            ProfileCheck.check(ProfileCheck.Channel.TASK, SarifReading.read(reply));
            assertThat(reader.post(LOOPBACK, PR, reply, false))
                    .as("the reply answers its thread")
                    .isEqualTo(THREAD);
        }
    }

    @Test
    void anHttpInstanceAnywhereButTheLoopbackForgeIsRefusedBeforeTheTokenGoesOut()
            throws IOException {
        try (InstalledReviewReader reader = reader(answers(REPOSITORY))) {
            for (final String api :
                    List.of(
                            "http://localhost:3000/",
                            "http://[::1]:3000/",
                            "http://127.0.0.1/",
                            "http://127.0.0.1:03000/",
                            "http://forge.example:3000/",
                            "http://user@127.0.0.1:3000/")) {
                final ForgeAccess access = new ForgeAccess(api, TOKEN);
                assertThatThrownBy(() -> reader.pullRequest(access, PR))
                        .as("facts at %s", api)
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageNotContaining(TOKEN);
                assertThatThrownBy(() -> reader.comments(access, PR, null))
                        .as("a page at %s", api)
                        .isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> reader.post(access, PR, submission(THREAD), false))
                        .as("a post at %s", api)
                        .isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> reader.resolve(access, PR, THREAD))
                        .as("a resolve at %s", api)
                        .isInstanceOf(IllegalArgumentException.class);
            }
            assertThat(Files.exists(directory.resolve(StubReader.POSTS)))
                    .as("nothing was written")
                    .isFalse();
        }
    }

    @Test
    void anApprovalAMergeAClosingOrABranchsPullRequestAtAnUnboundInstanceIsNeverAsked()
            throws IOException {
        try (InstalledReviewReader reader = reader(answers(REPOSITORY))) {
            for (final String api :
                    List.of(
                            "http://localhost:3000/",
                            "http://127.0.0.1/",
                            "ftp://127.0.0.1:3000/")) {
                final ForgeAccess access = new ForgeAccess(api, TOKEN);
                assertThatThrownBy(() -> reader.approve(access, PR, HEAD))
                        .as("an approval at %s", api)
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageNotContaining(TOKEN);
                assertThatThrownBy(() -> reader.merge(access, PR, HEAD))
                        .as("a merge at %s", api)
                        .isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> reader.close(access, PR, null))
                        .as("a closing at %s", api)
                        .isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(
                                () ->
                                        reader.pullRequestOf(
                                                access, REPOSITORY, "porelo/fix-login", null))
                        .as("a branch's pull request at %s", api)
                        .isInstanceOf(IllegalArgumentException.class);
            }
            for (final String upstream :
                    List.of(
                            "http://127.0.0.1:3001/shop/app",
                            "https://127.0.0.1:3000/shop/app",
                            "http://localhost:3000/shop/app",
                            "git@127.0.0.1:shop/app.git")) {
                assertThatThrownBy(
                                () ->
                                        reader.pullRequestOf(
                                                LOOPBACK, upstream, "porelo/fix-login", null))
                        .as("an upstream at %s, before the token goes out", upstream)
                        .isInstanceOf(IllegalArgumentException.class)
                        .hasMessageNotContaining(TOKEN);
            }
            for (final String url :
                    List.of(
                            "http://127.0.0.1:3001/shop/app/pulls/42",
                            "https://127.0.0.1:3000/shop/app/pulls/42")) {
                assertThatThrownBy(() -> reader.approve(LOOPBACK, url, HEAD))
                        .as("an approval of %s", url)
                        .isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> reader.merge(LOOPBACK, url, HEAD))
                        .as("a merge of %s", url)
                        .isInstanceOf(IllegalArgumentException.class);
                assertThatThrownBy(() -> reader.close(LOOPBACK, url, null))
                        .as("a closing of %s", url)
                        .isInstanceOf(IllegalArgumentException.class);
            }
        }
    }

    @Test
    void aPullRequestAtAnotherOriginThanTheLentInstanceIsNeverAsked() throws IOException {
        try (InstalledReviewReader reader = reader(answers(REPOSITORY))) {
            for (final String url :
                    List.of(
                            "http://127.0.0.1:3001/shop/app/pulls/42",
                            "https://127.0.0.1:3000/shop/app/pulls/42",
                            "http://localhost:3000/shop/app/pulls/42")) {
                assertThatThrownBy(() -> reader.pullRequest(LOOPBACK, url))
                        .as(url)
                        .isInstanceOf(IllegalArgumentException.class);
            }
            assertThatThrownBy(
                            () ->
                                    reader.pullRequest(
                                            new ForgeAccess("https://127.0.0.1:3000/", TOKEN), PR))
                    .as("an https instance is never asked for an http pull request")
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    void factsOrAnAddressAnsweredAtAnotherSchemeOrPortAreRefused() throws IOException {
        for (final String repository :
                List.of("http://127.0.0.1:3001/shop/app", "https://127.0.0.1:3000/shop/app")) {
            try (InstalledReviewReader reader = reader(answers(repository))) {
                assertThatThrownBy(() -> reader.pullRequest(LOOPBACK, PR))
                        .as("facts of a repository at %s", repository)
                        .isInstanceOf(BuildReaderException.class)
                        .hasMessageNotContaining(TOKEN);
            }
        }
        for (final String url :
                List.of(
                        "http://127.0.0.1:3001/shop/app/pulls/42",
                        "https://127.0.0.1:3000/shop/app/pulls/42")) {
            try (InstalledReviewReader reader =
                    reader(
                            Files.writeString(
                                    directory.resolve("answers.json"),
                                    Files.readString(answers(REPOSITORY))
                                            .replace(
                                                    "\"porelo/fix-login\": \"" + PR + "\"",
                                                    "\"porelo/fix-login\": \"" + url + "\""),
                                    StandardCharsets.UTF_8))) {
                assertThatThrownBy(
                                () ->
                                        reader.pullRequestOf(
                                                LOOPBACK, REPOSITORY, "porelo/fix-login", null))
                        .as("an open pull request answered at %s", url)
                        .isInstanceOf(BuildReaderException.class);
            }
        }
    }

    private Path answers(final String repository) throws IOException {
        final String page = PAGE.formatted(REPOSITORY, HEAD, PR, BASE, UUID.randomUUID(), THREAD);
        return Files.writeString(
                directory.resolve("answers.json"),
                ANSWERS.formatted(TOKEN, PR, PR, repository, HEAD, BASE, BASE, page),
                StandardCharsets.UTF_8);
    }

    private static byte[] submission(final String replyTo) {
        return ("""
        {"version": "2.1.0", "$schema": "https://json.schemastore.org/sarif-2.1.0.json",
         "properties": {"porelo/profileVersion": "2", "porelo/documentKind": "submission"},
         "runs": [{"tool": {"driver": {"name": "Porelo"}},
           "versionControlProvenance": [{"repositoryUri": "%s", "revisionId": "%s"}],
           "columnKind": "unicodeCodePoints",
           "properties": {"porelo/pullRequest": "%s", "porelo/baseRevisionId": "%s"},
           "results": [{"kind": "review", "level": "none",
           "message": {"text": "Moved the check up."},
           "locations": [{"physicalLocation": {"artifactLocation": {"uri": "src/Login.java"},
                                               "region": {"startLine": 41, "endLine": 43}}}],
           "properties": {"porelo/anchorKind": "line", "porelo/diffSide": "new",
                          "porelo/replyTo": "%s"}}]}]}
        """
                        .formatted(REPOSITORY, HEAD, PR, BASE, replyTo))
                .getBytes(StandardCharsets.UTF_8);
    }

    private static JsonSchema profile2() {
        try (InputStream in =
                StubLoopbackReviewTest.class.getResourceAsStream(
                        "/porelo-contracts/json-schema/review/review-profile-2.schema.json")) {
            return JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012)
                    .getSchema(Objects.requireNonNull(in, "profile 2's schema"));
        } catch (final IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private InstalledReviewReader reader(final Path answers) throws IOException {
        final Path file = directory.resolve(StubReader.FORGE);
        Files.writeString(
                file,
                "#!/bin/sh\n"
                        + StubReader.ANSWERS
                        + "='"
                        + answers
                        + "' exec '"
                        + Path.of(System.getProperty("java.home"), "bin", "java")
                        + "' -Xmx256m -cp '"
                        + System.getProperty("java.class.path")
                        + "' '"
                        + StubReader.class.getName()
                        + "' \"$@\"\n");
        Files.setPosixFilePermissions(file, PosixFilePermissions.fromString("rwx------"));
        return new InstalledReviewReader(
                StubReader.FORGE,
                Catalogs.of(file, StubReader.FORGE),
                directory.resolve("r.sock"),
                address -> () -> {});
    }
}
