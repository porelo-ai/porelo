package org.fuin.porelo.build.api;

import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FilterContract;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Declaration;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;
import org.fuin.porelo.wire.adapter.ServiceContract.Signature;

/**
 * The services a forge adapter may describe, and Porelo's own git, as data: which functions each
 * contract knows, which of them are mandatory and which methods each covers.
 */
public final class ForgeContracts {

    /** The review service, version 2. */
    public static final ServiceContract REVIEW =
            new ServiceContract(
                            "review",
                            "Review",
                            2,
                            List.of(
                                    Function.mandatory(
                                            "read", "PullRequest", "PullRequestOf", "Comments"),
                                    Function.optional("open", "OpenPullRequest"),
                                    Function.optional("comment", "Post"),
                                    Function.optional("thread-open", "Post"),
                                    Function.optional("thread-resolve", "Resolve"),
                                    Function.optional("approve", "Approve"),
                                    Function.optional("merge", "Merge"),
                                    Function.optional("account", "Account"),
                                    Function.optional("sign-in", "SignIn"),
                                    Function.optional("list", "PullRequests"),
                                    Function.optional("close", "Close"),
                                    Function.optional("fork", "Fork")))
                    .withSignatures(
                            Signature.of(
                                    "SignIn",
                                    "api: string, clientId: ?string",
                                    "kind: (device, browser), authorizationUrl: string, tokenUrl: string, clientId: ?string, scopes: string"),
                            Signature.of(
                                    "Account",
                                    "api: string, token: string",
                                    "id: string, login: string"),
                            Signature.of(
                                    "PullRequest",
                                    "api: string, token: string, url: string",
                                    "repository: string, head: string, base: string, mergeBase: string, state: (open, merged, closed), approved: bool, mergeCommit: ?string, mergedHead: ?string, decidedAt: ?string, account: ?ForgeAccount, author: ?string, authorId: ?string, branch: ?string, sourceOwner: ?string, baseBranch: ?string, openedAt: ?string"),
                            Signature.of(
                                    "PullRequestOf",
                                    "api: string, token: string, upstream: string, branch: string, from: ?string",
                                    "url: ?string"),
                            Signature.of(
                                    "OpenPullRequest",
                                    "api: string, token: string, upstream: string, branch: string, title: ?string, from: ?string, body: ?string",
                                    "url: string, opened: bool"),
                            Signature.of(
                                    "Comments",
                                    "api: string, token: string, url: string, cursor: ?string",
                                    "document: string, cursor: ?string"),
                            Signature.of(
                                    "Post",
                                    "api: string, token: string, url: string, document: string, opens: bool",
                                    "thread: string"),
                            Signature.of(
                                    "Resolve",
                                    "api: string, token: string, url: string, thread: string",
                                    ""),
                            Signature.of(
                                    "Approve",
                                    "api: string, token: string, url: string, head: string",
                                    ""),
                            Signature.of(
                                    "Merge",
                                    "api: string, token: string, url: string, head: string",
                                    "mergeCommit: string"),
                            Signature.of(
                                    "PullRequests",
                                    "api: string, token: string, upstream: string, state: (open, merged, closed), author: ?string, cursor: ?string",
                                    "pullRequests: []PullRequestRow, cursor: ?string"),
                            Signature.of(
                                    "Close",
                                    "api: string, token: string, url: string, comment: ?string",
                                    ""),
                            Signature.of(
                                    "Fork",
                                    "api: string, token: string, upstream: string",
                                    "repository: string, forked: bool"))
                    .withDeclarations(
                            Declaration.type("ForgeAccount", "id: string, login: string"),
                            Declaration.type(
                                    "PullRequestRow",
                                    "url: string, number: int, title: string, head: string, state: (open, merged, closed), author: ?string, authorId: ?string, branch: ?string, sourceOwner: ?string, baseBranch: ?string, openedAt: ?string"),
                            Declaration.error("RateLimited", "retryAfter: int"),
                            Declaration.error("CredentialRefused", ""),
                            Declaration.error("NoAccount", ""),
                            Declaration.error("NoSuchPullRequest", ""),
                            Declaration.error("NoSuchThread", ""),
                            Declaration.error("NoSuchRepository", ""),
                            Declaration.error("Unreachable", ""),
                            Declaration.error("WriteOutcomeUnknown", ""),
                            Declaration.error("NotSupported", "function: string"),
                            Declaration.error("HeadMoved", "head: string"),
                            Declaration.error("NotInProfile", "field: string"),
                            Declaration.error("Failed", "message: string"));

