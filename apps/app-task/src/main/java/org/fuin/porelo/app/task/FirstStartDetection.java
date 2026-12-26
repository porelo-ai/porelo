package org.fuin.porelo.app.task;

import static org.fuin.porelo.app.task.FirstStart.printable;
import static org.fuin.porelo.app.task.FirstStartDraft.OVERRIDE_FILE;
import static org.fuin.porelo.app.task.FirstStartDraft.REPOSITORY_FILE;
import static org.fuin.porelo.app.task.FirstStartDraft.override;
import static org.fuin.porelo.app.task.FirstStartDraft.repositoryDraft;
import static org.fuin.porelo.app.task.FirstStartDraft.repositoryHash;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.app.account.DefaultProject;
import org.fuin.porelo.app.account.EcosystemDetector;
import org.fuin.porelo.app.account.EcosystemLookup;
import org.fuin.porelo.app.account.ProjectProposal;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.CheckoutProject;
import org.fuin.porelo.app.task.FirstStart.Answer;
import org.fuin.porelo.app.task.FirstStart.Asking;
import org.fuin.porelo.app.task.FirstStart.Ecosystems;
import org.fuin.porelo.app.task.FirstStart.Found;
import org.fuin.porelo.app.task.FirstStart.Outcome;
import org.fuin.porelo.app.task.FirstStart.Placing;
import org.fuin.porelo.app.task.FirstStart.Unanswered;
import org.fuin.porelo.app.task.FirstStartDraft.OwnFile;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.EcosystemException;
import org.fuin.porelo.ecosystem.api.EcosystemRefused;
import org.fuin.porelo.ecosystem.api.InstalledEcosystems;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * Asking the installed plugins at a first start: what each recognizes in a checkout, what it looks
 * up, and the draft question made from it. For {@link FirstStart}.
 *
 * <p>Keeps the lookups of the questions it asked, so the yes, which looks again, meets the text the
 * person read: one instance per {@link FirstStart}, living as long as it does.
 */
final class FirstStartDetection {

    /** How many lookups a question keeps, for a daemon that is asked by many. */
    private static final int KEPT = 32;

    /** How long a kept lookup answers a yes: a question is answered within it. */
    private static final long KEPT_NANOS = java.util.concurrent.TimeUnit.HOURS.toNanos(1);

    private final PoreloContext context;

    /** Who asks a plugin, already limited by this machine's factors. */
    private final EcosystemDetector detector;

    /** What one plugin's Detect answered for one checkout, which a lookup is kept by. */
    private record Asked(
            String plugin,
            Path checkout,
            Path home,
            Detection detected,
            Map<String, String> proxies) {}

    /** A lookup and when it was made. */
    private record Kept(EcosystemLookup.Looked looked, long at) {}

    /**
     * The lookups of the questions this asked, so that the yes, which looks again, meets the text
     * the person read: a plugin asked twice may answer a newer version.
     */
    private final Map<Asked, Kept> kept =
            java.util.Collections.synchronizedMap(
                    new LinkedHashMap<>(16, 0.75f, true) {
                        private static final long serialVersionUID = 1L;

                        @Override
                        protected boolean removeEldestEntry(final Map.Entry<Asked, Kept> eldest) {
                            return size() > KEPT;
                        }
                    });

    /** The repository draft's own part, which the question's text and hash are made by. */
    private final FirstStartDraft draft;

    /**
     * Constructor.
     *
     * @param context This machine.
     * @param detector Who asks a plugin, already limited by this machine's factors.
     * @param draft The repository draft's own part.
     */
    FirstStartDetection(
            final PoreloContext context,
            final EcosystemDetector detector,
            final FirstStartDraft draft) {
        this.context = context;
        this.detector = detector;
        this.draft = draft;
    }

    /**
     * Lists the installed plugins and, for a checkout, asks each usable one what it finds there as
     * a first start asks it; see {@link FirstStart#ecosystems(Path)}.
     *
     * @param here The checkout, already checked to be one, or {@code null} to list the plugins.
     * @return What they are and answer.
     */
    Ecosystems ecosystems(final @Nullable Path here) {
        final List<InstalledEcosystems.Description> plugins = installed();
        if (here == null) {
            return new Ecosystems(plugins, null);
        }
        final Path home = context.paths().xdg().home();
        final List<Placing> placing = new ArrayList<>();
        for (final InstalledEcosystems.Description each : plugins) {
            if (each.refusal() == null) {
                placing.add(ask(each, here, home));
            }
        }
        return new Ecosystems(plugins, placing);
    }

