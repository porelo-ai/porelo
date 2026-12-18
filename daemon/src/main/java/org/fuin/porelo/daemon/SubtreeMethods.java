package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.project.PullSubtreesRequest;
import org.fuin.porelo.app.project.Subtrees;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

/** The project methods about the subtrees of a checkout. */
final class SubtreeMethods {

    private SubtreeMethods() {}

    /** One answer, which may be refused. */
    @FunctionalInterface
    private interface Asking<T> {
        T run() throws Subtrees.Refused, IOException;
    }

    /**
     * Registers the methods.
     *
     * @param server Where.
     * @param subtrees Makes the subtrees of this machine, anew for each call.
     */
    static void register(final VarlinkServer server, final Supplier<Subtrees> subtrees) {
        TypedMethods.register(
                server,
                ProjectRequests.SUBTREES,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(answered(() -> subtrees.get().list(request.place()).asMap())));
        TypedMethods.register(
                server,
                ProjectRequests.KEEP_SUBTREE_SOURCE,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(
                                Map.of(
                                        "subtree",
                                        answered(
                                                () ->
                                                        subtrees.get()
                                                                .keep(
                                                                        request.place(),
                                                                        request.directory(),
                                                                        request.address(),
                                                                        request.branch(),
                                                                        request.build())
                                                                .asMap()))));
        TypedMethods.register(
                server,
                ProjectRequests.FORGET_SUBTREE_SOURCE,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(
                                Map.of(
                                        "forgotten",
                                        answered(
                                                () ->
                                                        subtrees.get()
                                                                .forget(
                                                                        request.place(),
                                                                        request.directory())))));
        TypedMethods.register(
                server,
                ProjectRequests.PULL_SUBTREES,
                Allowed.OWNER,
                (caller, request, replies) -> pull(subtrees.get(), request, replies));
    }

    /** Pulls; the last directory's end is the last reply, and what comes before it goes ahead. */
    private static void pull(
            final Subtrees subtrees,
            final PullSubtreesRequest request,
            final VarlinkServer.Replies replies)
            throws IOException {
        final Ahead ahead = new Ahead(replies);
        final List<Subtrees.Progress> ended =
                answered(() -> subtrees.pull(request.place(), request.directories(), ahead::send));
        replies.last(ended.getLast().asMap());
    }

    /**
     * Sends each change once the next one is there, so that the last is left for the last reply.
     */
    private static final class Ahead {

        private final VarlinkServer.Replies replies;

        private Subtrees.@org.jspecify.annotations.Nullable Progress waiting;

        private boolean gone;

        Ahead(final VarlinkServer.Replies replies) {
            this.replies = replies;
        }

        void send(final Subtrees.Progress progress) {
            final Subtrees.Progress before = waiting;
            waiting = progress.state() == Subtrees.State.PULLING ? null : progress;
            if (before != null) {
                more(before);
            }
            if (waiting == null) {
                more(progress);
            }
        }

        private void more(final Subtrees.Progress progress) {
            if (gone || !replies.streaming()) {
                return;
            }
            try {
                replies.more(progress.asMap());
            } catch (final IOException ex) {
                // A client that went away does not stop a pull halfway through the directories.
                gone = true;
            }
        }
    }

    private static <T> T answered(final Asking<T> asking) {
        try {
            return asking.run();
        } catch (final Subtrees.Refused ex) {
            throw refused(ex);
        } catch (final SubtreeSources.Unusable ex) {
            throw ProjectRefusals.failed(ex);
        } catch (final IOException ex) {
            throw ProjectRefusals.failed("the subtrees could not be pulled", ex);
        }
    }

    private static VarlinkException refused(final Subtrees.Refused refused) {
        return switch (refused) {
            case Subtrees.NoSuchProject ex -> ProjectRefusals.noSuchProject(ex.project());
            case Subtrees.NoSuchCheckout ex ->
                    error("NoSuchCheckout", Map.of("checkout", ex.checkout()));
            case Subtrees.NoSuchSubtree ex ->
                    error(
                            "NoSuchSubtree",
                            Map.of("checkout", ex.checkout(), "directory", ex.directory()));
            case Subtrees.NotThatSource ex ->
                    error(
                            "NotThatSource",
                            Map.of(
                                    "address",
                                    ex.address(),
                                    "detail",
                                    String.valueOf(ex.getMessage())));
            case Subtrees.NotTaken ex -> ProjectRefusals.notAllowed(ex);
            case Subtrees.NotClean ex ->
                    error(
                            "CheckoutNotClean",
                            Map.of("checkout", ex.checkout(), "files", ex.files()));
        };
    }

    private static VarlinkException error(final String name, final Map<String, Object> fields) {
        return new VarlinkException(INTERFACE + "." + name, fields);
    }
}
