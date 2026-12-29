package org.fuin.porelo.app.task;

import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.app.account.AgentPublicKeys;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.GitCredentialNames;
import org.fuin.porelo.app.account.NeedCredentials;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.certify.AgentCertifier;
import org.fuin.porelo.app.messaging.HostPerson;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.core.credential.NoCredential;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.ServiceInstance;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.jspecify.annotations.Nullable;

/**
 * What a start needs of the person before anything is made: for an online one the key that
 * certifies it and what pushes to its forge, for one at a pull request what reads there.
 *
 * <p>It reads this machine's records and the person's SSH agent, never the network and no secret.
 */
public final class StartNeeds {

    /** What a forge credential is needed for. */
    public enum Need {

        /** Every push of an online task goes on to its forge. */
        PUSH,

        /** A task at a pull request reads it and answers there. */
        REVIEW
    }

    /** Refuses a start that lacks one of them, naming the one command that helps. */
    public static final class Missing extends ProjectException {

        private static final long serialVersionUID = 1L;

        private final @Nullable Need need;

        private final String address;

        private final transient List<String> command;

        Missing(
                final String said,
                final @Nullable Need need,
                final String address,
                final List<String> command) {
            super(said);
            this.need = need;
            this.address = address;
            this.command = List.copyOf(command);
        }

        /**
         * Returns what the missing forge credential is for.
         *
         * @return It, or {@code null} when the key that certifies the task is missing.
         */
        public @Nullable Need need() {
            return need;
        }

        /**
         * Returns the forge's address.
         *
         * @return It, without a credential; "" for a missing key.
         */
        public String address() {
            return address;
        }

        /**
         * Returns the command that helps, as arguments.
         *
         * @return It; no secret is among them.
         */
        public List<String> command() {
            return command;
        }

        /**
         * Returns the reason the start ends with.
         *
         * @return It.
         */
        public StartRefusal reason() {
            return need == null
                    ? StartRefusal.CERTIFICATION_REFUSED
                    : StartRefusal.CREDENTIAL_REFUSED;
        }
    }

    /** What the check asks of the machine; a test hands it its own. */
    interface Parts {

        /** Whether tasks here are certified from the person's own computer, as on a host. */
        boolean certifiedElsewhere();

        /** The person's agent, or {@code null} when none is named. */
        @Nullable Path agent();

        /** Whether an agent holds a key that certifies a task. */
        boolean certifies(Path agent);

        /** Whether the agent holds any key at all. */
        boolean holdsAnother();

        /** The person's home. */
        Path home();

        /** Finds a credential by what it is for. */
        NeedCredentials credentials();

        /** The installed forge adapters. */
        List<ForgeAdapters.Described> adapters();

        /** Returns a machine's. */
        static Parts of(final PoreloContext context) {
            return new Parts() {
                @Override
                public boolean certifiedElsewhere() {
                    try {
                        return new HostPerson(context).present();
                    } catch (final HostPerson.Refused ex) {
                        // The launch refuses a machine whose kind cannot be read, in its words.
                        return true;
                    }
                }

                @Override
                public @Nullable Path agent() {
                    final String socket = context.environment().apply("SSH_AUTH_SOCK");
                    return socket == null || socket.isBlank() ? null : Path.of(socket);
                }

                @Override
                public boolean certifies(final Path agent) {
                    return AgentCertifier.held(agent, null, context.limits()) != null;
                }

                @Override
                public boolean holdsAnother() {
                    try {
                        return !AgentPublicKeys.all(context.runner(), context.environment())
                                .isEmpty();
                    } catch (final CredentialException
                            | org.fuin.porelo.core.process.CommandException ex) {
                        org.fuin.porelo.core.process.CalledOff.passOn(ex);
                        // Only the refusal's words depend on it.
                        return false;
                    }
                }

                @Override
                public Path home() {
                    return context.paths().xdg().home();
                }

                @Override
                public NeedCredentials credentials() {
                    return new NeedCredentials(context);
                }

                @Override
                public List<ForgeAdapters.Described> adapters() {
                    return ForgeAdapters.of(context)
                            .described(context.limits().machines(java.time.Duration.ofSeconds(10)));
                }
            };
        }
    }

    private final Parts parts;

    StartNeeds(final Parts parts) {
        this.parts = Objects.requireNonNull(parts, "parts");
    }

    /**
     * Returns a machine's check.
     *
     * @param context The machine.
     * @return It.
     */
    public static StartNeeds of(final PoreloContext context) {
        return new StartNeeds(Parts.of(context));
    }

