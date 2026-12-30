package org.fuin.porelo.app.model;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;
import org.fuin.porelo.app.account.DefaultNames;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.LocalGit;
import org.fuin.porelo.app.account.RepositoryAddress;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.process.CommandRunner;
import org.fuin.porelo.core.project.BranchScheme;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.core.project.file.ProjectReader;
import org.fuin.porelo.core.project.file.RepositorySettings;
import org.jspecify.annotations.Nullable;

/**
 * The one address and entry an online task of {@code default} works on, settled before anything is
 * made.
 *
 * <p>Its work passes on to the central forge as it is pushed: the {@code central} its checkout's
 * own files name, else the checkout's {@code origin}. It works on an entry of its own, whose mirror
 * is fetched from that address, so a guarded task of the same checkout stands beside it and neither
 * reads the other's target.
 *
 * <p>What is made of it reads {@code default} as online through a context of its own; the project's
 * file stays guarded, and every other reader asks the class the task's start recorded.
 */
public final class OnlineStart {

    /** Why a start cannot be online, or names a class where none is chosen. */
    public static final class Refused extends ProjectException {

        private static final long serialVersionUID = 1L;

        /**
         * Constructor.
         *
         * @param message What to tell the person.
         */
        public Refused(final String message) {
            super(message);
        }
    }

    /**
     * An online start's machine and repository, once its entry is there.
     *
     * @param context The machine, reading {@code default} as this one task runs it.
     * @param repository The entry's name.
     */
    public record Made(PoreloContext context, String repository) {}

    private static final String CLASS = "security_class";

    private static final String CENTRAL = "central";

    private static final String HEADS = "refs/heads/";

    private final PoreloContext context;

    private final DefaultProject.Entry entry;

    private final boolean there;

    private OnlineStart(
            final PoreloContext context, final DefaultProject.Entry entry, final boolean there) {
        this.context = context;
        this.entry = entry;
        this.there = there;
    }

    /**
     * Refuses an online start in a project whose file says its class, before the project is taken.
     *
     * @param project The project's name.
     * @throws Refused For every project but {@code default}.
     */
    public static void refuseProject(final String project) {
        if (!DefaultProject.is(project)) {
            throw new Refused(
                    "'"
                            + project
                            + "' says its class in its project file; a start chooses online in '"
                            + DefaultProject.NAME
                            + "' alone");
        }
    }

    /**
     * Settles an online start on a repository of {@code default}.
     *
     * @param context The machine.
     * @param project The project's name.
     * @param repository The repository's name there.
     * @return It; nothing is made.
     * @throws ProjectException When the start cannot be online, or an address or file does not
     *     read.
     */
    public static OnlineStart of(
            final PoreloContext context, final String project, final @Nullable String repository) {
        refuseProject(project);
        final DefaultProject defaults = new DefaultProject(context);
        if (repository == null || repository.isBlank()) {
            throw new Refused("an online start names the repository its work is for");
        }
        defaults.refuseUnclear(repository);
        final DefaultProject.Entry named =
                defaults.usableEntries().stream()
                        .filter(each -> each.name().equals(repository))
                        .findFirst()
                        .orElseThrow(
                                () ->
                                        new ProjectException(
                                                "'"
                                                        + DefaultProject.NAME
                                                        + "' has no repository '"
                                                        + repository
                                                        + "'"));
        if (named.checkout().isEmpty()) {
            RepositoryOwnSettings.refuseClass(context, named);
            return settled(context, named, true);
        }
        return ofCheckout(context, Path.of(named.checkout()));
    }

    /**
     * Settles an online start where a person stands.
     *
     * @param context The machine.
     * @param directory A directory.
     * @return It; nothing is made.
     * @throws ProjectException When the directory is in no checkout, or as {@link #ofCheckout}.
     */
    public static OnlineStart here(final PoreloContext context, final Path directory) {
        final Path top = LocalGit.topLevel(context.runner(), directory);
        if (top == null) {
            throw new Refused(
                    directory.toAbsolutePath()
                            + " is in no git checkout; start in one, or name a repository of '"
                            + DefaultProject.NAME
                            + "' with -p and --repository");
        }
        return ofCheckout(context, top);
    }

