package org.fuin.porelo.core.process;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemoryLayout;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.Arrays;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

/**
 * Tests for {@link OutputWatch} on real descriptors: a pipe, and a socket pair, which is what an
 * ssh server may give a command as its standard output.
 */
class OutputWatchTest {

    private static final int AF_UNIX = 1;

    private static final int SOCK_STREAM = 1;

    private static final int SHUT_WR = 1;

    /** Harm: a relay whose client is gone is never told so. */
    @Test
    void aPipeIsUnreadOnceItsReaderIsGone() throws Throwable {
        final int[] pipe = two("pipe");
        assertThat(OutputWatch.unread(pipe[1], 100)).as("still read").isFalse();

        call("close", pipe[0]);

        assertThat(OutputWatch.unread(pipe[1], 100)).as("its reader is gone").isTrue();
        call("close", pipe[1]);
    }

    /** Harm: over ssh, a client that only ended its request is taken for one that is gone. */
    @Test
    void aSocketIsUnreadOnceItsOtherEndIsGoneAndNotWhenThatOnlyStoppedSending() throws Throwable {
        final int[] pair = two("socketpair", AF_UNIX, SOCK_STREAM, 0);
        assertThat(OutputWatch.unread(pair[1], 100)).as("still read").isFalse();
        call("shutdown", pair[0], SHUT_WR);
        assertThat(OutputWatch.unread(pair[1], 100)).as("sends no more, still reads").isFalse();

        call("close", pair[0]);

        assertThat(OutputWatch.unread(pair[1], 100)).as("the other end is gone").isTrue();
        call("close", pair[1]);
    }

    /** Harm: a relay ends, or asks without pause, because its output cannot be asked. */
    @Test
    void aDescriptorThatIsNotOpenIsRefused() {
        assertThatThrownBy(() -> OutputWatch.unread(1_000_000, 100))
                .isInstanceOf(IOException.class)
                .hasMessage("poll does not know the descriptor");
    }

    /** Harm: where the output cannot be asked, a relay ends at once, or nobody is told why. */
    @Test
    @Timeout(value = 20, unit = TimeUnit.SECONDS)
    void aWatchThatCannotAskSaysWhyAndDoesNotCallTheReaderGone() throws Exception {
        final CompletableFuture<String> told = new CompletableFuture<>();

        try (OutputWatch watch =
                OutputWatch.start(1_000_000, () -> told.complete("gone"), told::complete)) {
            assertThat(told.get(10, TimeUnit.SECONDS))
                    .as("told by %s", watch)
                    .isEqualTo("poll does not know the descriptor");
        }
    }

    /** Calls a function of the C library that puts two descriptors where its last argument says. */
    private static int[] two(final String function, final Object... numbers) throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            final MemorySegment both = arena.allocate(8, 4);
            final Object[] all = Arrays.copyOf(numbers, numbers.length + 1);
            all[numbers.length] = both;
            call(function, all);
            return both.toArray(ValueLayout.JAVA_INT);
        }
    }

    /** Calls a function of the C library that answers with zero when it worked. */
    private static void call(final String function, final Object... arguments) throws Throwable {
        final MemoryLayout[] kinds = new MemoryLayout[arguments.length];
        for (int at = 0; at < kinds.length; at++) {
            kinds[at] =
                    arguments[at] instanceof Integer ? ValueLayout.JAVA_INT : ValueLayout.ADDRESS;
        }
        final Linker linker = Linker.nativeLinker();
        final Object result =
                linker.downcallHandle(
                                linker.defaultLookup().find(function).orElseThrow(),
                                FunctionDescriptor.of(ValueLayout.JAVA_INT, kinds))
                        .invokeWithArguments(arguments);
        assertThat(result).as(function).isEqualTo(0);
    }
}