    /**
     * Refuses an online start whose task nobody could certify, or whose pushes no credential
     * answers. A key that certifies also opens a forge over ssh, so only one over https is asked
     * for a credential, and a folder of this machine for none.
     *
     * @param address The address its pushes go on to.
     * @throws Missing Naming the key first.
     */
    public void refuseOnline(final String address) {
        refuseUncertified();
        if (GitCredentialNames.kindOf(address) != GitCredentialNames.Kind.TOKEN) {
            return;
        }
        final NeedCredentials credentials = parts.credentials();
        try {
            if (credentials.git(address, "push") != null) {
                return;
            }
        } catch (final CredentialRefusal several) {
            // Some are there, and the push says which of them it cannot choose between.
            return;
        }
        Credential.Instance instance;
        try {
            final CredentialNeed need = credentials.gitNeed(address, "push");
            instance = need == null ? null : need.instance();
        } catch (final CredentialRefusal several) {
            instance = null;
        }
        if (instance == null) {
            instance = NeedCredentials.ownGit(address);
        }
        throw missing(
                Need.PUSH,
                "an online task pushes to its forge, and no credential here pushes to ",
                instance.adapter(),
                forgeOf(instance.prefix()),
                credentials);
    }

    /**
     * Refuses a start at a pull request whose forge no credential reads, or writes to as the task
     * may. A forge nobody here knows is left to the check of the place, which says so.
     *
     * @param url The pull request's address.
     * @param named The instance the project names for reviews, or {@code null}.
     * @param rights What the task may do there.
     * @throws Missing When none does.
     */
    public void refusePullRequest(
            final URI url, final @Nullable ServiceInstance named, final Set<Right> rights) {
        final NeedCredentials credentials = parts.credentials();
        for (final String function : functions(rights)) {
            try {
                credentials.review(url, function, named);
            } catch (final NoCredential none) {
                throw missing(
                        Need.REVIEW,
                        "read".equals(function)
                                ? "a task at a pull request reads it at its forge, and no"
                                        + " credential here reads reviews at "
                                : "this task may comment at its pull request, and no credential"
                                        + " here allows that ("
                                        + function
                                        + ") at ",
                        credentials.reviewInstance(url, named).adapter(),
                        credentials.reviewInstance(url, named).address(),
                        credentials);
            } catch (final CredentialException other) {
                // Several answer, or the place's check refuses it in its own words.
            }
        }
    }

    /** What the forge is asked for by a task with these rights, as its items are sent. */
    private static List<String> functions(final Set<Right> rights) {
        final List<String> asked = new java.util.ArrayList<>(List.of("read"));
        if (rights.contains(Right.OPEN_THREADS)) {
            asked.add("thread-open");
        }
        if (rights.contains(Right.REPLY)) {
            asked.add("comment");
        }
        if (rights.contains(Right.RESOLVE_THREADS)) {
            asked.add("thread-resolve");
        }
        return asked;
    }

    /**
     * Returns what a start's task may do: the rights the start names, else those an existing task
     * of that name recorded.
     *
     * @param named The rights the start names, or {@code null}.
     * @param recorded What the task recorded, or {@code null} for a new one.
     * @return The rights; none for a start at another's work that names none, which is refused.
     */
    static Set<Right> rights(
            final @Nullable Set<Right> named, final TaskBranch.@Nullable Recorded recorded) {
        return TaskParts.counted(named, recorded == null ? null : recorded.parts());
    }

    /**
     * Refuses a start at a pull request for what it lacks, in one order everywhere: the key, then
     * what pushes, then what reviews.
     *
     * @param context The machine.
     * @param projectFile The start's project file.
     * @param online Whether the start chose online.
     * @param repository The repository, for an online start.
     * @param url The pull request's address, or {@code null} for a start at none.
     * @param task The task's name, whose recorded rights count when the start names none.
     * @param rights The rights the start names, or {@code null}.
     * @throws Missing Naming the first thing missing.
     */
    public static void refuseAt(
            final PoreloContext context,
            final Path projectFile,
            final boolean online,
            final @Nullable String repository,
            final @Nullable String url,
            final String task,
            final @Nullable Set<Right> rights) {
        if (url == null) {
            return;
        }
        final URI address;
        final org.fuin.porelo.core.project.Project project;
        final StartNeeds needs = of(context);
        try {
            address = URI.create(url);
            project = context.projectReader().read(projectFile);
            if (online) {
                needs.refuseOnline(
                        org.fuin.porelo.app.model.OnlineStart.of(
                                        context, project.name(), repository)
                                .address());
            }
        } catch (final Missing missing) {
            throw missing;
        } catch (final ProjectException | IllegalArgumentException ex) {
            // Refused as itself by the checks every start goes through.
            return;
        }
        TaskBranch.Recorded recorded = null;
        if (rights == null) {
            try {
                recorded = TaskBranch.recorded(context, projectFile, task);
            } catch (final TaskBranch.Unreadable ex) {
                // The place's check refuses the start for it; what it needs in any case is asked.
                recorded = null;
            }
        }
        needs.refusePullRequest(address, project.reviews(), rights(rights, recorded));
    }

