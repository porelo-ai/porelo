package org.fuin.porelo.acceptance.suite;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.wire.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What the step helpers keep from the test machine, which no scenario can show because it passes
 * either way: a token stays out of every argument, file and text, a name from a step that is more
 * than a name is refused before a command is built, and every other value goes in quoted as one
 * word. The input is harmless throughout.
 */
class StepGuardsTest {

    private static final String TOKEN = "github-test-value-never-shown";

    private static final String ORGANIZATION = "example-org";

    private static final String URL = "https://review.stub.invalid/shop/app/pull/42";

    /** A value with a single quote, the one character a single-quoted word must escape. */
    private static final String APOSTROPHE = "it's refused";

    /** The same value as one single-quoted shell word. */
    private static final String QUOTED = "'it'\\''s refused'";

    @ParameterizedTest
    @ValueSource(strings = {"x;echo marker", "a b", "it's"})
    void aNameFromAStepThatIsMoreThanANameIsRefusedBeforeAnyCommandIsBuilt(final String name) {
        assertThat(ScenarioTasks.isName(name)).as("%s as a name", name).isFalse();
        final Map<String, Runnable> builders = new LinkedHashMap<>();
        builders.put("ScenarioTasks.name", () -> ScenarioTasks.name(name));
        builders.put(
                "TaskParts start, task", () -> TaskPartsSteps.startCommand(name, "parted", ""));
        builders.put(
                "TaskParts start, project", () -> TaskPartsSteps.startCommand("author", name, ""));
        builders.put(
                "TaskParts daemon start, task",
                () -> TaskPartsSteps.startRequest(name, "parted", "some-agent", null));
        builders.put(
                "TaskParts daemon start, project",
                () -> TaskPartsSteps.startRequest("author", name, "some-agent", null));
        builders.put(
                "TaskParts push", () -> TaskPartsSteps.pushCommand("porelo-parted_author", name));
        builders.put("TaskParts transport command", () -> TaskPartsSteps.transportCommand(name));
        builders.put("TaskParts transport script", () -> TaskPartsSteps.transportScript(name));
        builders.put(
                "TaskParts hand-in",
                () -> TaskPartsSteps.handInCommand("porelo-sender_reader", name));
        builders.put(
                "AnothersPush start, task",
                () -> AnothersPushSteps.startCommand(name, "shop", "a", List.of(), true));
        builders.put(
                "AnothersPush start, project",
                () -> AnothersPushSteps.startCommand("reader", name, "a", List.of(), true));
        builders.put(
                "AnothersPush start, push",
                () -> AnothersPushSteps.startCommand("reader", "shop", name, List.of(), true));
        builders.put("AnothersPush gate push", () -> AnothersPushSteps.gatePushCommand(name));
        builders.put("AnothersPush clone push", () -> AnothersPushSteps.clonePushCommand(name));
        builders.put(
                "GatePushReview, project", () -> GatePushReview.of("comments", name, "author"));
        builders.put(
                "PullRequestReview run, project",
                () -> PullRequestReviewSteps.runCommand("reviewer", name, List.of(), URL));
        builders.forEach(
                (builder, building) ->
                        assertThat(catchThrowable(building::run))
                                .as("%s built with %s", builder, name)
                                .isInstanceOf(IllegalArgumentException.class)
                                .hasMessageContaining("Not a name"));
    }

    @Test
    void everyOtherValueGoesInQuotedAsOneWord() {
        assertThat(TaskPartsSteps.startCommand("replier", "partless", " --right  " + "it's "))
                .as("each option of a start by hand, one word")
                .endsWith(" --agent stub --detach --clearance deny '--right' 'it'\\''s'");
        assertThat(AnothersPushSteps.toldCommand("porelo-shop_reader", APOSTROPHE, 60))
                .as("the text a task is told, handed in as a variable")
                .contains("-e T=" + QUOTED + " 'porelo-shop_reader'")
                .contains("grep -qF -- \"$T\"");
        assertThat(AnothersPushSteps.startCommand("reader", "shop", "a", List.of(APOSTROPHE), true))
                .as("a right, one word")
                .contains(" --right " + QUOTED + " --place 'push:a'");
        assertThat(PullRequestReviewSteps.runCommand(APOSTROPHE, "reviewed", List.of("reply"), URL))
                .as("a reviewer's task and its rights, each one word")
                .contains("t=" + QUOTED + ";")
                .contains(" --right 'reply' --place '" + URL + "' --prompt review");
        assertThat(ForgejoReviewSteps.certificateCommand("add", APOSTROPHE))
                .as("the CA's operation and receipt, each one word")
                .endsWith(" 'add' " + QUOTED);
    }

