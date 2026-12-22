package org.fuin.porelo.daemon;

import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.HostKeys;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.app.project.ForgeRepositories;
import org.fuin.porelo.contracts.daemon.common.HostKey;
import org.fuin.porelo.contracts.daemon.common.MissingCredential;
import org.fuin.porelo.contracts.daemon.common.UnknownHostKey;
import org.fuin.porelo.contracts.daemon.common.UpstreamUnreadable;
import org.fuin.porelo.contracts.daemon.projects.BranchRow;
import org.fuin.porelo.contracts.daemon.projects.ForgeRefusal;
import org.fuin.porelo.contracts.daemon.projects.ForgeRepositoriesAnswer;
import org.fuin.porelo.contracts.daemon.projects.ForgeRepositoriesPageAnswer;
import org.fuin.porelo.contracts.daemon.projects.ForgeRepositoriesPageRequest;
import org.fuin.porelo.contracts.daemon.projects.ForgeRepositoriesRequest;
import org.fuin.porelo.contracts.daemon.projects.ForgeRepository;
import org.fuin.porelo.contracts.daemon.projects.RepositoryBranchesAnswer;
import org.fuin.porelo.contracts.daemon.projects.RepositoryBranchesPageAnswer;
import org.fuin.porelo.contracts.daemon.projects.RepositoryBranchesPageRequest;
import org.fuin.porelo.contracts.daemon.projects.RepositoryBranchesRequest;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.gate.GitCredentials;
import org.fuin.porelo.gate.RemoteBranches;
import org.fuin.porelo.gate.SourceInputs;

/**
 * What a new checkout can be made of: the repositories the person's credentials reach, and the
 * branches of one.
 */
final class SourceListMethods {

    private final PoreloContext context;

    private final ForgeRepositories forges;

    // One each, so that a reading of one kind is never answered as the other.
    private final SearchedReadings repositories;

    private final SearchedReadings branches;

    /** A git each: as many windows as a person opens start no more of them at once. */
    static final int MOST_LISTINGS = 4;

    private final Semaphore listings = new Semaphore(MOST_LISTINGS, true);

    /**
     * Constructor.
     *
     * @param context The machine.
     * @param clock When a reading is made and when it is asked for.
     * @param sweep Releases the kept readings once their keep time has passed.
     */
    SourceListMethods(
            final PoreloContext context, final InstantSource clock, final ReadingSweep sweep) {
        this.context = context;
        this.forges = new ForgeRepositories(context);
        this.repositories = new SearchedReadings(clock, "repositories", "fullName");
        this.branches = new SearchedReadings(clock, "branches", "name");
        sweep.add(repositories::release);
        sweep.add(branches::release);
    }

    /**
     * Answers {@code ForgeRepositories}; a blank member is none.
     *
     * @param request What was asked.
     * @return The repositories, or the first of them.
     */
    ForgeRepositoriesAnswer forgeRepositories(final ForgeRepositoriesRequest request) {
        final String search = ProjectAsked.filled(request.search());
        final String reading = ProjectAsked.filled(request.reading());
        if (reading != null) {
            return ForgeRepositoriesAnswer.read(repositories.again(reading, "", search)).orThrow();
        }
        final ForgeRepositories.Answer answer =
                forges.read(ProjectAsked.filled(request.instance()));
        return ForgeRepositoriesAnswer.read(
                        repositories.first(
                                new SearchedReadings.Reading(
                                        "",
                                        answer.repositories().stream()
                                                .map(each -> repository(each).toDocument())
                                                .toList(),
                                        Map.of(
                                                "refused",
                                                answer.refused().stream()
                                                        .map(each -> refusal(each).toDocument())
                                                        .toList())),
                                search))
                .orThrow();
    }

    /**
     * Answers {@code ForgeRepositoriesPage}.
     *
     * @param request What was asked.
     * @return The rows from there on.
     */
    ForgeRepositoriesPageAnswer forgeRepositoriesPage(final ForgeRepositoriesPageRequest request) {
        return ForgeRepositoriesPageAnswer.read(
                        repositories.page(request.reading(), request.from()))
                .orThrow();
    }

    /** A repository as it is asked for, and what lends its credential. */
    private record Asked(String address, GitCredentials lending) {}

