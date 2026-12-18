package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.time.InstantSource;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.HostKeys;
import org.fuin.porelo.app.model.UpstreamProbe;
import org.fuin.porelo.app.project.ForgeRefusal;
import org.fuin.porelo.app.project.ForgeRepositories;
import org.fuin.porelo.app.project.ForgeRepositoriesRequest;
import org.fuin.porelo.app.project.ForgeRepository;
import org.fuin.porelo.app.project.RepositoryBranchesRequest;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.gate.GitCredentials;
import org.fuin.porelo.gate.RemoteBranches;
import org.fuin.porelo.gate.SourceInputs;
import org.fuin.porelo.wire.varlink.Allowed;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.fuin.porelo.wire.varlink.VarlinkServer;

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

    private SourceListMethods(final PoreloContext context, final InstantSource clock) {
        this.context = context;
        this.forges = new ForgeRepositories(context);
        this.repositories = new SearchedReadings(clock, "repositories", "fullName");
        this.branches = new SearchedReadings(clock, "branches", "name");
    }

    /**
     * Registers the methods.
     *
     * @param server Where.
     * @param context The machine.
     * @param sweep Releases the kept readings once their keep time has passed.
     */
    static void register(
            final VarlinkServer server, final PoreloContext context, final ReadingSweep sweep) {
        final SourceListMethods methods = new SourceListMethods(context, java.time.Instant::now);
        sweep.add(methods.repositories::release);
        sweep.add(methods.branches::release);
        TypedMethods.register(
                server,
                ProjectRequests.FORGE_REPOSITORIES,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(methods.forgeRepositories(request)));
        TypedMethods.register(
                server,
                ProjectRequests.FORGE_REPOSITORIES_PAGE,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(methods.repositories.page(request.reading(), request.from())));
        TypedMethods.register(
                server,
                ProjectRequests.REPOSITORY_BRANCHES,
                Allowed.OWNER,
                (caller, request, replies) -> replies.last(methods.repositoryBranches(request)));
        TypedMethods.register(
                server,
                ProjectRequests.REPOSITORY_BRANCHES_PAGE,
                Allowed.OWNER,
                (caller, request, replies) ->
                        replies.last(methods.branches.page(request.reading(), request.from())));
    }

    private Map<String, Object> forgeRepositories(final ForgeRepositoriesRequest request) {
        if (request.reading() != null) {
            return repositories.again(request.reading(), "", request.search());
        }
        final ForgeRepositories.Answer answer = forges.read(request.instance());
        return repositories.first(
                new SearchedReadings.Reading(
                        "",
                        answer.repositories().stream().map(ForgeRepository::asMap).toList(),
                        Map.of(
                                "refused",
                                answer.refused().stream().map(ForgeRefusal::asMap).toList())),
                request.search());
    }

    /** A repository as it is asked for, and what lends its credential. */
    private record Asked(String address, GitCredentials lending) {}

    private Map<String, Object> repositoryBranches(final RepositoryBranchesRequest request) {
        final Asked asked = asked(request);
        if (request.reading() != null) {
            return branches.again(request.reading(), asked.address(), request.search());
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
        return branches.first(
                new SearchedReadings.Reading(
                        asked.address(),
                        answer.branches().stream()
                                .map(
                                        each ->
                                                Map.<String, Object>of(
                                                        "name", each.name(),
                                                        "commit", each.commit()))
                                .toList(),
                        beside),
                request.search());
    }

    /** The address is judged before anything is made of it, a reading's name included. */
    private Asked asked(final RepositoryBranchesRequest request) {
        final String given = request.address();
        if (given != null) {
            try {
                return new Asked(
                        SourceInputs.address(given, false),
                        GateSupport.credentials(context, "source", "branches"));
            } catch (final SourceInputs.NotAllowed ex) {
                throw MessagePages.invalid("address");
            }
        }
        final Project project =
                context.projectReader()
                        .read(PoreloDaemon.projectFile(String.valueOf(request.project()), context));
        final org.fuin.porelo.core.project.Repository repository;
        try {
            repository = GateSupport.repository(project, request.repository());
        } catch (final ProjectException ex) {
            throw MessagePages.invalid("repository");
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

    private VarlinkException unread(final String address, final UpstreamProbe.Unread unread) {
        if (!unread.unmet()) {
            return unreadable(unread.answer());
        }
        final String host = HostKeys.nameOf(address);
        return new VarlinkException(
                INTERFACE + ".UnknownHostKey",
                Map.of(
                        "host",
                        host,
                        "hostKeys",
                        HostKeys.offeredBy(context, host).stream()
                                .map(HostKeys.Offered::asMap)
                                .toList(),
                        "detail",
                        "this machine has never met "
                                + host
                                + "; confirm its key with TrustHostKey against what its owner"
                                + " publishes, and ask again"));
    }

    private static VarlinkException unreadable(final UpstreamProbe.Answer answer) {
        return new VarlinkException(INTERFACE + ".UpstreamUnreadable", answer.asMap());
    }
}
