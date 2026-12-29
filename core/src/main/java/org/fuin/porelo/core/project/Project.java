package org.fuin.porelo.core.project;

/**
 * A project a task can run against.
 *
 * @param name Short name, used for container and image names.
 * @param shortName Optional container spelling, independent of the project identity.
 * @param description Human-readable description, may be empty.
 * @param securityClass How much the agent is trusted with the outside world.
 * @param baseImage Container image the task image is built from.
 * @param imageSnippet Extra container-build lines the operator wants in the image, or {@code null}.
 *     This is how additional tooling gets into a box.
 * @param upstream Repository the work ultimately belongs to, or {@code null}. Required by an {@link
 *     SecurityClass#ONLINE} project, where the agent pushes to it directly; for the other classes
 *     it is only where an approved push is forwarded.
 * @param limits What a task may consume.
 * @param egress What the project's own tooling may reach.
 * @param mail The peers its tasks may address.
 * @param repositories The work repositories it names, in the order the file names them. Empty for a
 *     project that has only its own, which is what a project still being planned looks like. Its
 *     own repository is not in here - see {@link #ownRepository()}.
 * @param credentials What every task of the project holds beyond its agent's own credential: a
 *     vault entry's name to the destination it is for, in the order the file names them. A run may
 *     add to these and never withdraw one. Anyone who can start a task in the project can use them.
 * @param builds Where the project's builds are read, or {@code null}.
 * @param imageVariant The repository whose own image this project's copy carries, or {@code null}
 *     for the project's image; it names the image apart, so two repositories' images never replace
 *     each other.
 * @param parameters The values a task of it may be started with.
 * @param nickname The name the agent of its own repository goes by, or {@code null} for none, with
 *     the rules of {@link Repository#nickname()}.
 * @param branch How a task's branch at the forge is named, for its own repository and every
 *     repository that names no scheme of its own; {@code null} when the file has no {@code branch}
 *     block, which names it {@code porelo/<task>}.
 * @param baseBranch Starting branch when no caller checkout or explicit branch is given.
 * @param review Whether a merge in its own repository needs another person's approval.
 * @param imageEnv Variables the project's own image sets, in the order written; empty when it sets
 *     none. A repository's own file names an image of its own, taken whole instead.
 * @param providers The model each provider's tasks run on unless their start names another, by the
 *     provider's name; empty when the file names none.
 * @param toolRepositories The repositories its build tools reach, in the order written; empty when
 *     the file declares none.
 * @param extensions The block the file keeps for each ecosystem adapter, by the adapter's name,
 *     which Porelo passes on and never reads; empty when it keeps none.
 * @param secrets What a start does about a credential found in the workspace: {@value
 *     #SECRETS_WARN}, the default, says it and goes on; {@value #SECRETS_REFUSE} ends the start.
 * @param git The instance its repositories are fetched and pushed at, or {@code null} for the one
 *     whose adapter hosts git at their upstream.
 * @param reviews The instance its pull requests are reviewed at, or {@code null} for the one whose
 *     adapter hosts git at their upstream.
 * @param commits The trailers every commit of a task carries; {@link CommitTrailers#NONE} for none.
 * @param mcpServers The MCP servers outside of Porelo a task reaches through the gateway, each name
 *     with the destination it is for, in the order the file names them. A name is the vault entry
 *     where the server takes a key.
 * @param runtime Whose kernel its tasks run on; {@link TaskRuntime#STANDARD} unless the file says
 *     otherwise.
 * @param containerImages The images a build in a task may start containers from, each a full
 *     reference, in the order written; empty when none may be started.
 * @param view The virtual screen each of its tasks has, or {@code null} when the file asks for
 *     none.
 */