    /** The plugins a first start finds: the account's own first, then the packaged ones. */
    private List<InstalledEcosystems.Description> installed() {
        return InstalledEcosystems.all(context.paths().adapterRoots(), context.limits());
    }

    /**
     * Asks one usable plugin what it recognizes, as a first start does before it looks anything up;
     * a refusal or a failure becomes the note a first start gives for it.
     */
    private Placing ask(
            final InstalledEcosystems.Description plugin, final Path here, final Path home) {
        final Detection none = new Detection(List.of(), List.of());
        try {
            return new Placing(
                    plugin, Asking.DETECTED, detector.detect(plugin, here, home), List.of(), "");
        } catch (EcosystemRefused ex) {
            if (ex.reason() == EcosystemRefused.Reason.NOT_RECOGNIZED) {
                return new Placing(plugin, Asking.NOT_RECOGNIZED, none, List.of(), "");
            }
            return new Placing(
                    plugin,
                    Asking.UNREADABLE,
                    none,
                    List.of(),
                    printable(plugin.name() + " could not read: " + ex.detail()));
        } catch (EcosystemException | FunctionNotSupported | IOException ex) {
            return new Placing(
                    plugin,
                    Asking.FAILED,
                    none,
                    List.of(),
                    printable(plugin.name() + " failed: " + EcosystemDetector.whyFailed(ex)));
        }
    }

    /** Ends a question's lookup so a later draft cannot reuse an answered question. */
    void forgetLookup(final Path file) {
        final @Nullable Path checkout = file.getParent();
        synchronized (kept) {
            kept.keySet().removeIf(each -> each.checkout().equals(checkout));
        }
    }

    /**
     * Has a plugin look up what its Detect read, or answers with what this question already looked
     * up for the same Detect answer.
     */
    private EcosystemLookup.Looked lookedUp(
            final InstalledEcosystems.Description plugin,
            final Path here,
            final Path home,
            final Detection detected,
            final Map<String, String> proxies) {
        // A lookup made through one proxy is never handed to a caller asking through another.
        final Asked asked = new Asked(plugin.name(), here, home, detected, Map.copyOf(proxies));
        final Kept before = kept.get(asked);
        if (before != null
                && System.nanoTime() - before.at()
                        < context.limits()
                                .polling(java.time.Duration.ofNanos(KEPT_NANOS))
                                .toNanos()) {
            return before.looked();
        }
        final EcosystemLookup.Looked looked =
                EcosystemLookup.resolve(detector, plugin, here, home, detected, proxies);
        kept.put(asked, new Kept(looked, System.nanoTime()));
        return looked;
    }

