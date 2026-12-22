package org.fuin.porelo.build.api;

import java.util.List;
import org.fuin.porelo.contracts.adapter.admin.AdminContract;
import org.fuin.porelo.contracts.adapter.build.BuildContract;
import org.fuin.porelo.contracts.adapter.directory.DirectoryContract;
import org.fuin.porelo.contracts.adapter.review.ReviewContract;
import org.fuin.porelo.contracts.base.Contract;
import org.fuin.porelo.contracts.messaging.filter.FilterContract;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/**
 * The services a forge adapter may describe, and Porelo's own git, as data: which functions each
 * contract knows, which of them are mandatory and which methods each covers.
 */
public final class ForgeContracts {

    /** The review service. */
    public static final Contract REVIEW = ReviewContract.CONTRACT;

    /** The build service. */
    public static final Contract BUILD = BuildContract.CONTRACT;

    /** The directory service. */
    public static final Contract DIRECTORY = DirectoryContract.CONTRACT;

    /** The administration service. */
    public static final Contract ADMIN = AdminContract.CONTRACT;

    /**
     * The services Porelo itself holds an adapter's describe to, in a fixed order: a service an
     * adapter describes that is not among them is checked for its shape alone.
     */
    public static final List<Contract> KNOWN = List.of(REVIEW, BUILD, DIRECTORY, ADMIN);

    /**
     * Every contract Porelo holds an installed adapter's describe to when it looks one up: the
     * forge services' and the message filter's.
     */
    static final List<Contract> HELD =
            List.of(REVIEW, BUILD, DIRECTORY, ADMIN, FilterContract.CONTRACT);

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