    /** The build service, version 3. */
    public static final ServiceContract BUILD =
            new ServiceContract(
                            "build",
                            "Build",
                            3,
                            List.of(
                                    Function.mandatory("read-status", "Head", "Build"),
                                    Function.optional("read-log", "Build")))
                    .withSignatures(
                            Signature.of(
                                    "Head",
                                    "upstream: string, api: string, token: string, branch: string",
                                    "commit: string"),
                            Signature.of(
                                    "Build",
                                    "upstream: string, api: string, token: string, commit: string, logs: ?string",
                                    "verdict: string, jobs: []Job, detail: string, runs: ?[]Run"))
                    .withDeclarations(
                            Declaration.type(
                                    "Job",
                                    "name: string, result: string, log: ?string, run: ?string, failedTests: ?[]string, url: ?string"),
                            Declaration.type(
                                    "Run",
                                    "name: string, result: string, event: ?string, id: ?string"),
                            Declaration.error("RateLimited", "detail: string, retryAfter: int"),
                            Declaration.error(
                                    "CredentialRefused", "detail: string, retryAfter: int"),
                            Declaration.error(
                                    "NoSuchRepository", "detail: string, retryAfter: int"),
                            Declaration.error("Unreachable", "detail: string, retryAfter: int"),
                            Declaration.error("NotSupported", "function: string"));

    /** The directory service, version 1: reads about accounts, keys and repositories. */
    public static final ServiceContract DIRECTORY =
            new ServiceContract(
                            "directory",
                            "Directory",
                            1,
                            1,
                            List.of(
                                    Function.optional("profile", "Profile"),
                                    Function.optional("keys", "Keys"),
                                    Function.optional("membership", "Membership"),
                                    Function.optional("reach", "Reach"),
                                    Function.optional("repositories", "Repositories"),
                                    Function.optional("installation", "Installation"),
                                    Function.optional("revision", "Revision"),
                                    Function.optionalSince(1, "reachable", "Reachable")))
                    .withSignatures(
                            Signature.of(
                                    "Profile",
                                    "api: string, token: ?string, login: string",
                                    "login: string, name: ?string, email: ?string"),
                            Signature.of(
                                    "Keys",
                                    "api: string, token: ?string, login: string, kind: (authentication, signing)",
                                    "keys: []string"),
                            Signature.of(
                                    "Membership",
                                    "api: string, token: string, organization: string, login: ?string",
                                    "role: (owner, member, none)"),
                            Signature.of(
                                    "Reach",
                                    "api: string, token: string, organization: string, repository: string",
                                    "reach: []TokenReach"),
                            Signature.of(
                                    "Repositories",
                                    "api: string, token: string, organization: string, cursor: ?string",
                                    "repositories: []Repository, cursor: ?string"),
                            Signature.of(
                                    "Installation",
                                    "api: string, token: string",
                                    "seesRepositories: bool"),
                            Signature.of(
                                    "Revision",
                                    "api: string, token: string, repository: string",
                                    "commit: ?string"),
                            Signature.of(
                                    "Reachable",
                                    "api: string, token: string, search: ?string, cursor: ?string",
                                    "repositories: []ReachableRepository, cursor: ?string"))
                    .withDeclarations(
                            Declaration.type(
                                    "TokenReach",
                                    "need: (members, administration, contents, workflows), permission: string, state: (ready, missing, unknown)"),
                            Declaration.type("Repository", "name: string, originalUrl: ?string"),
                            Declaration.type(
                                    "ReachableRepository",
                                    "fullName: string, https: string, ssh: ?string, defaultBranch: ?string, private: bool, push: ?bool"),
                            Declaration.error("RateLimited", "retryAfter: int"),
                            Declaration.error("CredentialRefused", ""),
                            Declaration.error("NoSuchAccount", ""),
                            Declaration.error("NoSuchOrganization", ""),
                            Declaration.error("NoSuchRepository", ""),
                            Declaration.error("Unreachable", ""),
                            Declaration.error("NotSupported", "function: string"),
                            Declaration.error("Failed", "message: string"));