public record Project(
        String name,
        String description,
        SecurityClass securityClass,
        String baseImage,
        @org.jspecify.annotations.Nullable String imageSnippet,
        @org.jspecify.annotations.Nullable String upstream,
        Limits limits,
        Egress egress,
        java.util.@org.jspecify.annotations.Nullable List<String> packageSources,
        Mail mail,
        java.util.List<Repository> repositories,
        java.util.Map<String, String> credentials,
        @org.jspecify.annotations.Nullable Builds builds,
        @org.jspecify.annotations.Nullable String imageVariant,
        Parameters parameters,
        @org.jspecify.annotations.Nullable String nickname,
        @org.jspecify.annotations.Nullable BranchScheme branch,
        String review,
        java.util.Map<String, String> imageEnv,
        @org.jspecify.annotations.Nullable String baseBranch,
        java.util.Map<String, ModelDefault> providers,
        @org.jspecify.annotations.Nullable String shortName,
        java.util.List<ToolRepository> toolRepositories,
        java.util.Map<String, java.util.Map<String, Object>> extensions,
        String secrets,
        @org.jspecify.annotations.Nullable ServiceInstance git,
        @org.jspecify.annotations.Nullable ServiceInstance reviews,
        CommitTrailers commits,
        java.util.Map<String, String> mcpServers,
        TaskRuntime runtime,
        java.util.List<String> containerImages,
        @org.jspecify.annotations.Nullable View view) {

    /** A credential found in the workspace is said, and the start goes on. */
    public static final String SECRETS_WARN = "warn";

    /** A credential found in the workspace ends the start. */
    public static final String SECRETS_REFUSE = "refuse";

    /** What {@code secrets} may say. */
    public static final java.util.List<String> SECRETS =
            java.util.List.of(SECRETS_WARN, SECRETS_REFUSE);

    /**
     * Says whether a credential found in the workspace ends the start.
     *
     * @return {@code true} under {@value #SECRETS_REFUSE}.
     */
    public boolean refusesSecrets() {
        return SECRETS_REFUSE.equals(secrets);
    }

    /**
     * Where Ubuntu archives fetch from when a project names nothing; other archives keep their
     * URIs.
     *
     * <p>One entry, not a list: the image build's fallback mirrors wait until an update fails
     * outright, one at a time (the runtime's {@code Containerfile}). Measured on 2026-09-11 from a
     * rented machine of the kind the build actually runs on, pulling a 19 MB package index while
     * Ubuntu's archive was disrupted:
     *
     * <pre>
     * azure.archive.ubuntu.com   19.3 MB in  0.08s   230 MB/s
     * de.archive.ubuntu.com      19.3 MB in  0.23s    83 MB/s
     * archive.ubuntu.com          2.2 MB in 60.00s    37 kB/s   (timed out)
     * </pre>
     *
     * <strong>Why no second URI.</strong> apt spreads its requests over the URIs it is given rather
     * than holding the second in reserve, so a slow mirror beside a fast one drags the whole update
     * down to its speed. Measured on the same machine, same minute:
     *
     * <pre>
     * both mirrors   apt-get update  65.2 MB in 4m03s   whole build 4m16s
     * azure alone    apt-get update  32.6 MB in    1s   pull, update and install in 8s
     * </pre>
     *
     * The halved volume is the proof of the mechanism: with two URIs apt fetched the indices from
     * both, and the slower one set the pace. A second source is insurance only if the first fails
     * outright; against one that is merely crawling it is a tax on every build. Somebody whose
     * network prefers a different mirror says so with build.package_sources.
     *
     * <p><strong>Latency is the wrong measure here, and choosing on it was a mistake once
     * already.</strong> These mirrors answer a small Release file in well under a second even when
     * they cannot deliver an index at any useful rate; archive.ubuntu.com served the Release file
     * in 8s and the index at 37 kB/s. What an image build spends its time on is 65 MB of indices.
     *
     * <p><strong>http, not https, and that is not an oversight.</strong> This mirror serves no TLS
     * - https against it times out rather than refusing, so a default written with the wrong scheme
     * would put a source into every image that never answers. apt takes its integrity from the
     * signed Release file rather than from the transport, which is why every Ubuntu mirror is plain
     * http. Measured: https to the same host, HTTP 000 after 25s.
     */
    public static final java.util.List<String> DEFAULT_PACKAGE_SOURCES =
            java.util.List.of("http://azure.archive.ubuntu.com/ubuntu/");

    /**
     * Constructor with all data.
     *
     * @param name Short name, used for container and image names.
     * @param description Human-readable description, may be empty.
     * @param securityClass How much the agent is trusted with the outside world.
     * @param baseImage Container image the task image is built from.
     * @param imageSnippet Extra container-build lines, or {@code null}.
     */
    /**
     * Returns where apt should fetch from, declared or default.
     *
     * @return Never empty.
     */
    public java.util.List<String> effectivePackageSources() {
        return packageSources == null ? DEFAULT_PACKAGE_SOURCES : packageSources;
    }

    /**
     * Tells whether the project named its own sources.
     *
     * <p>Apart from the default so that a base image with no apt can be refused for a project that
     * asked for something, and left alone for one that asked for nothing.
     *
     * @return {@code true} when 'build.package_sources' was written.
     */
    public boolean declaresPackageSources() {
        return packageSources != null;
    }

    /**
     * Returns how a task's branch is named on a repository: its own scheme, or the project's.
     *
     * @param repository The repository's name; the project's own name for its own repository.
     * @return The scheme.
     */
    public BranchScheme branchScheme(String repository) {
        for (final Repository each : repositories) {
            if (each.name().equals(repository) && each.branch() != null) {
                return each.branch();
            }
        }
        return branch == null ? BranchScheme.DEFAULT : branch;
    }

    /**
     * Says whether the file names how a task's branch on a repository is named: a {@code branch}
     * block of the repository's or the project's, even one that says what the default says.
     *
     * @param repository The repository's name; the project's own name for its own repository.
     * @return {@code true} when a block was written.
     */
    public boolean declaresBranch(String repository) {
        for (final Repository each : repositories) {
            if (each.name().equals(repository) && each.branch() != null) {
                return true;
            }
        }
        return branch != null;
    }

    public Project {
        toolRepositories =
                toolRepositories == null
                        ? java.util.List.of()
                        : java.util.List.copyOf(toolRepositories);
        extensions =
                extensions == null
                        ? java.util.Map.of()
                        : java.util.Collections.unmodifiableMap(
                                new java.util.LinkedHashMap<>(extensions));
        ShortName.refusal(shortName)
                .ifPresent(
                        reason -> {
                            throw new ProjectException("project.short: " + reason);
                        });
        secrets = secrets == null ? SECRETS_WARN : secrets;
        if (!SECRETS.contains(secrets)) {
            throw new ProjectException(
                    "'project.secrets' is warn or refuse, not '"
                            + secrets.replaceAll("\\p{Cntrl}", "?")
                            + "'");
        }
        runtime = runtime == null ? TaskRuntime.STANDARD : runtime;
        containerImages =
                containerImages == null
                        ? java.util.List.of()
                        : java.util.List.copyOf(containerImages);
        for (final String image : containerImages) {
            if (!ContainerImage.isReference(image)) {
                throw new ProjectException(
                        "'containers.images' names no full image reference: '"
                                + image.replaceAll("\\p{Cntrl}", "?")
                                + "'");
            }
        }
        parameters = parameters == null ? Parameters.none() : parameters;
        commits = commits == null ? CommitTrailers.NONE : commits;
        providers =
                providers == null
                        ? java.util.Map.of()
                        : java.util.Collections.unmodifiableMap(
                                new java.util.LinkedHashMap<>(providers));
        imageEnv =
                imageEnv == null
                        ? java.util.Map.of()
                        : java.util.Collections.unmodifiableMap(
                                new java.util.LinkedHashMap<>(imageEnv));
        if (nickname != null && !nickname.matches(Repository.NICKNAME_PATTERN)) {
            throw new ProjectException(
                    "'project.nickname' is '"
                            + nickname.replaceAll("\\p{Cntrl}", "?")
                            + "'; "
                            + Repository.NICKNAME_RULE);
        }
        if (name.isBlank()) {
            throw new ProjectException("The project name is required");
        }
        if (!name.matches(NAME_PATTERN)) {
            // The name ends up in image tags, container names and nftables set names, all of which
            // are stricter than YAML. Rejecting here beats a confusing failure three layers down.
            throw new ProjectException(
                    "Invalid project name '"
                            + name
                            + "', expected lower-case letters, digits and hyphens");
        }
        if (baseImage.isBlank()) {
            throw new ProjectException("The base image is required");
        }
        credentials =
                java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(credentials));
        for (final java.util.Map.Entry<String, String> credential : credentials.entrySet()) {
            if (!CredentialName.allowed(credential.getKey())
                    || !credential.getValue().matches("[a-z0-9][a-z0-9-]{0,30}")) {
                throw new ProjectException(
                        "Project '"
                                + name
                                + "': credential '"
                                + credential.getKey()
                                + "' for '"
                                + credential.getValue()
                                + "' - both are names: lower-case letters, digits and hyphens");
            }
        }
        for (final java.util.List<String> pair : CredentialName.clashes(credentials.keySet())) {
            throw new ProjectException(
                    "Project '"
                            + name
                            + "': credentials '"
                            + pair.get(0)
                            + "' and '"
                            + pair.get(1)
                            + "' become one variable in a task; rename one of them");
        }
        mcpServers =
                java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(mcpServers));
        final String servers = McpServerNames.refusal(credentials.keySet(), mcpServers);
        if (servers != null) {
            throw new ProjectException("Project '" + name + "': " + servers);
        }
        if (securityClass == SecurityClass.OFFLINE && !mcpServers.isEmpty()) {
            throw new ProjectException(
                    "Project '"
                            + name
                            + "' is offline, so it can name no MCP servers. Remove the"
                            + " 'mcp_servers' section or raise the security class.");
        }
        if (securityClass == SecurityClass.OFFLINE && !credentials.isEmpty()) {
            // The broker would reach the destination for the task, and an offline project reaches
            // nothing.
            throw new ProjectException(
                    "Project '"
                            + name
                            + "' is offline, so it can declare no"
                            + " credentials. Remove the 'credentials' section or raise the security class.");
        }
        if (securityClass == SecurityClass.OFFLINE
                && (!egress.sets().isEmpty()
                        || !egress.domains().isEmpty()
                        || !egress.refused().isEmpty())) {
            // Said rather than ignored. An offline project whose declaration were quietly dropped
            // would look configured and behave as though it were not, which is the failure this
            // whole area exists to avoid.
            throw new ProjectException(
                    "Project '"
                            + name
                            + "' is offline, so it can declare no"
                            + " egress beyond this host. Remove 'egress.sets', 'egress.domains' and"
                            + " 'egress.refused' or raise the security class; 'egress.host_services' is allowed.");
        }
        if (securityClass == SecurityClass.OFFLINE && upstream != null && !upstream.isBlank()) {
            // The host cloned the mirror from it on the first start, so offline meant "offline
            // after the first start". An offline project never connects: its repository comes in as
            // a file.
            throw new ProjectException(
                    "Project '"
                            + name
                            + "' is offline, so it names no upstream: nothing connects"
                            + " out for it, not even the host. Remove 'upstream' and bring the repository in as a file with"
                            + " 'porelo gate restore', or start from a checkout of it on this machine.");
        }
        if (securityClass == SecurityClass.OFFLINE && repositories != null) {
            for (final Repository repository : repositories) {
                if (repository.upstream() != null && !repository.upstream().isBlank()) {
                    throw new ProjectException(
                            "Project '"
                                    + name
                                    + "' is offline, so its repository '"
                                    + repository.name()
                                    + "' names no upstream either. Remove its 'upstream' and bring it"
                                    + " in as a file with 'porelo gate restore'.");
                }
            }
        }
        if (runtime == TaskRuntime.GVISOR && securityClass != SecurityClass.OFFLINE) {
            throw new ProjectException(
                    "Project '"
                            + name
                            + "' is "
                            + securityClass.name().toLowerCase(java.util.Locale.ROOT)
                            + ", so its tasks cannot run under gvisor: that needs the class"
                            + " offline. Remove 'project.runtime' or make the project offline.");
        }
        if (securityClass == SecurityClass.ONLINE && (upstream == null || upstream.isBlank())) {
            // An online project puts the agent's remote at the upstream itself, so without one
            // there is nothing for it to clone from and the class means nothing. Refused here
            // rather than at clone time, inside a container, where the failure is a git error.
            throw new ProjectException("Project '" + name + "' is online, so it needs an upstream");
        }
        if (packageSources != null && packageSources.isEmpty()) {
            // An empty list is not "use the default" - it is a project that named sources and named
            // none, which would silently leave the base image's own and read as configured.
            throw new ProjectException(
                    "Project '"
                            + name
                            + "' declares 'build.package_sources'"
                            + " with nothing in it. Remove the key to use the default.");
        }
        for (final String source :
                packageSources == null ? java.util.List.<String>of() : packageSources) {
            if (!source.startsWith("http://") && !source.startsWith("https://")) {
                // Refused here rather than inside a container, where it is an apt parse error in a
                // file nobody wrote by hand.
                throw new ProjectException(
                        "Project '"
                                + name
                                + "': package source '"
                                + source
                                + "' is not an http or https URL");
            }
        }
        packageSources = packageSources == null ? null : java.util.List.copyOf(packageSources);
        repositories =
                repositories == null ? java.util.List.of() : java.util.List.copyOf(repositories);
        final java.util.Set<String> named = new java.util.LinkedHashSet<>();
        for (final Repository repository : repositories) {
            if (repository.name().equals(name)) {
                // That name is already taken by the project's own repository, and a project where
                // one name meant two repositories would hand a task the wrong mirror without ever
                // saying so.
                throw new ProjectException(
                        "project.name '"
                                + name
                                + "' is also the name of a repository this file names, and they"
                                + " must differ. For a project of this one repository, write"
                                + " project.name as '"
                                + name
                                + "-project', for example; in a project already in use, rename"
                                + " that repository instead.");
            }
            if (!named.add(repository.name())) {
                throw new ProjectException(
                        "Project '"
                                + name
                                + "' names the repository '"
                                + repository.name()
                                + "' twice");
            }
            if (securityClass == SecurityClass.ONLINE && !repository.hasUpstream()) {
                // Online means the agent's own remote is the upstream, so a repository without one
                // is a repository nothing can be cloned from. Refused here rather than inside a
                // container, where it is a git error against an empty address.
                throw new ProjectException(
                        "Project '"
                                + name
                                + "' is online, so its repository '"
                                + repository.name()
                                + "' needs an upstream");
            }
        }
    }

    /**
     * Returns the project's own repository - where {@code project.yml} and the planning live.
     *
     * <p>It is named after the project, which is why a declared repository may not take that name.
     * It is worked in only when the file names no other repository; see {@link
     * #workRepositories()}.
     *
     * @return Never {@code null}. Every project has one.
     */
    public Repository ownRepository() {
        return new Repository(name, upstream, description, null, nickname);
    }

    /**
     * Returns every repository a task may be started for, the project's own first.
     *
     * @return At least one entry.
     */
    public java.util.List<Repository> allRepositories() {
        final java.util.List<Repository> all = new java.util.ArrayList<>();
        all.add(ownRepository());
        all.addAll(repositories);
        return java.util.List.copyOf(all);
    }

    /**
     * Returns this project with other repositories, as a machine reaches them.
     *
     * @param each The repositories.
     * @return The project.
     */
    public Project withRepositories(final java.util.List<Repository> each) {
        return toBuilder().repositories(each).build();
    }

    /**
     * Returns this project with another egress, as a run that may reach less is started with.
     *
     * @param each The egress.
     * @return The project.
     */
    public Project withEgress(final Egress each) {
        return toBuilder().egress(each).build();
    }

    /**
     * Returns this project with other providers' models, as a repository's own file names them.
     *
     * @param each The models by provider.
     * @return The project.
     */
    public Project withProviders(final java.util.Map<String, ModelDefault> each) {
        return toBuilder().providers(each).build();
    }

    /**
     * Returns the repositories work happens in: the ones the file names, or the project's own when
     * it names none.
     *
     * <p>A project that names repositories keeps its own for its file and its planning, and no task
     * is started there - that repository's content decides what every task may reach.
     *
     * @return At least one entry.
     */
    public java.util.List<Repository> workRepositories() {
        return repositories.isEmpty() ? java.util.List.of(ownRepository()) : repositories;
    }

    /**
     * Returns the names of the repositories work happens in, in the order they are offered.
     *
     * @return At least one name.
     */
    public java.util.List<String> workRepositoryNames() {
        return workRepositories().stream().map(Repository::name).toList();
    }

    /**
     * Returns the repository of one name.
     *
     * @param repository As a person named it.
     * @return The repository, or {@code null} when this project has none of that name.
     */
    public @org.jspecify.annotations.Nullable Repository repository(final String repository) {
        return allRepositories().stream()
                .filter(each -> each.name().equals(repository))
                .findFirst()
                .orElse(null);
    }

    /**
     * Returns the names a task may be started for, in the order they are offered.
     *
     * <p>What a refusal prints when nobody said which repository the work is for.
     *
     * @return At least one name.
     */
    public java.util.List<String> repositoryNames() {
        return allRepositories().stream().map(Repository::name).toList();
    }

    /**
     * Returns the operator's own build lines, split into lines.
     *
     * @return Lines, empty when the project adds nothing.
     */
    public java.util.List<String> imageSnippetLines() {
        return imageSnippet == null
                ? java.util.List.of()
                : imageSnippet.lines().map(String::stripTrailing).toList();
    }

    /**
     * Returns the name of the image built for this project.
     *
     * @return Image name without a tag.
     */
    public String imageName() {
        return "porelo/" + imageKey();
    }

    /**
     * Returns what names this project's image apart: the project's name, or for a repository's own
     * image the project's and the repository's. Its build directory and lock are named by it too,
     * so two repositories' images are built apart.
     *
     * @return The image's name without {@code porelo/}.
     */
    public String imageKey() {
        return name + (imageVariant == null ? "" : IMAGE_VARIANT + imageVariant);
    }

    /**
     * Between a project's name and a repository's in the name of the repository's own image. An
     * underscore, because neither name may hold one: a dash would make {@code a--b} either the
     * project {@code a--b} or the repository {@code b} of {@code a}.
     */
    public static final String IMAGE_VARIANT = "_";

    /** What a project's name looks like. */
    public static final String NAME_PATTERN = "[a-z0-9][a-z0-9-]{0,62}";

    /**
     * What a task's name looks like: the project names' alphabet, starting and ending with a letter
     * or digit. A task is also a container name, a git ref and the last part of its key's
     * principal.
     */
    public static final String TASK_NAME_PATTERN = "[a-z0-9]([a-z0-9-]*[a-z0-9])?";

    /**
     * What the gate puts after a task's name for the work it rescued of it; no new task's name ends
     * so, or its work and another task's rescued work would be one.
     */
    public static final String RESCUED_SUFFIX = "-rescued";

    /**
     * Returns the project an image of Porelo's belongs to.
     *
     * @param image The image's name after {@code porelo/}: a project's, or a repository's of it.
     * @return The project's name.
     */
    public static String projectOfImage(String image) {
        final int variant = image.indexOf(IMAGE_VARIANT);
        return variant < 0 ? image : image.substring(0, variant);
    }

    /**
     * Returns this project as a task on one repository builds it: with that repository's chosen
     * image, and named apart when the image is the repository's own.
     *
     * @param base The image to build on.
     * @param snippet The Containerfile lines, the chosen variables among them, or {@code null}.
     * @param repository The repository whose own image it is, or {@code null} when it is the
     *     project's.
     * @return The copy; everything but the image is this project's, and it sets no variable apart
     *     from its lines.
     */
    public Project forImage(
            String base,
            @org.jspecify.annotations.Nullable String snippet,
            @org.jspecify.annotations.Nullable String repository) {
        return toBuilder()
                .baseImage(base)
                .imageSnippet(snippet)
                .imageVariant(repository)
                .imageEnv(java.util.Map.of())
                .build();
    }

    /**
     * Returns a builder that demands every component in {@link Builder#REQUIRED} and gives the
     * others their defaults.
     *
     * @return An empty builder.
     */
    public static Builder builder() {
        return new Builder();
    }

    /**
     * Returns a builder holding every component of this one, the required ones counted as given.
     *
     * @return A builder that builds an equal copy until a setter changes it.
     */
    public Builder toBuilder() {
        final Builder builder = new Builder();
        builder.name = name;
        builder.description = description;
        builder.securityClass = securityClass;
        builder.baseImage = baseImage;
        builder.imageSnippet = imageSnippet;
        builder.upstream = upstream;
        builder.limits = limits;
        builder.egress = egress;
        builder.packageSources = packageSources;
        builder.mail = mail;
        builder.repositories = repositories;
        builder.credentials = credentials;
        builder.builds = builds;
        builder.imageVariant = imageVariant;
        builder.parameters = parameters;
        builder.nickname = nickname;
        builder.branch = branch;
        builder.review = review;
        builder.imageEnv = imageEnv;
        builder.baseBranch = baseBranch;
        builder.providers = providers;
        builder.shortName = shortName;
        builder.toolRepositories = toolRepositories;
        builder.extensions = extensions;
        builder.secrets = secrets;
        builder.git = git;
        builder.reviews = reviews;
        builder.commits = commits;
        builder.mcpServers = mcpServers;
        builder.runtime = runtime;
        builder.containerImages = containerImages;
        builder.view = view;
        builder.supplied.addAll(Builder.REQUIRED);
        return builder;
    }

    /**
     * Builds a {@link Project}: the one way one is made apart from its canonical constructor. A
     * required component left out fails at {@link #build()}, naming it, never later as a value
     * nobody gave.
     */
    public static final class Builder {

        /**
         * The components a build demands; every other one has the default its field starts with.
         */
        static final java.util.List<String> REQUIRED =
                java.util.List.of(
                        "name", "description", "securityClass", "baseImage", "imageSnippet");

        private final java.util.Set<String> supplied = new java.util.HashSet<>();

        private @org.jspecify.annotations.Nullable String name;
        private @org.jspecify.annotations.Nullable String description;
        private @org.jspecify.annotations.Nullable SecurityClass securityClass;
        private @org.jspecify.annotations.Nullable String baseImage;
        private @org.jspecify.annotations.Nullable String imageSnippet;
        private @org.jspecify.annotations.Nullable String upstream;
        private Limits limits = Limits.defaults();
        private Egress egress = Egress.none();
        private java.util.@org.jspecify.annotations.Nullable List<String> packageSources;
        private Mail mail = Mail.none();
        private java.util.List<Repository> repositories = java.util.List.of();
        private java.util.Map<String, String> credentials = java.util.Map.of();
        private java.util.Map<String, String> mcpServers = java.util.Map.of();
        private @org.jspecify.annotations.Nullable Builds builds;
        private @org.jspecify.annotations.Nullable String imageVariant;
        private Parameters parameters = Parameters.none();
        private @org.jspecify.annotations.Nullable String nickname;
        private @org.jspecify.annotations.Nullable BranchScheme branch;
        private String review = Repository.REVIEW_OPTIONAL;
        private java.util.Map<String, String> imageEnv = java.util.Map.of();
        private @org.jspecify.annotations.Nullable String baseBranch;
        private java.util.Map<String, ModelDefault> providers = java.util.Map.of();
        private @org.jspecify.annotations.Nullable String shortName;
        private java.util.List<ToolRepository> toolRepositories = java.util.List.of();
        private java.util.Map<String, java.util.Map<String, Object>> extensions =
                java.util.Map.of();
        private String secrets = SECRETS_WARN;
        private @org.jspecify.annotations.Nullable ServiceInstance git;
        private @org.jspecify.annotations.Nullable ServiceInstance reviews;

        private CommitTrailers commits = CommitTrailers.NONE;
        private TaskRuntime runtime = TaskRuntime.STANDARD;
        private java.util.List<String> containerImages = java.util.List.of();
        private @org.jspecify.annotations.Nullable View view;

        private Builder() {}

        /**
         * Sets {@code name}.
         *
         * @param value Short name, used for container and image names.
         * @return This builder.
         */
        public Builder name(final String value) {
            this.name = java.util.Objects.requireNonNull(value, "name");
            supplied.add("name");
            return this;
        }

        /**
         * Sets {@code description}.
         *
         * @param value Human-readable description, may be empty.
         * @return This builder.
         */
        public Builder description(final String value) {
            this.description = java.util.Objects.requireNonNull(value, "description");
            supplied.add("description");
            return this;
        }

        /**
         * Sets {@code securityClass}.
         *
         * @param value How much the agent is trusted with the outside world.
         * @return This builder.
         */
        public Builder securityClass(final SecurityClass value) {
            this.securityClass = java.util.Objects.requireNonNull(value, "securityClass");
            supplied.add("securityClass");
            return this;
        }

        /**
         * Sets {@code baseImage}.
         *
         * @param value Container image the task image is built from.
         * @return This builder.
         */
        public Builder baseImage(final String value) {
            this.baseImage = java.util.Objects.requireNonNull(value, "baseImage");
            supplied.add("baseImage");
            return this;
        }

        /**
         * Sets {@code imageSnippet}.
         *
         * @param value Extra container-build lines the operator wants in the image, or {@code
         *     null}. This is how additional tooling gets into a box.
         * @return This builder.
         */
        public Builder imageSnippet(final @org.jspecify.annotations.Nullable String value) {
            this.imageSnippet = value;
            supplied.add("imageSnippet");
            return this;
        }

        /**
         * Sets {@code upstream}. Defaults to {@code null}.
         *
         * @param value Repository the work ultimately belongs to, or {@code null}. Required by an
         *     {@link SecurityClass#ONLINE} project, where the agent pushes to it directly; for the
         *     other classes it is only where an approved push is forwarded.
         * @return This builder.
         */
        public Builder upstream(final @org.jspecify.annotations.Nullable String value) {
            this.upstream = value;
            supplied.add("upstream");
            return this;
        }

        /**
         * Sets {@code limits}. Defaults to {@code Limits.defaults()}.
         *
         * @param value What a task may consume.
         * @return This builder.
         */
        public Builder limits(final Limits value) {
            this.limits = java.util.Objects.requireNonNull(value, "limits");
            supplied.add("limits");
            return this;
        }

        /**
         * Sets {@code egress}. Defaults to {@code Egress.none()}.
         *
         * @param value What the project's own tooling may reach.
         * @return This builder.
         */
        public Builder egress(final Egress value) {
            this.egress = java.util.Objects.requireNonNull(value, "egress");
            supplied.add("egress");
            return this;
        }

        /**
         * Sets {@code packageSources}. Defaults to {@code null}.
         *
         * @param value The value of {@code packageSources}.
         * @return This builder.
         */
        public Builder packageSources(
                final java.util.@org.jspecify.annotations.Nullable List<String> value) {
            this.packageSources = value;
            supplied.add("packageSources");
            return this;
        }

        /**
         * Sets {@code mail}. Defaults to {@code Mail.none()}.
         *
         * @param value The peers its tasks may address.
         * @return This builder.
         */
        public Builder mail(final Mail value) {
            this.mail = java.util.Objects.requireNonNull(value, "mail");
            supplied.add("mail");
            return this;
        }

        /**
         * Sets {@code repositories}; {@code null} gives the default, as the constructor reads it.
         * Defaults to {@code java.util.List.of()}.
         *
         * @param value The work repositories it names, in the order the file names them. Empty for
         *     a project that has only its own, which is what a project still being planned looks
         *     like. Its own repository is not in here - see {@link #ownRepository()}.
         * @return This builder.
         */
        public Builder repositories(final java.util.List<Repository> value) {
            this.repositories = value;
            supplied.add("repositories");
            return this;
        }

        /**
         * Sets {@code mcpServers}. Defaults to {@code java.util.Map.of()}.
         *
         * @param value The MCP servers outside of Porelo a task reaches, each name with its
         *     destination.
         * @return This builder.
         */
        public Builder mcpServers(final java.util.Map<String, String> value) {
            this.mcpServers = java.util.Objects.requireNonNull(value, "mcpServers");
            supplied.add("mcpServers");
            return this;
        }

        /**
         * Sets {@code credentials}. Defaults to {@code java.util.Map.of()}.
         *
         * @param value What every task of the project holds beyond its agent's own credential: a
         *     vault entry's name to the destination it is for, in the order the file names them. A
         *     run may add to these and never withdraw one. Anyone who can start a task in the
         *     project can use them.
         * @return This builder.
         */
        public Builder credentials(final java.util.Map<String, String> value) {
            this.credentials = java.util.Objects.requireNonNull(value, "credentials");
            supplied.add("credentials");
            return this;
        }

        /**
         * Sets {@code builds}. Defaults to {@code null}.
         *
         * @param value Where the project's builds are read, or {@code null}.
         * @return This builder.
         */
        public Builder builds(final @org.jspecify.annotations.Nullable Builds value) {
            this.builds = value;
            supplied.add("builds");
            return this;
        }

        /**
         * Sets {@code imageVariant}. Defaults to {@code null}.
         *
         * @param value The repository whose own image this project's copy carries, or {@code null}
         *     for the project's image; it names the image apart, so two repositories' images never
         *     replace each other.
         * @return This builder.
         */
        public Builder imageVariant(final @org.jspecify.annotations.Nullable String value) {
            this.imageVariant = value;
            supplied.add("imageVariant");
            return this;
        }

        /**
         * Sets {@code parameters}; {@code null} gives the default, as the constructor reads it.
         * Defaults to {@code Parameters.none()}.
         *
         * @param value The values a task of it may be started with.
         * @return This builder.
         */
        public Builder parameters(final Parameters value) {
            this.parameters = value;
            supplied.add("parameters");
            return this;
        }

        /**
         * Sets {@code nickname}. Defaults to {@code null}.
         *
         * @param value The name the agent of its own repository goes by, or {@code null} for none,
         *     with the rules of {@link Repository#nickname()}.
         * @return This builder.
         */
        public Builder nickname(final @org.jspecify.annotations.Nullable String value) {
            this.nickname = value;
            supplied.add("nickname");
            return this;
        }

        /**
         * Sets {@code branch}. Defaults to {@code null}.
         *
         * @param value How a task's branch at the forge is named, for its own repository and every
         *     repository that names no scheme of its own; {@code null} when the file has no {@code
         *     branch} block, which names it {@code porelo/<task>}.
         * @return This builder.
         */
        public Builder branch(final @org.jspecify.annotations.Nullable BranchScheme value) {
            this.branch = value;
            supplied.add("branch");
            return this;
        }

        /**
         * Sets {@code review}. Defaults to {@code Repository.REVIEW_OPTIONAL}.
         *
         * @param value Whether a merge in its own repository needs another person's approval.
         * @return This builder.
         */
        public Builder review(final String value) {
            this.review = java.util.Objects.requireNonNull(value, "review");
            supplied.add("review");
            return this;
        }

        /**
         * Sets {@code imageEnv}; {@code null} gives the default, as the constructor reads it.
         * Defaults to {@code java.util.Map.of()}.
         *
         * @param value Variables the project's own image sets, in the order written; empty when it
         *     sets none. A repository's own file names an image of its own, taken whole instead.
         * @return This builder.
         */
        public Builder imageEnv(final java.util.Map<String, String> value) {
            this.imageEnv = value;
            supplied.add("imageEnv");
            return this;
        }

        /**
         * Sets {@code baseBranch}. Defaults to {@code null}.
         *
         * @param value Starting branch when no caller checkout or explicit branch is given.
         * @return This builder.
         */
        public Builder baseBranch(final @org.jspecify.annotations.Nullable String value) {
            this.baseBranch = value;
            supplied.add("baseBranch");
            return this;
        }

        /**
         * Sets {@code providers}; {@code null} gives the default, as the constructor reads it.
         * Defaults to {@code java.util.Map.of()}.
         *
         * @param value The model each provider's tasks run on unless their start names another, by
         *     the provider's name; empty when the file names none.
         * @return This builder.
         */
        public Builder providers(final java.util.Map<String, ModelDefault> value) {
            this.providers = value;
            supplied.add("providers");
            return this;
        }

        /**
         * Sets {@code shortName}. Defaults to {@code null}.
         *
         * @param value Optional container spelling, independent of the project identity.
         * @return This builder.
         */
        public Builder shortName(final @org.jspecify.annotations.Nullable String value) {
            this.shortName = value;
            supplied.add("shortName");
            return this;
        }

        /**
         * Sets {@code toolRepositories}; {@code null} gives the default, as the constructor reads
         * it. Defaults to {@code java.util.List.of()}.
         *
         * @param value The repositories its build tools reach, in the order written; empty when the
         *     file declares none.
         * @return This builder.
         */
        public Builder toolRepositories(final java.util.List<ToolRepository> value) {
            this.toolRepositories = value;
            supplied.add("toolRepositories");
            return this;
        }

        /**
         * Sets {@code extensions}; {@code null} gives the default, as the constructor reads it.
         * Defaults to {@code java.util.Map.of()}.
         *
         * @param value The block the file keeps for each ecosystem adapter, by the adapter's name,
         *     which Porelo passes on and never reads; empty when it keeps none.
         * @return This builder.
         */
        public Builder extensions(
                final java.util.Map<String, java.util.Map<String, Object>> value) {
            this.extensions = value;
            supplied.add("extensions");
            return this;
        }

        /**
         * Sets {@code secrets}; {@code null} gives the default, as the constructor reads it.
         * Defaults to {@code SECRETS_WARN}.
         *
         * @param value What a start does about a credential found in the workspace: {@value
         *     #SECRETS_WARN}, the default, says it and goes on; {@value #SECRETS_REFUSE} ends the
         *     start.
         * @return This builder.
         */
        public Builder secrets(final String value) {
            this.secrets = value;
            supplied.add("secrets");
            return this;
        }

        /**
         * Sets {@code git}. Defaults to {@code null}.
         *
         * @param value The instance its repositories are fetched and pushed at, or {@code null} for
         *     the one whose adapter hosts git at their upstream.
         * @return This builder.
         */
        public Builder git(final @org.jspecify.annotations.Nullable ServiceInstance value) {
            this.git = value;
            supplied.add("git");
            return this;
        }

        /**
         * Sets {@code reviews}. Defaults to {@code null}.
         *
         * @param value The instance its pull requests are reviewed at, or {@code null} for the one
         *     whose adapter hosts git at their upstream.
         * @return This builder.
         */
        public Builder reviews(final @org.jspecify.annotations.Nullable ServiceInstance value) {
            this.reviews = value;
            supplied.add("reviews");
            return this;
        }

        /**
         * Sets {@code commits}. Defaults to {@link CommitTrailers#NONE}.
         *
         * @param value The trailers every commit of a task carries.
         * @return This builder.
         */
        public Builder commits(final CommitTrailers value) {
            this.commits = java.util.Objects.requireNonNull(value, "commits");
            supplied.add("commits");
            return this;
        }

        /**
         * Sets {@code runtime}. Defaults to {@link TaskRuntime#STANDARD}.
         *
         * @param value Whose kernel its tasks run on.
         * @return This builder.
         */
        public Builder runtime(final TaskRuntime value) {
            this.runtime = java.util.Objects.requireNonNull(value, "runtime");
            supplied.add("runtime");
            return this;
        }

        /**
         * Sets {@code containerImages}. Defaults to {@code java.util.List.of()}.
         *
         * @param value The images a build in a task may start containers from, each a full
         *     reference.
         * @return This builder.
         */
        public Builder containerImages(final java.util.List<String> value) {
            this.containerImages = java.util.Objects.requireNonNull(value, "containerImages");
            supplied.add("containerImages");
            return this;
        }

        /**
         * Sets {@code view}. Defaults to {@code null}.
         *
         * @param value The virtual screen each task has, or {@code null} for none.
         * @return This.
         */
        public Builder view(final @org.jspecify.annotations.Nullable View value) {
            this.view = value;
            supplied.add("view");
            return this;
        }

        /**
         * Builds the Project.
         *
         * @return The Project.
         * @throws IllegalStateException When a required component was not given.
         */
        public Project build() {
            final java.util.List<String> missing =
                    REQUIRED.stream().filter(each -> !supplied.contains(each)).toList();
            if (!missing.isEmpty()) {
                throw new IllegalStateException(
                        "Project is missing: " + String.join(", ", missing));
            }
            return new Project(
                    java.util.Objects.requireNonNull(name, "name"),
                    java.util.Objects.requireNonNull(description, "description"),
                    java.util.Objects.requireNonNull(securityClass, "securityClass"),
                    java.util.Objects.requireNonNull(baseImage, "baseImage"),
                    imageSnippet,
                    upstream,
                    limits,
                    egress,
                    packageSources,
                    mail,
                    repositories,
                    credentials,
                    builds,
                    imageVariant,
                    parameters,
                    nickname,
                    branch,
                    review,
                    imageEnv,
                    baseBranch,
                    providers,
                    shortName,
                    toolRepositories,
                    extensions,
                    secrets,
                    git,
                    reviews,
                    commits,
                    mcpServers,
                    runtime,
                    containerImages,
                    view);
        }
    }
}