    @Test
    void aMissingTokenOrBlankOrganizationFailsNamingItsVariableNeverTheToken() {
        assertThatThrownBy(
                        () ->
                                GitHubScratch.Identity.of(
                                        Map.of("PORELO_GITHUB_TEST_ORG", ORGANIZATION)::get,
                                        "PORELO_GITHUB_TEST_TOKEN",
                                        "PORELO_GITHUB_TEST_ORG"))
                .as("the identity without a token")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("PORELO_GITHUB_TEST_TOKEN");
        assertThatThrownBy(
                        () ->
                                GitHubScratch.Identity.of(
                                        Map.of(
                                                        "PORELO_GITHUB_TEST_TOKEN",
                                                        TOKEN,
                                                        "PORELO_GITHUB_TEST_ORG",
                                                        " ")
                                                ::get,
                                        "PORELO_GITHUB_TEST_TOKEN",
                                        "PORELO_GITHUB_TEST_ORG"))
                .as("the identity with a blank organization")
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("PORELO_GITHUB_TEST_ORG")
                .hasMessageNotContaining(TOKEN);
    }

    @Test
    void theGitHubIdentityAndItsHelperNeverShowTheToken() {
        final GitHubScratch.Identity identity = new GitHubScratch.Identity(TOKEN, ORGANIZATION);

        assertThat(identity.toString()).as("the identity's text").doesNotContain(TOKEN);
        assertThat(new GitHubScratch(identity, Path.of("target", "unused")).toString())
                .as("the helper's text")
                .doesNotContain(TOKEN);
    }

    @Test
    void gitIsGivenTheTokenInItsEnvironmentAndAFailureShowsNeitherItNorItsHeader() {
        final Map<String, String> environment = GitHubScratch.gitEnvironment(TOKEN);
        final List<String> command =
                GitHubScratch.gitCommand(
                        Path.of("target", "checkout"),
                        List.of(
                                "push",
                                "-q",
                                "https://github.com/example-org/scratch.git",
                                "main"));

        assertThat(command)
                .as("git's arguments")
                .noneMatch(one -> one.contains(TOKEN) || one.contains(basic()));
        assertThat(environment)
                .as("git's environment")
                .containsEntry("GIT_CONFIG_KEY_0", "http.https://github.com/.extraHeader")
                .containsEntry("GIT_CONFIG_VALUE_0", "Authorization: Basic " + basic())
                .containsEntry("GIT_TERMINAL_PROMPT", "0")
                .containsEntry("GIT_CONFIG_KEY_1", "credential.helper")
                .containsEntry("GIT_CONFIG_VALUE_1", "");
        assertThat(
                        GitHubScratch.hide(
                                "fatal: header Authorization: Basic " + basic() + " and " + TOKEN,
                                TOKEN))
                .as("the failure shown")
                .doesNotContain(TOKEN)
                .doesNotContain(basic());
    }

    @Test
    void theTaskReachesItsEndpointTokenByTheVariableExpandedInsideItsContainer() {
        final String command = TaskPartsSteps.endpointCommand("porelo-parted_author");

        assertThat(command)
                .as("the command run on the machine")
                .contains("podman exec -i --user agent 'porelo-parted_author' sh -c ")
                .contains("Bearer $PORELO_TOKEN_PORELO_MCP")
                .contains("\"$PORELO_URL_PORELO_MCP\"")
                .contains("--data-binary @-");
    }

    @Test
    void theStubForgesAnswersHoldATokensDigestNeverTheToken() throws Exception {
        final String token = "test-token-value";

        final String answers = ForgeStub.answersWithAccount("", token, "porelo-author");

        final String key =
                "sha256:"
                        + HexFormat.of()
                                .formatHex(
                                        MessageDigest.getInstance("SHA-256")
                                                .digest(token.getBytes(StandardCharsets.UTF_8)));
        assertThat(answers).as("never the token").doesNotContain(token);
        final Map<?, ?> account =
                (Map<?, ?>)
                        ((Map<?, ?>) ((Map<?, ?>) Json.parse(answers)).get("accounts")).get(key);
        assertThat(account.get("porelo/forgeAccountName"))
                .as("the account the token stands for, by its digest")
                .isEqualTo("porelo-author");
    }

    private static String basic() {
        return Base64.getEncoder()
                .encodeToString(("x-access-token:" + TOKEN).getBytes(StandardCharsets.UTF_8));
    }
}
