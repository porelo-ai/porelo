package org.fuin.porelo.build.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.base.Function;
import org.fuin.porelo.contracts.base.Reading;
import org.fuin.porelo.contracts.base.WireRecord;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.ContractOperation;
import org.fuin.porelo.contracts.http.ContractRoutes;
import org.fuin.porelo.contracts.http.Guard;
import org.fuin.porelo.contracts.http.OperationRoutes;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * An adapter the tests start as an executable that offers one service Porelo does not know, {@code
 * ledger}, through {@link ExtraService}. Its name comes from {@value #NAME}, the credential kinds
 * of its service from {@value #KINDS} (empty for none), its version from {@value #VERSION}.
 *
 * <p>{@code Tally} answers whether it was lent a token; {@code Leak} fails with the lent token in
 * its text, given at the top level or inside {@code access}; {@code Count} answers as a stream:
 * {@code n} from 1 to {@code replies}, waiting {@code pause} milliseconds before each reply after
 * the first; {@code Echo} writes {@code lines} lines to its standard error before it answers, each
 * {@code pad} times {@code x} and {@code times} times {@code text}, the last without its line end
 * when {@code end} is false; {@code Hold} writes {@code <pid> received <tag>} to the file {@code
 * journal}, waits until the file {@code gate} exists (at once when {@code gate} is empty), writes
 * {@code <pid> answered <tag>} and answers its {@code tag}; {@code Flood} answers with more than
 * one message may hold.
 */
public final class FakeLedgerAdapter implements BuildReader {

    /** The environment variable naming the adapter. */
    static final String NAME = "FAKE_LEDGER_NAME";

    /** The environment variable listing the credential kinds, separated by commas. */
    static final String KINDS = "FAKE_LEDGER_KINDS";

    /** The environment variable giving the contract's version. */
    static final String VERSION = "FAKE_LEDGER_VERSION";

    /** The ledger contract at version 1. */
    static final Contract LEDGER =
            new Contract(
                    "ledger",
                    "Ledger",
                    1,
                    0,
                    List.of(
                            new Function(
                                    "tally",
                                    true,
                                    0,
                                    List.of("Tally", "Count", "Echo", "Hold", "Flood")),
                            new Function("leak", false, 0, List.of("Leak"))));

    /** The calls of the ledger contract, as a generated enum names them. */
    enum Operation implements ContractOperation {
        TALLY("Tally", "tally", false),
        LEAK("Leak", "leak", true),
        COUNT("Count", "", true),
        ECHO("Echo", "", false),
        HOLD("Hold", "", true),
        FLOOD("Flood", "", false);

        private final String call;

        private final String function;

        private final boolean streams;

        Operation(final String call, final String function, final boolean streams) {
            this.call = call;
            this.function = function;
            this.streams = streams;
        }

        /** Returns the call of a name. */
        static Operation named(final String call) {
            return valueOf(call.toUpperCase(java.util.Locale.ROOT));
        }

        @Override
        public String contract() {
            return "Ledger";
        }

        @Override
        public String call() {
            return call;
        }

        @Override
        public String function() {
            return function;
        }

        @Override
        public boolean streams() {
            return streams;
        }

        @Override
        public Set<String> members() {
            return Set.of();
        }
    }

    /** A request or an answer of the ledger contract, its members as they stand. */
    record Members(Map<String, Object> members) implements WireRecord {

        static Reading<Members> read(final Object document) {
            final Map<String, Object> members = new LinkedHashMap<>();
            ((Map<?, ?>) document).forEach((name, value) -> members.put((String) name, value));
            return new Reading<>(new Members(members), List.of(), List.of(), List.of());
        }

        @Override
        public Map<String, Object> toDocument() {
            return members;
        }

        private long number(final String name) {
            return ((Number) members.get(name)).longValue();
        }

        private String text(final String name) {
            return String.valueOf(members.get(name));
        }
    }

    /** The service as an adapter's kit would hand it over. */
    static final ExtraService SERVICE =
            new ExtraService() {
                @Override
                public Contract contract() {
                    return LEDGER;
                }

                @Override
                public ContractRoutes routes(final AdapterDescription description) {
                    return OperationRoutes.of(
                            LEDGER,
                            Operation.class,
                            operation -> Allowed.OWNER,
                            Guard.none(),
                            operation ->
                                    OperationRoutes.Binding.of(
                                            Members::read,
                                            (call, answers) ->
                                                    answer(
                                                            operation,
                                                            call.as(Members.class).request(),
                                                            answers)));
                }
            };

    private static void answer(
            final Operation operation,
            final Members asked,
            final Answers<? super WireRecord> answers)
            throws IOException {
        switch (operation) {
            case TALLY ->
                    answers.last(new Members(Map.of("lent", asked.members().get("token") != null)));
            case LEAK -> {
                final Object token =
                        asked.members().get("access") instanceof Map<?, ?> access
                                ? access.get("token")
                                : asked.members().get("token");
                throw new ContractException("Broken", 500, Map.of("detail", "said " + token));
            }
            case COUNT -> {
                final long last = asked.number("replies");
                for (long n = 1; n < last; n++) {
                    answers.more(new Members(Map.of("n", n)));
                    if (!slept(asked.number("pause"))) {
                        return;
                    }
                }
                answers.last(new Members(Map.of("n", last)));
            }
            case ECHO -> {
                final String line =
                        "x".repeat((int) asked.number("pad"))
                                + asked.text("text").repeat((int) asked.number("times"));
                final long lines = asked.number("lines");
                for (long n = 1; n <= lines; n++) {
                    System.err.print(line);
                    if (n < lines || Boolean.TRUE.equals(asked.members().get("end"))) {
                        System.err.println();
                    }
                }
                System.err.flush();
                answers.last(new Members(Map.of()));
            }
            case HOLD -> {
                final String tag = asked.text("tag");
                final String gate = asked.text("gate");
                final Path journal = Path.of(asked.text("journal"));
                journal(journal, "received " + tag);
                final long until = System.nanoTime() + 60_000_000_000L;
                while (!gate.isEmpty()
                        && !Files.exists(Path.of(gate))
                        && System.nanoTime() < until) {
                    if (!slept(20)) {
                        return;
                    }
                }
                journal(journal, "answered " + tag);
                answers.last(new Members(Map.of("tag", tag)));
            }
            case FLOOD ->
                    answers.last(
                            new Members(
                                    Map.of("text", "x".repeat(InstalledService.LARGEST_ANSWER))));
        }
    }

    private static boolean slept(final long millis) {
        try {
            Thread.sleep(millis);
            return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** Writes one line, headed by this process's id, to the end of a journal. */
    private static synchronized void journal(final Path journal, final String line) {
        try {
            Files.writeString(
                    journal,
                    ProcessHandle.current().pid() + " " + line + "\n",
                    StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /**
     * Runs the fake as an adapter executable.
     *
     * @param arguments As every adapter takes them.
     */
    public static void main(final String[] arguments) {
        BuildMain.run(new FakeLedgerAdapter(), arguments, List.of(SERVICE));
    }

    @Override
    public AdapterDescription describe() {
        final String kinds = System.getenv().getOrDefault(KINDS, "token");
        final String version = System.getenv().getOrDefault(VERSION, "1");
        return AdapterDescription.of(
                System.getenv().getOrDefault(NAME, "ledger-one"),
                List.of(),
                new AdapterDescription.Service(
                        "ledger",
                        "Ledger",
                        Integer.parseInt(version),
                        List.of("tally", "leak"),
                        kinds.isEmpty() ? List.of() : List.of(kinds.split(","))));
    }

    @Override
    public String head(final Target target, final String branch) {
        throw new UnsupportedOperationException("no build service");
    }

    @Override
    public Build build(final Target target, final String commit, final Build.Logs logs) {
        throw new UnsupportedOperationException("no build service");
    }
}
