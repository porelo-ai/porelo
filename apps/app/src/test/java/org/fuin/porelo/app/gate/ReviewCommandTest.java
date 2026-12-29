package org.fuin.porelo.app.gate;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.fuin.porelo.app.account.Offer;
import org.fuin.porelo.app.model.RunPlace;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.gate.review.PullRequestRef;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import picocli.CommandLine;

/** What the person reads and answers where several pull requests are open from their branch. */
class ReviewCommandTest {

    private static final String LINES =
            """
            porelo: several pull requests are open from feature/login:
                #57 into main         Keep the login page  https://forge.example/acme/shop/pull/57
                #58 into release/2.1  Keep it there too    https://forge.example/acme/shop/pull/58
            """;

    private static final String REFUSAL =
            "porelo: name the one to review; run 'porelo review <address>'\n";

    private final List<String> asked = new ArrayList<>();

    private final List<String> started = new ArrayList<>();

    private List<OpenPullRequests.Open> open =
            List.of(
                    open(57, "Keep the login page", "main"),
                    open(58, "Keep it there too", "release/2.1"));

    @Test
    void atATerminalTheNumberTypedIsReviewed() {
        final Ran ran = run(answering(" 2 "));

        assertThat(ran.err())
                .isEqualTo(
                        """
                        porelo: several pull requests are open from feature/login:
                            1  #57 into main         Keep the login page  https://forge.example/acme/shop/pull/57
                            2  #58 into release/2.1  Keep it there too    https://forge.example/acme/shop/pull/58
                        """);
        assertThat(asked).containsExactly("Which one? [1-2]");
        assertThat(ran.code()).isZero();
        assertThat(started).containsExactly("https://forge.example/acme/shop/pull/58");
    }

    // Harm: a slip of the keyboard starts a review of a pull request nobody chose.
    @Test
    void anAnswerThatNamesNoneStartsNothing() {
        for (final String answer : List.of("", "0", "3", "57", "x", "99999999999")) {
            final Ran ran = run(answering(answer));

            assertThat(ran.code()).as("'%s'", answer).isEqualTo(64);
            assertThat(ran.err()).as("'%s'", answer).endsWith(REFUSAL);
        }
        assertThat(started).isEmpty();
    }

    @Test
    void withoutATerminalAllAreNamedAndNothingStarts() {
        final Ran ran = run(Offer.Asker.NOBODY);

        assertThat(ran.code()).isEqualTo(64);
        assertThat(ran.err()).isEqualTo(LINES + REFUSAL);
        assertThat(started).isEmpty();
    }

    // Harm: a title written at the forge moves the cursor of the person's terminal.
    @Test
    void whatTheForgeSaysIsEscapedAndWhatItDoesNotSayIsLeftOut() {
        open = List.of(open(57, "Red \u001b[31m", "main"), open(58, "", null));

        final String err = run(Offer.Asker.NOBODY).err();

        assertThat(err).doesNotContain("\u001b").contains("Red \\x1b[31m");
        assertThat(err.lines().filter(line -> line.contains("#58")).findFirst().orElseThrow())
                .doesNotContain("into", "null")
                .endsWith("https://forge.example/acme/shop/pull/58");
    }

    private record Ran(int code, String err) {}

    private Offer.Asker answering(final String answer) {
        return question -> {
            asked.add(question);
            return answer;
        };
    }

    private Ran run(final Offer.Asker asker) {
        final ReviewCommand command =
                new ReviewCommand()
                        .startedBy(
                                new ReviewerStarts() {

                                    @Override
                                    public int run(final Review review) {
                                        started.add(review.pullRequest());
                                        return 0;
                                    }

                                    @Override
                                    public @Nullable Refusal lacking(
                                            final Path checkout,
                                            final boolean online,
                                            final boolean looksUp) {
                                        return null;
                                    }
                                });
        command.use(new Checkout(), asker);
        final StringWriter err = new StringWriter();
        final int code = new CommandLine(command).setErr(new PrintWriter(err)).execute();
        return new Ran(code, err.toString().replace(System.lineSeparator(), "\n"));
    }

    private static OpenPullRequests.Open open(
            final long number, final String title, final @Nullable String target) {
        return new OpenPullRequests.Open(
                PullRequestRef.of(URI.create("https://forge.example/acme/shop/pull/" + number)),
                number,
                title,
                target);
    }

    private final class Checkout implements CheckoutReview.Parts {

        @Override
        public Path top(final Path here) {
            return here;
        }

        @Override
        public String branch(final Path top) {
            return "feature/login";
        }

        @Override
        public List<OpenPullRequests.Open> openFrom(final Path top, final String branch) {
            return open;
        }

        @Override
        public List<TaskTarget.CheckoutTask> tasks(final Path top) {
            return List.of();
        }

        @Override
        public @Nullable RunPlace place(final String container) {
            return null;
        }

        @Override
        public @Nullable SecurityClass securityClass(final String container) {
            return null;
        }

        @Override
        public @Nullable SecurityClass recordedClass(final String container) {
            return null;
        }

        @Override
        public @Nullable String id(final String container) {
            return null;
        }

        @Override
        public boolean taken(final String task) {
            return false;
        }
    }
}
