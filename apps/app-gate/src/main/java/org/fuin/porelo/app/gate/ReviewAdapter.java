package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.function.Function;
import org.fuin.porelo.app.account.HostForgeReviewLending;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.build.api.BuildReaderException;
import org.fuin.porelo.build.api.ForgeReviewRefused;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.build.api.InstalledReviewReader;
import org.fuin.porelo.build.api.LendingRefused;
import org.fuin.porelo.core.process.AdapterCalls;
import org.fuin.porelo.gate.review.ForgeCredential;
import org.fuin.porelo.gate.review.PlaceUnreadable;
import org.fuin.porelo.wire.Directories;
import org.fuin.porelo.wire.adapter.AdapterDirectory;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * An installed forge adapter asked about a repository's pull requests: started once, asked as often
 * as its user needs, and gone with its socket when closed.
 */
final class ReviewAdapter implements AutoCloseable {

    private static final String OWNER_ONLY = "rwx------";

    private final String name;

    private final Path directory;

    private final InstalledReviewReader reader;

    private ReviewAdapter(
            final String name, final Path directory, final InstalledReviewReader reader) {
        this.name = name;
        this.directory = directory;
        this.reader = reader;
    }

    /**
     * Opens an adapter; it starts with its first call.
     *
     * @param context The machine.
     * @param name The adapter's name, as the forge's entry names it.
     * @return It.
     * @throws PlaceUnreadable When it is not installed or has no place for its socket.
     */
    static ReviewAdapter open(final PoreloContext context, final String name)
            throws PlaceUnreadable {
        try {
            InstalledBuildReader.find(name, context.paths().adapterRoots());
        } catch (BuildReaderException ex) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.FORGE_ADAPTER_MISSING,
                    "the forge adapter " + name + " is not installed");
        }
        final Path directory = directory(context);
        return new ReviewAdapter(
                name,
                directory,
                new InstalledReviewReader(
                        name,
                        new AdapterDirectory(context.paths().adapterRoots()),
                        directory.resolve("review.sock"),
                        context.limits(),
                        AdapterCalls.to(name),
                        HostForgeReviewLending.forReview(context)));
    }

    /**
     * Asks the adapter one question.
     *
     * @param credential The credential lent for it, named where the forge refuses it.
     * @param unsaid What the forge did not say when it refuses, such as "which pull request is open
     *     from fix".
     * @param question The call.
     * @param <T> What it answers.
     * @return The answer.
     * @throws PlaceUnreadable When the adapter or the forge does not answer; its cause is the
     *     forge's own refusal, or for a failed adapter a {@link BuildReaderException} that says
     *     whether an answer came, without the adapter's text.
     */
    <T> T ask(
            final ForgeCredential credential,
            final String unsaid,
            final Function<InstalledReviewReader, T> question)
            throws PlaceUnreadable {
        try {
            return question.apply(reader);
        } catch (LendingRefused ex) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.UNREACHABLE, String.valueOf(ex.getMessage()));
        } catch (ForgeReviewRefused ex) {
            final PlaceUnreadable refused =
                    ex.reason() == ForgeReviewRefused.Reason.CREDENTIAL_REFUSED
                            ? new PlaceUnreadable(
                                    PlaceUnreadable.Reason.MISSING_FORGE_TOKEN,
                                    "the forge refused the token '" + credential.entry() + "'")
                            : new PlaceUnreadable(
                                    PlaceUnreadable.Reason.UNREACHABLE,
                                    "the forge did not say "
                                            + unsaid
                                            + " ("
                                            + ex.reason().wire()
                                            + ")");
            refused.initCause(ex);
            throw refused;
        } catch (FunctionNotSupported ex) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.UNREACHABLE,
                    "the forge adapter " + name + " cannot say " + unsaid);
        } catch (BuildReaderException ex) {
            // Not its message: an adapter's text may hold what it was lent.
            final String failed = "the forge adapter " + name + " failed to answer";
            final PlaceUnreadable refused =
                    new PlaceUnreadable(PlaceUnreadable.Reason.UNREACHABLE, failed);
            refused.initCause(new BuildReaderException(failed, ex.unanswered()));
            throw refused;
        }
    }

    @Override
    public void close() {
        try {
            reader.close();
        } finally {
            remove(directory);
        }
    }

    /** An owner-only directory of its own for one adapter's socket. */
    private static Path directory(final PoreloContext context) throws PlaceUnreadable {
        try {
            final Path root = context.paths().tasks().buildQueries();
            Directories.create(
                    root,
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString(OWNER_ONLY)));
            return Files.createTempDirectory(
                    root,
                    "review-",
                    PosixFilePermissions.asFileAttribute(
                            PosixFilePermissions.fromString(OWNER_ONLY)));
        } catch (IOException ex) {
            throw new PlaceUnreadable(
                    PlaceUnreadable.Reason.UNREACHABLE,
                    "no place for the forge adapter's socket: " + ex.getMessage());
        }
    }

    private static void remove(final Path directory) {
        try (var left = Files.list(directory)) {
            for (final Path each : (Iterable<Path>) left::iterator) {
                Files.deleteIfExists(each);
            }
            Files.deleteIfExists(directory);
        } catch (IOException ex) {
            // Left for the next query's directory beside it; it holds no secret.
        }
    }
}
