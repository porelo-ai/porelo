package org.fuin.porelo.daemon;

import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;
import org.fuin.porelo.app.model.SubtreeSources;
import org.fuin.porelo.app.project.SubtreePlace;
import org.fuin.porelo.app.project.Subtrees;
import org.fuin.porelo.contracts.daemon.common.NoSuchProject;
import org.fuin.porelo.contracts.daemon.common.NotAllowed;
import org.fuin.porelo.contracts.daemon.common.SourceBuild;
import org.fuin.porelo.contracts.daemon.common.Subtree;
import org.fuin.porelo.contracts.daemon.projects.CheckoutNotClean;
import org.fuin.porelo.contracts.daemon.projects.ForgetSubtreeSourceAnswer;
import org.fuin.porelo.contracts.daemon.projects.ForgetSubtreeSourceRequest;
import org.fuin.porelo.contracts.daemon.projects.KeepSubtreeSourceAnswer;
import org.fuin.porelo.contracts.daemon.projects.KeepSubtreeSourceRequest;
import org.fuin.porelo.contracts.daemon.projects.NoSuchCheckout;
import org.fuin.porelo.contracts.daemon.projects.NoSuchSubtree;
import org.fuin.porelo.contracts.daemon.projects.NotThatSource;
import org.fuin.porelo.contracts.daemon.projects.PullSubtreesAnswer;
import org.fuin.porelo.contracts.daemon.projects.PullSubtreesRequest;
import org.fuin.porelo.contracts.daemon.projects.SubtreesAnswer;
import org.fuin.porelo.contracts.daemon.projects.SubtreesRequest;
import org.fuin.porelo.contracts.http.Answers;
import org.fuin.porelo.contracts.http.ContractException;
import org.jspecify.annotations.Nullable;

/** The project calls about the subtrees of a checkout. */
final class SubtreeMethods {

    /** Makes the subtrees of this machine, anew for each call. */
    private final Supplier<Subtrees> subtrees;

    /**
     * Constructor.
     *
     * @param subtrees Makes the subtrees of this machine, anew for each call.
     */
    SubtreeMethods(final Supplier<Subtrees> subtrees) {
        this.subtrees = subtrees;
    }

    /** One answer, which may be refused. */
    @FunctionalInterface
    private interface Asking<T> {
        T run() throws Subtrees.Refused, IOException;
    }

    /**
     * Answers {@code Subtrees}.
     *
     * @param request What was asked.
     * @return The subtrees.
     */
    SubtreesAnswer list(final SubtreesRequest request) {
        final SubtreePlace place =
                ProjectAsked.place(request.checkout(), request.project(), request.repository());
        final Subtrees.Listed listed = answered(() -> subtrees.get().list(place));
        return SubtreesAnswer.builder()
                .subtrees(listed.subtrees().stream().map(SubtreeMethods::subtree).toList())
                .submodules(listed.submodules())
                .origin(listed.origin())
                .branch(listed.branch())
                .build();
    }

    /**
     * Answers {@code KeepSubtreeSource}.
     *
     * @param request What was asked.
     * @return The subtree as it now reads.
     */
    KeepSubtreeSourceAnswer keep(final KeepSubtreeSourceRequest request) {
        final SubtreePlace place =
                ProjectAsked.place(request.checkout(), request.project(), request.repository());
        return new KeepSubtreeSourceAnswer(
                subtree(
                        answered(
                                () ->
                                        subtrees.get()
                                                .keep(
                                                        place,
                                                        request.directory(),
                                                        request.address(),
                                                        ProjectAsked.filled(request.branch()),
                                                        ProjectAsked.build(request.build())))));
    }

    /**
     * Answers {@code ForgetSubtreeSource}.
     *
     * @param request What was asked.
     * @return Whether anything was kept.
     */
    ForgetSubtreeSourceAnswer forget(final ForgetSubtreeSourceRequest request) {
        final SubtreePlace place =
                ProjectAsked.place(request.checkout(), request.project(), request.repository());
        return new ForgetSubtreeSourceAnswer(
                answered(() -> subtrees.get().forget(place, request.directory())));
    }

    /**
     * Answers {@code PullSubtrees}; the last directory's end is the last answer, and what comes
     * before it goes ahead.
     *
     * @param request What was asked.
     * @param answers Where the changes go.
     * @throws IOException If the caller is gone.
     */
    void pull(final PullSubtreesRequest request, final Answers<? super PullSubtreesAnswer> answers)
            throws IOException {
        final List<String> directories = ProjectAsked.directories(request.directories());
        final SubtreePlace place =
                ProjectAsked.place(request.checkout(), request.project(), request.repository());
        final Ahead ahead = new Ahead(answers);
        final List<Subtrees.Progress> ended =
                answered(() -> subtrees.get().pull(place, directories, ahead::send));
        answers.last(progress(ended.getLast()));
    }

    /**
     * Sends each change once the next one is there, so that the last is left for the last answer.
     */
    private static final class Ahead {

        private final Answers<? super PullSubtreesAnswer> answers;

        private Subtrees.@Nullable Progress waiting;

        private boolean gone;

        Ahead(final Answers<? super PullSubtreesAnswer> answers) {
            this.answers = answers;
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
            if (gone || !answers.streaming()) {
                return;
            }
            try {
                answers.more(progress(progress));
            } catch (final IOException ex) {
                // A client that went away does not stop a pull halfway through the directories.
                gone = true;
            }
        }
    }

    private static PullSubtreesAnswer progress(final Subtrees.Progress progress) {
        return PullSubtreesAnswer.builder()
                .directory(progress.directory())
                .state(progress.state().name().toLowerCase(Locale.ROOT))
                .detail(progress.detail())
                .commit(progress.commit())
                .build();
    }

    private static Subtree subtree(final SubtreeSources.SubtreeRow row) {
        return Subtree.builder()
                .directory(row.directory())
                .address(row.address())
                .addressFrom(row.addressFrom())
                .remote(row.remote())
                .branch(row.branch())
                .split(row.split())
                .squashed(row.squashed())
                .moved(row.moved())
                .movedWhy(row.movedWhy())
                .build(build(row.build()))
                .build();
    }

    private static @Nullable SourceBuild build(final SubtreeSources.@Nullable Build build) {
        return build == null
                ? null
                : SourceBuild.builder()
                        .adapter(build.adapter())
                        .address(build.address())
                        .api(build.api())
                        .credential(build.credential())
                        .logs(build.logs())
                        .build();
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

    private static ContractException refused(final Subtrees.Refused refused) {
        return switch (refused) {
            case Subtrees.NoSuchProject ex -> new NoSuchProject(ex.project());
            case Subtrees.NoSuchCheckout ex -> new NoSuchCheckout(ex.checkout());
            case Subtrees.NoSuchSubtree ex -> new NoSuchSubtree(ex.checkout(), ex.directory());
            case Subtrees.NotThatSource ex ->
                    new NotThatSource(ex.address(), String.valueOf(ex.getMessage()));
            case Subtrees.NotTaken ex -> new NotAllowed(String.valueOf(ex.getMessage()));
            case Subtrees.NotClean ex -> new CheckoutNotClean(ex.checkout(), ex.files());
        };
    }
}
