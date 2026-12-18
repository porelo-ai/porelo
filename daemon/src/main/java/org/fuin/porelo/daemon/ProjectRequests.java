package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.project.AddToDefaultRequest;
import org.fuin.porelo.app.project.BackupsRequest;
import org.fuin.porelo.app.project.CheckProjectFileRequest;
import org.fuin.porelo.app.project.ClearRequest;
import org.fuin.porelo.app.project.DeleteBackupRequest;
import org.fuin.porelo.app.project.DeployKeyRequest;
import org.fuin.porelo.app.project.ForgeRepositoriesPageRequest;
import org.fuin.porelo.app.project.ForgeRepositoriesRequest;
import org.fuin.porelo.app.project.ForgetSubtreeSourceRequest;
import org.fuin.porelo.app.project.HostKeysRequest;
import org.fuin.porelo.app.project.KeepSubtreeSourceRequest;
import org.fuin.porelo.app.project.LeaveDefaultRequest;
import org.fuin.porelo.app.project.ProposeProjectRequest;
import org.fuin.porelo.app.project.ProviderModelsRequest;
import org.fuin.porelo.app.project.PruneRequest;
import org.fuin.porelo.app.project.PullSubtreesRequest;
import org.fuin.porelo.app.project.RemoveFromDefaultRequest;
import org.fuin.porelo.app.project.RemoveProjectRequest;
import org.fuin.porelo.app.project.RepositoryBranchesPageRequest;
import org.fuin.porelo.app.project.RepositoryBranchesRequest;
import org.fuin.porelo.app.project.RestoreBackupRequest;
import org.fuin.porelo.app.project.SubtreesRequest;
import org.fuin.porelo.app.project.SyncUpstreamRequest;
import org.fuin.porelo.app.project.TakeProjectRequest;
import org.fuin.porelo.app.project.TakeProposalRequest;
import org.fuin.porelo.app.project.TrustHostKeyRequest;
import org.fuin.porelo.daemon.TypedMethods.RequestType;

/** The requests of the contract part 20-project, each with its record and reading. */
final class ProjectRequests {

    static final RequestType<HostKeysRequest> HOST_KEYS =
            new RequestType<>("HostKeys", HostKeysRequest.class, HostKeysRequest::from);
    static final RequestType<TrustHostKeyRequest> TRUST_HOST_KEY =
            new RequestType<>("TrustHostKey", TrustHostKeyRequest.class, TrustHostKeyRequest::from);
    static final RequestType<NoRequest> PROJECTS = NoRequest.type("Projects");
    static final RequestType<TakeProjectRequest> TAKE_PROJECT =
            new RequestType<>("TakeProject", TakeProjectRequest.class, TakeProjectRequest::from);
    static final RequestType<NoRequest> WATCH_PROJECTS = NoRequest.type("WatchProjects");
    static final RequestType<SyncUpstreamRequest> SYNC_UPSTREAM =
            new RequestType<>("SyncUpstream", SyncUpstreamRequest.class, SyncUpstreamRequest::from);
    static final RequestType<BackupsRequest> BACKUPS =
            new RequestType<>("Backups", BackupsRequest.class, BackupsRequest::from);
    static final RequestType<RestoreBackupRequest> RESTORE_BACKUP =
            new RequestType<>(
                    "RestoreBackup", RestoreBackupRequest.class, RestoreBackupRequest::from);
    static final RequestType<DeleteBackupRequest> DELETE_BACKUP =
            new RequestType<>("DeleteBackup", DeleteBackupRequest.class, DeleteBackupRequest::from);
    static final RequestType<NoRequest> DEFAULT_REPOSITORIES =
            NoRequest.type("DefaultRepositories");
    static final RequestType<AddToDefaultRequest> ADD_TO_DEFAULT =
            new RequestType<>("AddToDefault", AddToDefaultRequest.class, AddToDefaultRequest::from);
    static final RequestType<RemoveFromDefaultRequest> REMOVE_FROM_DEFAULT =
            new RequestType<>(
                    "RemoveFromDefault",
                    RemoveFromDefaultRequest.class,
                    RemoveFromDefaultRequest::from);
    static final RequestType<NoRequest> NAMED_DEFAULT_REPOSITORIES =
            NoRequest.type("NamedDefaultRepositories");
    static final RequestType<LeaveDefaultRequest> LEAVE_DEFAULT =
            new RequestType<>("LeaveDefault", LeaveDefaultRequest.class, LeaveDefaultRequest::from);
    static final RequestType<ProposeProjectRequest> PROPOSE_PROJECT =
            new RequestType<>(
                    "ProposeProject", ProposeProjectRequest.class, ProposeProjectRequest::from);
    static final RequestType<TakeProposalRequest> TAKE_PROPOSAL =
            new RequestType<>("TakeProposal", TakeProposalRequest.class, TakeProposalRequest::from);
    static final RequestType<PruneRequest> PRUNE =
            new RequestType<>("Prune", PruneRequest.class, PruneRequest::from);
    static final RequestType<RemoveProjectRequest> REMOVE_PROJECT =
            new RequestType<>(
                    "RemoveProject", RemoveProjectRequest.class, RemoveProjectRequest::from);
    static final RequestType<ClearRequest> CLEAR =
            new RequestType<>("Clear", ClearRequest.class, ClearRequest::from);
    static final RequestType<DeployKeyRequest> DEPLOY_KEY =
            new RequestType<>("DeployKey", DeployKeyRequest.class, DeployKeyRequest::from);
    static final RequestType<NoRequest> PROJECT_FILE_SCHEMA = NoRequest.type("ProjectFileSchema");
    static final RequestType<CheckProjectFileRequest> CHECK_PROJECT_FILE =
            new RequestType<>(
                    "CheckProjectFile",
                    CheckProjectFileRequest.class,
                    CheckProjectFileRequest::from);
    static final RequestType<ProviderModelsRequest> PROVIDER_MODELS =
            new RequestType<>(
                    "ProviderModels", ProviderModelsRequest.class, ProviderModelsRequest::from);
    static final RequestType<SubtreesRequest> SUBTREES =
            new RequestType<>("Subtrees", SubtreesRequest.class, SubtreesRequest::from);
    static final RequestType<KeepSubtreeSourceRequest> KEEP_SUBTREE_SOURCE =
            new RequestType<>(
                    "KeepSubtreeSource",
                    KeepSubtreeSourceRequest.class,
                    KeepSubtreeSourceRequest::from);
    static final RequestType<ForgetSubtreeSourceRequest> FORGET_SUBTREE_SOURCE =
            new RequestType<>(
                    "ForgetSubtreeSource",
                    ForgetSubtreeSourceRequest.class,
                    ForgetSubtreeSourceRequest::from);
    static final RequestType<PullSubtreesRequest> PULL_SUBTREES =
            new RequestType<>("PullSubtrees", PullSubtreesRequest.class, PullSubtreesRequest::from);

