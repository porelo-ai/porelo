package org.fuin.porelo.runtime.container;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * What every {@link TaskSessions} answers for a task's session: written against the interface
 * alone, so each implementation runs it over its own way of holding a session.
 */
public abstract class TaskSessionsContract {

    /** The task Porelo recorded. */
    protected static final String TASK = "porelo-p-real";

    /** A container named like a task that Porelo has no record of. */
    protected static final String UNRECORDED = "porelo-p-fake";

    /**
     * The recorded task's session as the machine holds it.
     *
     * @param state What tmux says about it; {@link SessionState#UNKNOWN} where it cannot be asked.
     * @param marked Whether its window's shell said it returned.
     * @param screen What it keeps, oldest line first, blank lines below them included.
     */
    public record Session(SessionState state, boolean marked, List<String> screen) {}

    /** A session that lives and shows three lines, then a blank screen. */
    protected static final Session LIVE =
            new Session(SessionState.ALIVE, false, List.of("older", "$ make test", "ok", "", ""));

    /**
     * Returns the sessions of a machine whose recorded task holds this session.
     *
     * @param session The session.
     * @return The sessions.
     */
    protected abstract TaskSessions given(Session session);

    /**
     * Returns what the session of the machine given last received, in order: each typed line as it
     * was typed, and {@code Enter} for each press of the key.
     *
     * @return The keys.
     */
    protected abstract List<String> received();

    @Test
    void tellsALiveSessionFromAGoneOneAndFromOneThatCannotBeAsked() {
        assertThat(given(LIVE).state(TASK)).isEqualTo(SessionState.ALIVE);
        assertThat(given(new Session(SessionState.GONE, false, List.of())).state(TASK))
                .isEqualTo(SessionState.GONE);
        assertThat(given(new Session(SessionState.UNKNOWN, false, List.of())).state(TASK))
                .isEqualTo(SessionState.UNKNOWN);
    }

    @Test
    void aSessionHasEndedOnlyWhenItsShellSaidSoAndNoWindowLives() {
        assertThat(given(new Session(SessionState.GONE, true, List.of())).ended(TASK))
                .as("the shell returned and no window lives")
                .isTrue();
        assertThat(given(new Session(SessionState.ALIVE, true, List.of())).ended(TASK))
                .as("a second window keeps it")
                .isFalse();
        assertThat(given(new Session(SessionState.UNKNOWN, true, List.of())).ended(TASK))
                .as("one that cannot be asked is kept")
                .isFalse();
        assertThat(given(new Session(SessionState.GONE, false, List.of())).ended(TASK))
                .as("no marker, no end: a killed session keeps its task")
                .isFalse();
    }

    @Test
    void readsTheLastLinesWithoutTheBlankScreenBelowThem() {
        final Screen screen = given(LIVE).screen(TASK, 2, false);

        assertThat(screen.live()).isTrue();
        assertThat(screen.lines()).containsExactly("$ make test", "ok");
    }

    @Test
    void aTaskWithoutASessionShowsNothingAndSaysSo() {
        final TaskSessions sessions = given(new Session(SessionState.GONE, false, List.of()));

        assertThat(sessions.screen(TASK, 5, false)).isEqualTo(new Screen(List.of(), false));
        assertThat(sessions.shown(TASK)).as("nothing drawn to read").isNull();
    }

    @Test
    void showsTheWholeDrawnWindowOfALiveSession() {
        assertThat(given(LIVE).shown(TASK)).contains("$ make test").contains("ok");
    }

    @Test
    void typesALineThenPressesEnter() {
        assertThat(given(LIVE).type(TASK, "A message waits; read it")).isTrue();

        assertThat(received()).containsExactly("A message waits; read it", "Enter");
    }

    @Test
    void pressesEnterAloneAndTypesNothing() {
        assertThat(given(LIVE).enter(TASK)).isTrue();

        assertThat(received()).containsExactly("Enter");
    }

    @Test
    void aNamePoreloHasNoRecordOfIsActedOnByNothing() {
        final TaskSessions sessions = given(LIVE);

        assertThat(sessions.type(UNRECORDED, "line")).isFalse();
        assertThat(sessions.enter(UNRECORDED)).isFalse();
        assertThat(sessions.screen(UNRECORDED, 5, false).live()).isFalse();
        assertThat(sessions.shown(UNRECORDED)).isNull();
        assertThat(sessions.state(UNRECORDED)).isEqualTo(SessionState.UNKNOWN);
        assertThat(sessions.ended(UNRECORDED)).isFalse();
        assertThat(received()).as("nothing reached a session").isEmpty();
    }

    @Test
    void anOpenedSessionRunsOnTheCallersTerminalAndAnswersItsExitCode() {
        final List<List<String>> ran = new ArrayList<>();
        final Terminal terminal = given(LIVE).open(TASK, null, List.of());

        assertThat(
                        terminal.run(
                                arguments -> {
                                    ran.add(arguments);
                                    return 7;
                                }))
                .isEqualTo(7);
        assertThat(ran).as("run once, on the caller's terminal").hasSize(1);
        assertThat(ran.getFirst()).isNotEmpty();
    }

    @Test
    void everyAttachRunsOnTheCallersTerminalAndAnswersItsExitCode() {
        final TaskSessions sessions = given(LIVE);

        for (final Terminal terminal :
                List.of(
                        sessions.attach(TASK, "/bin/bash", "an-agent", "p/t", List.of()),
                        sessions.attach(TASK, List.of("/bin/bash"), List.of()))) {
            final List<List<String>> ran = new ArrayList<>();
            assertThat(
                            terminal.run(
                                    arguments -> {
                                        ran.add(arguments);
                                        return 3;
                                    }))
                    .isEqualTo(3);
            assertThat(ran).hasSize(1);
        }
        assertThat(received()).as("an attach types nothing into the session").isEmpty();
    }

    @Test
    void theVariablesAnAttachIsGivenReachIt() {
        final List<List<String>> ran = new ArrayList<>();
        given(LIVE)
                .open(TASK, null, List.of("PORELO_MARKER=one"))
                .run(
                        arguments -> {
                            ran.add(arguments);
                            return 0;
                        });

        assertThat(ran.getFirst()).anyMatch(argument -> argument.contains("PORELO_MARKER=one"));
    }
}
