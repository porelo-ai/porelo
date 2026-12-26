package org.fuin.porelo.app.base;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.account.PoreloBinary;
import org.fuin.porelo.app.gate.CommentIntake;
import org.fuin.porelo.app.gate.TaskWrites;
import org.fuin.porelo.gate.review.CommentCheck;
import org.fuin.porelo.gate.review.Kept;
import org.fuin.porelo.gate.review.Origin;
import org.fuin.porelo.gate.review.Push;
import org.fuin.porelo.gate.review.ReviewComment;
import org.fuin.porelo.gate.review.ReviewCounts;
import org.fuin.porelo.gate.review.ReviewError;
import org.fuin.porelo.gate.review.ReviewItem;
import org.fuin.porelo.gate.review.ReviewRefusal;
import org.fuin.porelo.gate.review.ReviewRefused;
import org.fuin.porelo.gate.review.ReviewReply;
import org.fuin.porelo.gate.review.ReviewStore;
import org.fuin.porelo.gate.review.ReviewThread;
import org.fuin.porelo.gate.review.ReviewWriter;
import org.fuin.porelo.gate.review.ThreadState;
import org.jspecify.annotations.Nullable;

/** Small stand-ins of the review's interfaces, for the intake and the commands. */
public final class ReviewStandIns {

    static final String FETCH_TOKEN = "PORELO_TEST_FETCH_TOKEN";

    static org.fuin.porelo.gate.GitCredentials git(final String token) {
        return url ->
                new org.fuin.porelo.gate.GitCredentials.Lease() {
                    @Override
                    public java.util.List<String> arguments() {
                        return java.util.List.of(
                                "-c",
                                "credential."
                                        + url.substring(0, url.indexOf('/', url.indexOf("://") + 3))
                                        + ".helper=!'"
                                        + PoreloBinary.path().replace("'", "'\\''")
                                        + "' vault credential --env "
                                        + FETCH_TOKEN
                                        + " --username x-access-token");
                    }

                    @Override
                    public java.util.Map<String, String> environment() {
                        return java.util.Map.of(FETCH_TOKEN, token);
                    }

                    @Override
                    public void close() {}
                };
    }

    /** Public for the tests that use it, which live in another package. */
    public static org.fuin.porelo.gate.review.ReviewNeed need(
            final String id, final String url, final String function) {
        final java.net.URI address = java.net.URI.create(url);
        return org.fuin.porelo.gate.review.ReviewNeed.at(
                new org.fuin.porelo.core.project.ServiceInstance(
                        "stub-forge", NeedCredentials.origin(address), id),
                address,
                function,
                null);
    }

    /**
     * What a stand-in lends for a need: its function and its instance, so a test sees which
     * function of which instance was lent, never one name for every need.
     */
    public static String id(final org.fuin.porelo.gate.review.ReviewNeed need) {
        return id(need.need().function(), need.need().instance().address());
    }

    /** What a stand-in lends for a function at an instance's address. */
    static String id(final String function, final String address) {
        return function + "@" + address;
    }

    private ReviewStandIns() {}

    public static final Push SHOP =
            new Push("uc", "shop", "shop-2", "a".repeat(40), "b".repeat(40), "c".repeat(64));

    static final Push OTHER =
            new Push("uc", "shop", "shop-3", "d".repeat(40), null, "e".repeat(64));

    /** Answers a fixed refusal or none, and records what it was asked. */
    public static final class Check implements CommentCheck {
        public final List<ReviewItem> asked = new ArrayList<>();
        @Nullable ReviewRefusal answer;

        @Override
        public Optional<ReviewRefusal> check(final Push push, final ReviewItem item) {
            asked.add(item);
            return Optional.ofNullable(answer);
        }
    }

    /**
     * Keeps in memory what it is given, with retry ids, and answers a push's threads. It keeps a
     * reply wherever it names, so only the intake's own rule over threads is under test.
     */
    public static final class Store implements ReviewStore {
        public final List<Kept> kept = new ArrayList<>();
        final Map<String, Push> threadPush = new LinkedHashMap<>();
        public final Map<String, ThreadState> states = new LinkedHashMap<>();
        final Map<String, Kept> byId = new LinkedHashMap<>();
        final Map<String, ReviewItem> idItem = new LinkedHashMap<>();
        @Nullable ReviewRefusal refusal;