    /** Refuses a look for a pull request at a checkout's forge that no credential reads. */
    void refuseLookUp(final Path here, final org.fuin.porelo.core.process.CommandRunner runner) {
        final URI central;
        try {
            final Path top = org.fuin.porelo.core.process.LocalRepository.topLevel(runner, here);
            if (top == null) {
                return;
            }
            central = URI.create(org.fuin.porelo.app.model.OnlineStart.central(runner, top));
        } catch (final ProjectException | IllegalArgumentException ex) {
            // The look itself says what is wrong with the checkout or its address.
            return;
        }
        if ("https".equals(central.getScheme())) {
            // What the review may write is asked for by its start, at the pull request.
            refusePullRequest(central, null, Set.of());
        }
    }

    /** The forge's own address: one sign-in there pushes to each of its repositories. */
    private static String forgeOf(final String address) {
        final URI at = URI.create(address);
        final String authority = at.getRawAuthority();
        // Never a user or a token written into the address.
        return authority == null
                ? address
                : at.getScheme()
                        + "://"
                        + authority.substring(authority.lastIndexOf('@') + 1)
                        + "/";
    }

    /**
     * Refuses a start whose task nobody could certify.
     *
     * @throws Missing Naming the key.
     */
    public void refuseUncertified() {
        if (parts.certifiedElsewhere()) {
            return;
        }
        final Path agent = parts.agent();
        if (agent != null && parts.certifies(agent)) {
            return;
        }
        final Path key = parts.home().resolve(".ssh").resolve("id_ed25519");
        final List<String> command = AgentPublicKeys.adding(key);
        throw new Missing(
                "an online task's commits and comments go out at once, so they are signed with a key"
                        + " that your Ed25519 key certifies, and "
                        + (agent == null
                                ? "SSH_AUTH_SOCK names no SSH agent"
                                : parts.holdsAnother()
                                        ? "your SSH agent holds only keys of another kind, which"
                                                + " do not count"
                                        : "your SSH agent holds none")
                        + "; run "
                        + String.join(" ", command)
                        + " (or name your own Ed25519 key's file there) and start again",
                null,
                "",
                command);
    }

    private Missing missing(
            final Need need,
            final String said,
            final String adapter,
            final String address,
            final NeedCredentials credentials) {
        final List<String> command = command(adapter, address, credentials);
        return new Missing(
                said + address + "; run " + String.join(" ", command) + " and start again",
                need,
                address,
                command);
    }

    /** The adapter's own sign-in where it offers one, else storing a token made at the forge. */
    private List<String> command(
            final String adapter, final String address, final NeedCredentials credentials) {
        final String instance = adapter + "@" + address;
        final boolean signsIn =
                parts.adapters().stream()
                        .filter(each -> each.name().equals(adapter))
                        .map(ForgeAdapters.Described::description)
                        .filter(Objects::nonNull)
                        .anyMatch(each -> each.serves("review", "sign-in"));
        return signsIn
                ? List.of("porelo", "credentials", "sign-in", "--instance", instance)
                : List.of(
                        "porelo",
                        "credentials",
                        "declare",
                        "--id",
                        unused(address, credentials),
                        "--instance",
                        instance,
                        "--holder",
                        "PERSON",
                        "--kind",
                        "token");
    }

    /** An id no record has, since the same one again would replace it. */
    private static String unused(final String address, final NeedCredentials credentials) {
        final String host = Objects.requireNonNullElse(URI.create(address).getHost(), "");
        final String plain =
                ("at-" + host.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-"))
                        .replaceAll("-+$", "");
        final String id = plain.length() > 58 ? plain.substring(0, 58) : plain;
        if (!credentials.holds(id)) {
            return id;
        }
        int next = 2;
        while (credentials.holds(id + "-" + next)) {
            next++;
        }
        return id + "-" + next;
    }
}