    /** The repositories the person's credentials reach. */
    static final RequestType<ForgeRepositoriesRequest> FORGE_REPOSITORIES =
            new RequestType<>(
                    "ForgeRepositories",
                    ForgeRepositoriesRequest.class,
                    ForgeRepositoriesRequest::from);

    /** The rest of them. */
    static final RequestType<ForgeRepositoriesPageRequest> FORGE_REPOSITORIES_PAGE =
            new RequestType<>(
                    "ForgeRepositoriesPage",
                    ForgeRepositoriesPageRequest.class,
                    ForgeRepositoriesPageRequest::from);

    /** The branches of one repository. */
    static final RequestType<RepositoryBranchesRequest> REPOSITORY_BRANCHES =
            new RequestType<>(
                    "RepositoryBranches",
                    RepositoryBranchesRequest.class,
                    RepositoryBranchesRequest::from);

    /** The rest of them. */
    static final RequestType<RepositoryBranchesPageRequest> REPOSITORY_BRANCHES_PAGE =
            new RequestType<>(
                    "RepositoryBranchesPage",
                    RepositoryBranchesPageRequest.class,
                    RepositoryBranchesPageRequest::from);

    /** Every method of the part, in the contract's order. */
    static final List<RequestType<?>> ALL =
            List.of(
                    HOST_KEYS,
                    TRUST_HOST_KEY,
                    PROJECTS,
                    TAKE_PROJECT,
                    WATCH_PROJECTS,
                    SYNC_UPSTREAM,
                    BACKUPS,
                    RESTORE_BACKUP,
                    DELETE_BACKUP,
                    DEFAULT_REPOSITORIES,
                    ADD_TO_DEFAULT,
                    REMOVE_FROM_DEFAULT,
                    NAMED_DEFAULT_REPOSITORIES,
                    LEAVE_DEFAULT,
                    PROPOSE_PROJECT,
                    TAKE_PROPOSAL,
                    PRUNE,
                    REMOVE_PROJECT,
                    CLEAR,
                    DEPLOY_KEY,
                    PROJECT_FILE_SCHEMA,
                    CHECK_PROJECT_FILE,
                    PROVIDER_MODELS,
                    FORGE_REPOSITORIES,
                    FORGE_REPOSITORIES_PAGE,
                    REPOSITORY_BRANCHES,
                    REPOSITORY_BRANCHES_PAGE,
                    SUBTREES,
                    KEEP_SUBTREE_SOURCE,
                    FORGET_SUBTREE_SOURCE,
                    PULL_SUBTREES);

    private ProjectRequests() {}
}