    Answer detected(
            final Path here,
            final Path top,
            final String origin,
            final @Nullable Map<String, String> proxies) {
        final List<String> notes = new ArrayList<>();
        final List<InstalledEcosystems.Description> plugins;
        try {
            plugins = installed();
        } catch (EcosystemException ex) {
            return Answer.plain(
                    Outcome.NO_PLUGIN,
                    "",
                    "",
                    List.of("the installed ecosystem adapters could not be listed"));
        }
        final List<InstalledEcosystems.Description> usable = new ArrayList<>();
        final List<String> missing = new ArrayList<>();
        for (final InstalledEcosystems.Description each : plugins) {
            if (each.refusal() == null) {
                usable.add(each);
            } else {
                missing.add(printable(each.name() + " is not used: " + each.refusal()));
            }
        }
        notes.addAll(missing);
        if (usable.isEmpty()) {
            return Answer.plain(Outcome.NO_PLUGIN, "", "", notes);
        }
        final String upstream = CheckoutProject.upstream(origin, top);
        final String repository = draft.repositoryName(top);
        final ProjectProposal proposal;
        try {
            // A repository with no origin is reached where a task in 'default' reaches it.
            proposal = new ProjectProposal(repository, upstream, null, null);
        } catch (IllegalArgumentException ex) {
            return Answer.plain(
                    Outcome.NOTHING_RECOGNIZED,
                    "",
                    "",
                    List.of(printable("'" + repository + "' can name no repository")));
        }
        final List<Found> found = new ArrayList<>();
        final List<String> disagreements = new ArrayList<>();
        boolean answered = false;
        try {
            for (final InstalledEcosystems.Description each : usable) {
                final Path home = context.paths().xdg().home();
                final Placing asked = ask(each, here, home);
                if (asked.outcome() == Asking.FAILED) {
                    missing.add(asked.note());
                } else {
                    answered = true;
                }
                if (asked.outcome() != Asking.DETECTED) {
                    if (!asked.note().isEmpty()) {
                        notes.add(asked.note());
                    }
                    continue;
                }
                Detection detection = asked.detection();
                if (proxies != null) {
                    final EcosystemLookup.Looked looked =
                            lookedUp(each, here, home, detection, proxies);
                    if (looked.note() != null) {
                        notes.add(printable(looked.note()));
                    }
                    detection = looked.detection();
                }
                proposal.add(each.name(), detection);
            }
            // Before the draft is made: one that cannot be made still says these.
            proposal.notesForAPerson().forEach(each -> notes.add(printable(each)));
            proposal.disagreementsForAPerson().forEach(each -> disagreements.add(printable(each)));
            notes.addAll(disagreements);
            final String text = repositoryDraft(String.valueOf(proposal.answer().get("draft")));
            proposal.refusals().forEach(each -> notes.add(printable(each)));
            proposal.tools()
                    .forEach(
                            one ->
                                    found.add(
                                            new Found(
                                                    printable(one.what()),
                                                    printable(one.value()),
                                                    printable(one.source()),
                                                    false,
                                                    printable(one.note()))));
            // They run as root of the build: shown whole, never summed up.
            proposal.imageLines()
                    .forEach(
                            one ->
                                    found.add(
                                            new Found(
                                                    printable(one.what()),
                                                    printable(one.value()),
                                                    printable(one.source()),
                                                    false,
                                                    "")));
            // Programs a build may start on this machine: shown whole too.
            proposal.containers()
                    .placed()
                    .forEach(
                            one ->
                                    found.add(
                                            new Found(
                                                    printable(one.what()),
                                                    printable(one.value()),
                                                    printable(one.source()),
                                                    false,
                                                    "")));
            java.util.stream.Stream.concat(
                            proposal.unknowns().stream(), proposal.containers().unread().stream())
                    .forEach(
                            one ->
                                    found.add(
                                            new Found(
                                                    printable(one.what()),
                                                    printable(one.value()),
                                                    printable(one.source()),
                                                    true,
                                                    "")));
            if (!proposal.applies() && found.isEmpty()) {
                return Answer.plain(Outcome.NOTHING_RECOGNIZED, "", "", notes)
                        .without(new Unanswered(missing, answered, disagreements));
            }
            final List<String> hosts =
                    proposal.hosts().stream().map(FirstStart::printable).toList();
            final List<String> onlyHere =
                    proposal.checkoutHosts().stream().map(FirstStart::printable).toList();
            notes.add(
                    "this repository stays in 'default': its history comes from the checkout, and"
                            + " approved work goes back there");
            // The same yes allows what a person's own file beside it asks, so it is shown too.
            final OwnFile override;
            try {
                override = override(top);
            } catch (ProjectException | IOException ex) {
                final List<String> why = new ArrayList<>(missing);
                why.add(
                        printable(
                                OVERRIDE_FILE
                                        + " in this checkout does not read: "
                                        + ex.getMessage()));
                why.addAll(disagreements);
                return Answer.plain(Outcome.NOTHING_RECOGNIZED, "", "", why)
                        .without(new Unanswered(missing, answered, disagreements));
            }
            if (override != null) {
                override.text()
                        .lines()
                        .filter(line -> !line.isBlank())
                        .forEach(
                                line ->
                                        found.add(
                                                new Found(
                                                        "your own file",
                                                        printable(line),
                                                        OVERRIDE_FILE,
                                                        false,
                                                        "")));
                // Lines written in it are shown above; a run file's are shown here.
                override.snippet()
                        .lines()
                        .filter(line -> override.fromFile() && !line.isBlank())
                        .forEach(
                                line ->
                                        found.add(
                                                new Found(
                                                        "image line",
                                                        printable(line),
                                                        OVERRIDE_FILE,
                                                        false,
                                                        "")));
            }
            final String hash = repositoryHash(text, override);
            return new Answer(
                    Outcome.ASK_NEW,
                    List.copyOf(found),
                    hosts,
                    FirstStart.outsideCuratedSets(context, onlyHere),
                    text,
                    DefaultProject.NAME,
                    hash,
                    repository,
                    top.resolve(REPOSITORY_FILE),
                    null,
                    List.copyOf(notes),
                    null,
                    upstream,
                    new Unanswered(missing, answered, disagreements));
        } catch (ProjectException | IllegalArgumentException ex) {
            // Its words may repeat what it was told: a plugin's answer is a stranger's input.
            notes.add(
                    "an ecosystem adapter's answer makes no repository file, so none is proposed");
            return Answer.plain(Outcome.NOTHING_RECOGNIZED, "", "", notes)
                    .without(new Unanswered(missing, answered, disagreements));
        }
    }
}