    /** The administration service, version 1: deploy keys and repositories written with a token. */
    public static final ServiceContract ADMIN =
            new ServiceContract(
                            "admin",
                            "Admin",
                            1,
                            List.of(
                                    Function.optional(
                                            "deploy-keys",
                                            "DeployKeys",
                                            "AddDeployKey",
                                            "RemoveDeployKey"),
                                    Function.optional("repository-create", "CreateRepository")))
                    .withSignatures(
                            Signature.of(
                                    "DeployKeys",
                                    "api: string, token: string, repository: string",
                                    "keys: []DeployKey"),
                            Signature.of(
                                    "AddDeployKey",
                                    "api: string, token: string, repository: string, title: string, key: string, readOnly: bool",
                                    "id: string, added: bool"),
                            Signature.of(
                                    "RemoveDeployKey",
                                    "api: string, token: string, repository: string, id: string",
                                    ""),
                            Signature.of(
                                    "CreateRepository",
                                    "api: string, token: string, organization: string, name: string, private: bool",
                                    "url: string, created: bool"))
                    .withDeclarations(
                            Declaration.type(
                                    "DeployKey",
                                    "id: string, title: string, key: string, readOnly: bool"),
                            Declaration.error("RateLimited", "retryAfter: int"),
                            Declaration.error("CredentialRefused", ""),
                            Declaration.error("NoSuchOrganization", ""),
                            Declaration.error("NoSuchRepository", ""),
                            Declaration.error("Unreachable", ""),
                            Declaration.error("WriteOutcomeUnknown", ""),
                            Declaration.error("NotSupported", "function: string"),
                            Declaration.error("Failed", "message: string"));

    /**
     * The services Porelo itself holds an adapter's describe to, in a fixed order: a service an
     * adapter describes that is not among them is checked for its shape alone.
     */
    public static final List<ServiceContract> KNOWN = List.of(REVIEW, BUILD, DIRECTORY, ADMIN);

    /**
     * Every contract Porelo holds an installed adapter's describe to when it looks one up: the
     * forge services' and the message filter's.
     */
    static final List<ServiceContract> HELD =
            List.of(REVIEW, BUILD, DIRECTORY, ADMIN, FilterContract.FILTER);

    /** The name of Porelo's built-in adapter for git, which has no executable. */
    public static final String BUILT_IN_GIT = "git";

    /**
     * Porelo's own git: one service {@code git} fetching and pushing with a token, an ssh key or a
     * login and password, at whatever address a project names; its {@code admin} function is the
     * organization owner's token for the forge's administration, which is not a fetch or a push.
     */
    public static final AdapterDescription GIT =
            new AdapterDescription(
                    BUILT_IN_GIT,
                    List.of(
                            new AdapterDescription.Service(
                                    "git",
                                    "Git",
                                    1,
                                    List.of("fetch", "push", "admin"),
                                    List.of("token", "ssh-key", "basic"))),
                    List.of());

    /** The name of Porelo's built-in adapter for package repositories, which has no executable. */
    public static final String BUILT_IN_PACKAGES = "packages";

    /**
     * Porelo's own package repositories: one service {@code packages} reading, with GET and HEAD,
     * under the address and path a credential is recorded for, with a login and password, a bearer
     * token or a header of its own.
     */
    public static final AdapterDescription PACKAGES =
            new AdapterDescription(
                    BUILT_IN_PACKAGES,
                    List.of(
                            new AdapterDescription.Service(
                                    "packages",
                                    "Packages",
                                    1,
                                    List.of("read"),
                                    List.of("basic", "bearer", "header"))),
                    List.of());

    private ForgeContracts() {
        throw new UnsupportedOperationException("Constants");
    }
}