        @Override
        public Kept keep(
                final Push push,
                final ReviewItem item,
                final Origin origin,
                final @Nullable String id)
                throws ReviewRefused {
            if (refusal != null) {
                throw new ReviewRefused(refusal);
            }
            final String key = push.name() + "/" + id;
            if (id != null && byId.containsKey(key)) {
                final Kept first = byId.get(key);
                if (first.item().equals(item) && first.origin().equals(origin)) {
                    return first;
                }
                throw new ReviewRefused(new ReviewRefusal(ReviewError.ID_REUSED, null));
            }
            final String thread;
            if (item instanceof ReviewReply reply) {
                thread = reply.thread();
            } else {
                thread = UUID.randomUUID().toString();
                threadPush.put(thread, push);
                states.put(thread, ThreadState.OPEN);
            }
            final Kept one = new Kept(UUID.randomUUID().toString(), thread, origin, item);
            kept.add(one);
            if (id != null) {
                byId.put(key, one);
            }
            return one;
        }

        @Override
        public List<ReviewThread> threads(final Push push) {
            final List<ReviewThread> threads = new ArrayList<>();
            threadPush.forEach(
                    (thread, owner) -> {
                        if (owner.equals(push)) {
                            threads.add(thread(thread));
                        }
                    });
            return threads;
        }

        private ReviewThread thread(final String id) {
            return new ReviewThread(
                    id,
                    states.get(id),
                    kept.stream().filter(each -> each.thread().equals(id)).toList());
        }

        @Override
        public Optional<Push> recorded(
                final String project,
                final String repository,
                final String name,
                final String task) {
            Push last = null;
            for (final Push each : threadPush.values()) {
                if (each.project().equals(project)
                        && each.repository().equals(repository)
                        && each.name().equals(name)
                        && each.task().equals(task)) {
                    last = each;
                }
            }
            return Optional.ofNullable(last);
        }

        /** Who set each thread's state, as it was stamped. */
        public final Map<String, Origin> stateBy = new HashMap<>();

        @Override
        public ReviewThread state(
                final Push push, final String thread, final ThreadState state, final Origin by)
                throws ReviewRefused {
            if (!push.equals(threadPush.get(thread))) {
                throw new ReviewRefused(new ReviewRefusal(ReviewError.NO_SUCH_THREAD, null));
            }
            states.put(thread, state);
            stateBy.put(thread, by);
            return thread(thread);
        }

        /** Opens a thread with a comment, as the store keeps one. */
        public String opened(final Push push, final Origin origin, final ReviewComment comment)
                throws ReviewRefused {
            return keep(push, comment, origin, null).thread();
        }
    }

    /** Answers a fixed page or refusal, and records what it was given. */
    public static final class Writer implements ReviewWriter {
        @Nullable Push push;
        @Nullable List<ReviewThread> threads;
        @Nullable String cursor;
        Page page = new Page("{\"version\":\"2.1.0\"}", null);
        @Nullable ReviewRefusal refusal;

        /**
         * Answers every later page with the one given.
         *
         * @param answer The page.
         */
        public void answering(final Page answer) {
            page = answer;
        }

        /** The push the last page was asked for, or {@code null} before any. */
        @Nullable
        public Push push() {
            return push;
        }

        /** The threads the last page was asked with, or {@code null} before any. */
        @Nullable
        public List<ReviewThread> threads() {
            return threads;
        }

        /** The cursor the last page was asked from, or {@code null}. */
        @Nullable
        public String cursor() {
            return cursor;
        }

        @Override
        public Page page(
                final Push push, final List<ReviewThread> threads, final @Nullable String cursor)
                throws ReviewRefused {
            this.push = push;
            this.threads = threads;
            this.cursor = cursor;
            if (refusal != null) {
                throw new ReviewRefused(refusal);
            }
            return page;
        }
    }

    /**
     * Parts over these stand-ins, with the pushes that wait; a task may reply in a push's threads
     * and open none, as one recorded with the default parts.
     */
    public static CommentIntake.Parts parts(
            final Check check, final Store store, final Writer writer) {
        return parts(check, store, writer, (container, push, item) -> item instanceof ReviewReply);
    }

    /** Parts over these stand-ins, with the pushes that wait and what a task may write. */
    static CommentIntake.Parts parts(
            final Check check, final Store store, final Writer writer, final TaskWrites tasks) {
        return new CommentIntake.Parts(
                (project, repository, name) -> {
                    for (final Push push : List.of(SHOP, OTHER)) {
                        if (push.project().equals(project) && push.name().equals(name)) {
                            return push;
                        }
                    }
                    throw new ReviewRefused(new ReviewRefusal(ReviewError.NO_SUCH_PUSH, null));
                },
                check,
                store,
                writer,
                push -> new ReviewCounts.Counts(0, 0, List.of()),
                tasks);
    }
}