    /**
     * Answers {@code RepositoryBranches}; a blank member is none.
     *
     * @param request What was asked.
     * @return The branches, or the first of them.
     */
    RepositoryBranchesAnswer repositoryBranches(final RepositoryBranchesRequest request) {
        final Asked asked = asked(request);
        final String search = ProjectAsked.filled(request.search());
        final String reading = ProjectAsked.filled(request.reading());
        if (reading != null) {
            return RepositoryBranchesAnswer.read(branches.again(reading, asked.address(), search))
                    .orThrow();
        }
        final RemoteBranches.Answer answer;
        try {
            answer = UpstreamProbe.branches(context, asked.lending(), asked.address(), listings);
        } catch (final UpstreamProbe.Unread ex) {
            throw unread(asked.address(), ex);
        }
        final Map<String, Object> beside = new LinkedHashMap<>();
        if (answer.head() != null) {
            beside.put("defaultBranch", answer.head());
        }
        return RepositoryBranchesAnswer.read(
                        branches.first(
                                new SearchedReadings.Reading(
                                        asked.address(),
                                        answer.branches().stream()
                                                .map(
                                                        each ->
                                                                BranchRow.builder()
                                                                        .name(each.name())
                                                                        .commit(each.commit())
                                                                        .build()
                                                                        .toDocument())
                                                .toList(),
                                        beside),
                                search))
                .orThrow();
    }

    /**
     * Answers {@code RepositoryBranchesPage}.
     *
     * @param request What was asked.
     * @return The rows from there on.
     */
    RepositoryBranchesPageAnswer repositoryBranchesPage(
            final RepositoryBranchesPageRequest request) {
        return RepositoryBranchesPageAnswer.read(branches.page(request.reading(), request.from()))
                .orThrow();
    }

    /** The address is judged before anything is made of it, a reading's name included. */
    private Asked asked(final RepositoryBranchesRequest request) {
        final String given = ProjectAsked.filled(request.address());
        final String named = ProjectAsked.filled(request.project());
        final String within = ProjectAsked.filled(request.repository());
        // An address or a project, never both, and a repository with its project alone.
        if ((given == null) == (named == null)) {
            throw new InvalidParameter("address");
        }
        if ((named == null) != (within == null)) {
            throw new InvalidParameter("repository");
        }
        if (given != null) {
            try {
                return new Asked(
                        SourceInputs.address(given, false),
                        GateSupport.credentials(context, "source", "branches"));
            } catch (final SourceInputs.NotAllowed ex) {
                throw new InvalidParameter("address");
            }
        }
        final Project project =
                context.projectReader().read(ProjectMethods.file(String.valueOf(named), context));
        final org.fuin.porelo.core.project.Repository repository;
        try {
            repository = GateSupport.repository(project, within);
        } catch (final ProjectException ex) {
            throw new InvalidParameter("repository");
        }
        final String upstream = repository.upstream();
        try {
            return new Asked(
                    SourceInputs.address(upstream == null ? "" : upstream, false),
                    GateSupport.credentials(context, project.name(), repository.name()));
        } catch (final SourceInputs.NotAllowed ex) {
            throw unreadable(
                    new UpstreamProbe.Answer(
                            UpstreamProbe.Cause.UNREADABLE,
                            "the project gives this repository no https or ssh address its"
                                    + " branches can be read from",
                            ""));
        }
    }

    private ContractException unread(final String address, final UpstreamProbe.Unread unread) {
        if (!unread.unmet()) {
            return unreadable(unread.answer());
        }
        final String host = HostKeys.nameOf(address);
        return new UnknownHostKey(
                host,
                offered(context, host),
                "this machine has never met "
                        + host
                        + "; confirm its key with TrustHostKey against what its owner"
                        + " publishes, and ask again");
    }

    private static UpstreamUnreadable unreadable(final UpstreamProbe.Answer answer) {
        return new UpstreamUnreadable(answer.cause().name(), answer.detail(), answer.fix());
    }

    /**
     * Asks a host for the keys it offers.
     *
     * @param context The machine.
     * @param host The host on its port.
     * @return They, without the line this machine would record.
     */
    static List<HostKey> offered(final PoreloContext context, final String host) {
        return HostKeys.offeredBy(context, host).stream()
                .map(
                        each ->
                                HostKey.builder()
                                        .type(each.type())
                                        .fingerprint(each.fingerprint())
                                        .build())
                .toList();
    }

    private static ForgeRepository repository(
            final org.fuin.porelo.app.project.ForgeRepository each) {
        return ForgeRepository.builder()
                .instance(each.instance())
                .adapter(each.adapter())
                .fullName(each.fullName())
                .https(each.https())
                .ssh(each.ssh())
                .defaultBranch(each.defaultBranch())
                .private_(each.isPrivate())
                .push(each.push())
                .build();
    }

    private static ForgeRefusal refusal(final org.fuin.porelo.app.project.ForgeRefusal each) {
        final org.fuin.porelo.app.model.MissingCredential missing = each.missing();
        return ForgeRefusal.builder()
                .instance(each.instance())
                .reason(each.reason().wire())
                .detail(each.detail())
                .missing(missing == null ? null : MissingCredential.read(missing.asMap()).orThrow())
                .build();
    }
}