    /**
     * Settles an online start in a checkout.
     *
     * @param context The machine.
     * @param checkout The checkout's top directory.
     * @return It; nothing is made.
     * @throws ProjectException When the start cannot be online, or an address or file does not
     *     read.
     */
    public static OnlineStart ofCheckout(final PoreloContext context, final Path checkout) {
        WorkOrigin.refuseWithoutCommit(context, checkout);
        RepositoryOwnSettings.refuseClass(checkout);
        final String address = central(context.runner(), checkout);
        if (address.isEmpty()) {
            throw new Refused(
                    checkout
                            + " has no origin and its porelo.yml names no central, so an online"
                            + " task has nowhere to pass its work on to; add one, or start it"
                            + " guarded, without online");
        }
        if (RepositoryAddress.same(address, checkout.toString())) {
            throw new Refused(
                    "the central address of "
                            + checkout
                            + " is the checkout itself; an online task passes its work on to a"
                            + " forge");
        }
        final DefaultProject defaults = new DefaultProject(context);
        final String path = checkout.toString();
        final DefaultProject.Entry kept = defaults.online(address, path);
        if (kept != null) {
            return settled(context, kept, true);
        }
        return settled(
                context,
                new DefaultProject.Entry(
                        DefaultNames.unused(
                                RepositoryAddress.nameOf(path),
                                defaults.entries().stream()
                                        .map(DefaultProject.Entry::name)
                                        .toList()),
                        address,
                        path,
                        address),
                false);
    }

    private static OnlineStart settled(
            final PoreloContext context, final DefaultProject.Entry entry, final boolean there) {
        final OnlineStart start = new OnlineStart(context, entry, there);
        final String offHost =
                start.asked(
                        (viewed, name) ->
                                new HostForgeAddress(viewed)
                                        .refusal(
                                                viewed.projectReader()
                                                        .read(new DefaultProject(viewed).file()),
                                                name,
                                                null));
        if (offHost != null) {
            throw new Refused(offHost);
        }
        return start;
    }

    /**
     * Returns the central address of a checkout: the {@code central} its own files name, the
     * person's {@code .porelo.yml} before the repository's {@code porelo.yml}, else its {@code
     * origin}, without a credential either way.
     *
     * @param runner Runs git.
     * @param checkout The checkout's top directory.
     * @return The address, or "" when it has neither.
     * @throws ProjectException When a file or an address does not read: another one is never taken
     *     instead.
     */
    public static String central(final CommandRunner runner, final Path checkout) {
        for (final Path file : RepositoryOwnSettings.checkoutFiles(checkout)) {
            final String named =
                    RepositorySettings.projectValue(RepositoryOwnSettings.layer(file), CENTRAL);
            if (named == null) {
                continue;
            }
            if (named.isEmpty()) {
                throw new Refused(
                        file + " names an empty central; write an address or take it out");
            }
            return plain(named, file + "'s central");
        }
        final String origin = LocalGit.plain(LocalGit.origin(runner, checkout));
        return origin.isEmpty() ? "" : plain(origin, "origin of " + checkout);
    }

    private static String plain(final String address, final String named) {
        final String plain = RepositoryAddress.withoutCredential(address);
        try {
            Repository.refuseAsOption(plain, CENTRAL);
        } catch (final ProjectException ex) {
            throw new Refused(named + " is no address: " + ex.getMessage());
        }
        if (!plain.contains(":") && !Path.of(plain).isAbsolute()) {
            // The mirror is fetched from elsewhere, where a relative path is another place.
            throw new Refused(named + " is a relative path; give it an address or a full path");
        }
        return plain;
    }

