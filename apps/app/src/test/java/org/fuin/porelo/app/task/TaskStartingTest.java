package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Test for {@link TaskStarting} over fakes: what refuses a start before anything is made. */
class TaskStartingTest {

    private static final Path FILE = Path.of("project.yml");

    private final Fake parts = new Fake();

    @Test
    void aStartThatNothingRefusesAsksBothChecks() {
        assertThat(new TaskStarting(parts).refusal(FILE, "backend", null, Map.of(), false))
                .isNull();
        assertThat(parts.calls).containsExactly("host backend null", "declared {}");
    }

    @Test
    void aHostNeverMetRefusesFirstAndTheDestinationsAreNotRead() {
        parts.unmet = "forge.example";
        parts.undeclared = "x\nnobody declared it";

        assertThat(new TaskStarting(parts).refusal(FILE, "backend", "ssh://u", Map.of(), false))
                .isEqualTo(new TaskStarting.UnknownHost("forge.example"));
        assertThat(parts.calls).containsExactly("host backend ssh://u");
    }

    @Test
    void aTaskThatReadsEveryRepositoryIsNeverRefusedForAHost() {
        parts.unmet = "forge.example";

        assertThat(new TaskStarting(parts).refusal(FILE, null, null, Map.of(), true)).isNull();
        assertThat(parts.calls).containsExactly("declared {}");
    }

    @Test
    void aDestinationNobodyDeclaredIsNamedApartFromWhatToDo() {
        parts.undeclared = "mail\nthe project names mail, which nobody declared";

        assertThat(
                        new TaskStarting(parts)
                                .refusal(FILE, "backend", null, Map.of("MAIL", "mail"), false))
                .isEqualTo(new TaskStarting.Undeclared("mail"));
    }

    @Test
    void theProjectIsTakenAsTheCallerNamesIt() throws Exception {
        new TaskStarting(parts).take("uc");

        assertThat(parts.calls).containsExactly("take uc");
    }

    /** Answers as each test sets it and records every call in order. */
    private static final class Fake implements TaskStarting.Parts {

        private final List<String> calls = new ArrayList<>();
        private @Nullable String unmet;
        private @Nullable String undeclared;

        @Override
        public void take(final String project) {
            calls.add("take " + project);
        }

        @Override
        public @Nullable String unknownHost(
                final Path projectFile,
                final @Nullable String repository,
                final @Nullable String upstream) {
            calls.add("host " + repository + " " + upstream);
            return unmet;
        }

        @Override
        public @Nullable String undeclared(
                final Path projectFile, final Map<String, String> credentials) {
            calls.add("declared " + credentials);
            return undeclared;
        }
    }
}
