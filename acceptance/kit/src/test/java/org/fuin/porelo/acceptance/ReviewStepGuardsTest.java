package org.fuin.porelo.acceptance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.contracts.base.Json;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/**
 * What the shared review step helpers keep from the test machine: a name from a step that is more
 * than a name is refused before a command is built, every other value goes in quoted as one word,
 * and the stub forge's answers never hold a token. The input is harmless throughout.
 */
class ReviewStepGuardsTest {

    private static final String URL = "https://review.stub.invalid/shop/app/pull/42";

    /** A value with a single quote, the one character a single-quoted word must escape. */
    private static final String APOSTROPHE = "it's refused";

    /** The same value as one single-quoted shell word. */
    private static final String QUOTED = "'it'\\''s refused'";

    @Test
    void aPullRequestOnTheStubForgeSaysItsBranchAndWhoseItIs() {
        final String facts =
                ForgeStub.answersWithPullRequest(
                        "",
                        URL,
                        new ForgeStub.Facts("https://review.stub.invalid/shop/app", "a", "b", "b"),
                        "porelo/first");

        assertThat(facts)
                .contains("\"branch\":\"porelo/first\"")
                .contains("\"sourceOwner\":\"shop\"");
    }

    // Harm: the scenario of a branch with two pull requests has one, and proves nothing.
    @Test
    void twoPullRequestsOfOneBranchAreBothListedTheNewestFirstAndEachOnce() {
        final ForgeStub.Facts facts =
                new ForgeStub.Facts("https://review.stub.invalid/shop/app", "a", "b", "b");
        final String repository = StubReview.repositoryOf(URL);
        String answers = "";
        for (final int number : new int[] {8, 9, 8}) {
            answers =
                    ForgeStub.answersWithPullRequest(
                            answers, repository + "/pull/" + number, facts, "porelo/first");
        }

        final int newest = answers.indexOf("Acceptance change 9");
        assertThat(newest).isPositive();
        assertThat(answers.indexOf("Acceptance change 8")).isGreaterThan(newest);
        assertThat(answers.split("Acceptance change", -1)).as("two rows").hasSize(3);
    }

    // Harm: the scenario that releases one of two comments was given one, or two on one line.
    @Test
    void twoCommentsStandOnTwoLinesWithTheirOwnWordsAndNoSuggestion() {
        final String file = StubReview.comments(URL, "b", "The first.", "The second.");

        assertThat(file).startsWith("submit submitted-comment.sarif.json\n");
        assertThat(file)
                .contains("The first.", "The second.")
                .contains("\"startLine\":27", "\"startLine\":37")
                .doesNotContain("fixes");
    }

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
                () -> TaskPartsSteps.startRequest(name, "parted", "some-agent", null, null, null));
        builders.put(
                "TaskParts daemon start, project",
                () -> TaskPartsSteps.startRequest("author", name, "some-agent", null, null, null));
        builders.put(
                "TaskParts daemon start, landed",
                () ->
                        TaskPartsSteps.startRequest(
                                "author", "parted", "some-agent", null, name, null));
        builders.put(
                "TaskParts push", () -> TaskPartsSteps.pushCommand("porelo-parted_author", name));
        builders.put(
                "TaskParts background start, task",
                () -> TaskPartsSteps.backgroundStartCommand(name, "analysed", "a.md", "go"));
        builders.put(
                "TaskParts background start, project",
                () -> TaskPartsSteps.backgroundStartCommand("analyst", name, "a.md", "go"));
        builders.put("TaskParts result, task", () -> TaskPartsSteps.resultRequest("parted", name));
        builders.put(
                "TaskParts result, project", () -> TaskPartsSteps.resultRequest(name, "author"));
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
                .endsWith(" --agent stub --detach --json --clearance deny '--right' 'it'\\''s'");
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
    void aBackgroundStartHandsItsPromptAndResultInQuotedAndKeepsItsProcessIdForTheCleanup() {
        final String command =
                TaskPartsSteps.backgroundStartCommand(
                        "analyst", "analysed", APOSTROPHE, "Work order:\n" + APOSTROPHE);

        assertThat(command)
                .as("the prompt and the result, each one word")
                .contains("P='Work order:\n" + QUOTED.substring(1) + " setsid nohup sh -c ")
                .contains(" sh 'analyst' 'analysed' " + QUOTED + " > ")
                .contains("> ~/porelo-analysed_analyst.start.log 2>&1 < /dev/null &")
                .endsWith("echo $! > ~/porelo-analysed_analyst.start.pid");
    }

    @Test
    void aResultIsAskedOfTheTaskTakingItsNewestFileAndOnlyItsHandedContentIsRead() {
        assertThat(TaskPartsSteps.resultRequest("analysed", "analyst"))
                .as("the daemon's Result of the task, taking its newest file first")
                .isEqualTo(Map.of("task", "porelo-analysed_analyst", "now", true));
        assertThat(
                        TaskPartsSteps.resultContent(
                                "{\"name\":\"analysis.md\",\"state\":\"handed\","
                                        + "\"bytes\":13,\"content\":\"first result\\n\"}\n"))
                .as("the content of a handed file")
                .isEqualTo("first result\n");
        assertThat(
                        TaskPartsSteps.resultContent(
                                "{\"name\":\"analysis.md\",\"state\":\"missing\",\"bytes\":0}\n"))
                .as("a file not yet taken")
                .isNull();
        assertThat(
                        TaskPartsSteps.resultContent(
                                "{\"error\":\"NoSuchTask\",\"parameters\":{\"task\":\"gone\"}}"))
                .as("an error")
                .isNull();
        assertThat(TaskPartsSteps.resultContent("porelo: the daemon is not running"))
                .as("no reply at all")
                .isNull();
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
}