    /**
     * Returns the address the task's work passes on to.
     *
     * @return It, without a credential.
     */
    public String address() {
        return entry.upstream();
    }

    /**
     * Returns the line a start says before anything is made.
     *
     * @param pushes Whether the task may push; one that may not, such as a review's, only comments.
     * @return It.
     */
    public String said(final boolean pushes) {
        if (!pushes) {
            return "online         comments go out at once, under your account at "
                    + address()
                    + ", with no approval; it changes no code";
        }
        return "online         every push goes on to " + address() + " at once, with no approval";
    }

    /**
     * Makes the entry the task works on, or takes the one that is there.
     *
     * @return The machine and repository to start on.
     * @throws ProjectException When it cannot be added.
     */
    public Made made() {
        if (there) {
            return new Made(viewed(entry), entry.name());
        }
        try {
            final DefaultProject.Entry added =
                    new DefaultProject(context)
                            .add(entry.upstream(), null, entry.checkout(), entry.remote());
            return new Made(viewed(added), added.name());
        } catch (final DefaultProject.Refused ex) {
            throw new ProjectException(String.valueOf(ex.getMessage()));
        }
    }

    /**
     * Asks something about the start as if its entry were there, and makes nothing.
     *
     * @param question Takes the machine and the repository to ask on, on this thread.
     * @param <T> The answer.
     * @return The answer.
     */
    public <T extends @Nullable Object> T asked(
            final BiFunction<PoreloContext, String, T> question) {
        final PoreloContext viewed = viewed(entry);
        return there
                ? question.apply(viewed, entry.name())
                : DefaultProject.planning(entry, () -> question.apply(viewed, entry.name()));
    }

    private PoreloContext viewed(final DefaultProject.Entry entry) {
        final ProjectReader reader =
                context.projectReader()
                        .then(
                                project ->
                                        DefaultProject.is(project.name())
                                                ? WorkTarget.online(
                                                        with(project, entry), entry.upstream())
                                                : project);
        return context.withProjectReader(reader);
    }

    private static Project with(final Project project, final DefaultProject.Entry entry) {
        final List<Repository> rows = new ArrayList<>(project.repositories());
        if (rows.stream().noneMatch(row -> row.name().equals(entry.name()))) {
            rows.add(
                    new Repository(
                            entry.name(),
                            entry.upstream(),
                            "",
                            null,
                            null,
                            null,
                            Repository.REVIEW_OPTIONAL,
                            entry.upstream(),
                            false));
        }
        return project.withRepositories(rows);
    }

    /**
     * Returns the checkout an online task's repository was started from.
     *
     * @param context The machine.
     * @param project The project, in the task's class.
     * @param repository The repository.
     * @return Its top directory, or {@code null} for a repository added by its address, a guarded
     *     task and every other project.
     */
    public static @Nullable Path checkout(
            final PoreloContext context, final Project project, final Repository repository) {
        if (!DefaultProject.is(project.name()) || project.securityClass() != SecurityClass.ONLINE) {
            return null;
        }
        return new DefaultProject(context)
                .usableEntries().stream()
                        .filter(each -> each.name().equals(repository.name()))
                        .filter(each -> !each.checkout().isEmpty())
                        .map(each -> Path.of(each.checkout()))
                        .findFirst()
                        .orElse(null);
    }

    /**
     * Whether an online task's branch at the forge is the start's to choose: in {@code default},
     * where no file says how the repository's branches are named.
     *
     * @param project The project, in the task's class.
     * @param repository The repository's name.
     * @return True there.
     */
    public static boolean choosesBranch(final Project project, final String repository) {
        return DefaultProject.is(project.name())
                && project.securityClass() == SecurityClass.ONLINE
                && project.branchScheme(repository).equals(BranchScheme.DEFAULT);
    }

