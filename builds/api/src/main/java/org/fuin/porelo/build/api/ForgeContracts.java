package org.fuin.porelo.build.api;

import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.ServiceContract;
import org.fuin.porelo.wire.adapter.ServiceContract.Function;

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
                            Function.mandatory("read", "PullRequest", "PullRequestOf", "Comments"),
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
                            Function.optional("fork", "Fork")));

    /** The build service, version 3. */
    public static final ServiceContract BUILD =
            new ServiceContract(
                    "build",
                    "Build",
                    3,
                    List.of(
                            Function.mandatory("read-status", "Head", "Build"),
                            Function.optional("read-log", "Build")));

    /** The directory service, version 1: reads about accounts, keys and repositories. */
    public static final ServiceContract DIRECTORY =
            new ServiceContract(
                    "directory",
                    "Directory",
                    1,
                    List.of(
                            Function.optional("profile", "Profile"),
                            Function.optional("keys", "Keys"),
                            Function.optional("membership", "Membership"),
                            Function.optional("reach", "Reach"),
                            Function.optional("repositories", "Repositories"),
                            Function.optional("installation", "Installation"),
                            Function.optional("revision", "Revision")));

    /** The administration service, version 1: deploy keys and repositories written with a token. */
    public static final ServiceContract ADMIN =
            new ServiceContract(
                    "admin",
                    "Admin",
                    1,
                    List.of(
                            Function.optional(
                                    "deploy-keys", "DeployKeys", "AddDeployKey", "RemoveDeployKey"),
                            Function.optional("repository-create", "CreateRepository")));

    /**
     * The issues service, version 1: an issue tracker's issues read, created, edited and commented
     * on, and a scope's board read and written.
     */
    public static final ServiceContract ISSUES =
            new ServiceContract(
                    "issues",
                    "Issues",
                    1,
                    List.of(
                            Function.mandatory("read", "Issue"),
                            Function.optional("create", "Create"),
                            Function.optional("edit", "Edit"),
                            Function.optional("comment", "Comment", "Comments"),
                            Function.optional("board", "Board", "BoardWrite"),
                            Function.optional("labels", "Labels", "AddLabel"),
                            Function.optional("label-edit", "DeleteLabel", "UpdateLabel"),
                            Function.optional("account", "Account"),
                            Function.optional("sign-in", "SignIn")));

    /** The services a forge adapter's executable may describe, in a fixed order. */
    public static final List<ServiceContract> KNOWN =
            List.of(REVIEW, BUILD, DIRECTORY, ADMIN, ISSUES);

    /** The name of Porelo's built-in adapter for git, which has no executable. */
    public static final String BUILT_IN_GIT = "git";

    /**
     * Porelo's own git: one service {@code git} fetching and pushing with a token, an ssh key or a
     * login and password, at whatever address a project names.
     */
    public static final AdapterDescription GIT =
            new AdapterDescription(
                    BUILT_IN_GIT,
                    List.of(
                            new AdapterDescription.Service(
                                    "git",
                                    "Git",
                                    1,
                                    List.of("fetch", "push"),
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