    /**
     * Returns the branch an online task's work goes to when its start names none: the one its
     * checkout stands on, never the repository's default branch.
     *
     * @param context The machine.
     * @param project The project, in the task's class.
     * @param repository The repository.
     * @return It, or {@code null} for a checkout on no branch, on the default branch or a task's,
     *     or one that does not say which its default branch is.
     */
    public static @Nullable String checkoutsBranch(
            final PoreloContext context, final Project project, final Repository repository) {
        final Path checkout = checkout(context, project, repository);
        if (checkout == null || !Files.isDirectory(checkout)) {
            return null;
        }
        final String branch = TaskBase.branchOf(context.runner(), checkout);
        if (branch == null || branch.isEmpty() || branch.startsWith("porelo/")) {
            return null;
        }
        final String main = defaultBranch(context, project, repository, checkout);
        return main == null || main.equals(branch) ? null : branch;
    }

    /** The mirror says it once it is there; before, what the clone of the checkout wrote. */
    private static @Nullable String defaultBranch(
            final PoreloContext context,
            final Project project,
            final Repository repository,
            final Path checkout) {
        final MirrorFile.DefaultBranch known =
                MirrorFile.defaultBranch(
                        context.runner(), GateSupport.mirror(context, project, repository));
        if (known instanceof MirrorFile.Found(String ref, _)) {
            return ref.substring(HEADS.length());
        }
        final String upstream = repository.upstream();
        final String origin = LocalGit.plain(LocalGit.origin(context.runner(), checkout));
        if (upstream == null || !RepositoryAddress.same(upstream, origin)) {
            return null;
        }
        return LocalGit.originsDefaultBranch(context.runner(), checkout);
    }

    /**
     * Refuses a branch taken from the checkout that the forge calls its default one by now: only a
     * start that names it puts work there.
     *
     * @param context The machine.
     * @param mirror The task's mirror, brought up to its address.
     * @param branch The branch the task's work would go to, which its start did not name.
     * @throws ProjectException When it is the default branch.
     */
    public static void refuseDefaultBranch(
            final PoreloContext context, final Path mirror, final String branch) {
        if (MirrorFile.defaultBranch(context.runner(), mirror)
                        instanceof MirrorFile.Found(String ref, _)
                && ref.equals(HEADS + branch)) {
            throw new ProjectException(
                    "'"
                            + branch
                            + "' is the default branch of the repository's source by now, and only a"
                            + " start that names it puts work there: start again, or name it with"
                            + " --branch");
        }
    }

    /**
     * Refuses a starting branch that holds a commit only the checkout has: an online task starts
     * from what the central address holds, and nothing of the checkout is taken into its mirror.
     *
     * @param context The machine.
     * @param checkout The checkout the task was started from.
     * @param mirror The task's mirror, brought up to its address.
     * @param branch The branch, which the mirror holds.
     * @throws ProjectException When the mirror's branch does not hold the checkout's.
     */
    public static void requirePublished(
            final PoreloContext context,
            final Path checkout,
            final Path mirror,
            final String branch) {
        if (!Files.isDirectory(checkout)) {
            return;
        }
        if (!TaskBase.published(context, checkout, mirror, branch)) {
            throw new ProjectException(
                    "starting branch '"
                            + branch
                            + "' of "
                            + checkout
                            + " holds a commit that is not in the mirror; publish it to the"
                            + " repository's source and fetch again, or name another with --from");
        }
    }

    /** The refusal of a class a file names. */
    static Refused classIn(final Path file) {
        return new Refused(
                file
                        + " names project."
                        + CLASS
                        + ", which no file chooses for a repository of '"
                        + DefaultProject.NAME
                        + "': take the line out; a start is guarded, and one with --online is"
                        + " online");
    }

    /** Refuses a file that names a class, whatever it says. */
    static void refuseClass(final Path file) {
        if (RepositorySettings.projectValue(RepositoryOwnSettings.layer(file), CLASS) != null) {
            throw classIn(file);
        }
    }
}
