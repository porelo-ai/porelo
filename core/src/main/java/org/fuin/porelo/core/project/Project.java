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
        @org.jspecify.annotations.Nullable ServiceInstance reviews) {

    /**
     * Constructor for a project that names no instance for git or reviews.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass Trust level.
     * @param baseImage Base image.
     * @param imageSnippet Extra build lines, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What the project's own tooling may reach.
     * @param packageSources Where apt fetches from, or {@code null} for the default.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     * @param credentials Vault entries every task holds, by the destination each is for.
     * @param builds Where its builds are read, or {@code null}.
     * @param imageVariant The repository whose own image this is, or {@code null}.
     * @param parameters What a start may be given.
     * @param nickname The name its own repository's agent goes by, or {@code null}.
     * @param branch How a task's branch at its forge is named, or {@code null}.
     * @param review Whether a merge in its own repository needs approval.
     * @param imageEnv Variables its own image sets.
     * @param baseBranch Starting branch, or {@code null}.
     * @param providers The model each provider's tasks run on, by provider.
     * @param shortName Optional container spelling, or {@code null}.
     * @param toolRepositories The repositories its build tools reach.
     * @param extensions The block the file keeps for each ecosystem adapter.
     * @param secrets What a start does about a credential found in the workspace.
     */
    public Project(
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
            String secrets) {
        this(
                name,
                description,
                securityClass,
                baseImage,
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
                null,
                null);
    }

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
     * Constructor for a project whose tools reach no repository of their own.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass Trust level.
     * @param baseImage Base image.
     * @param imageSnippet Extra build lines, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What the project's own tooling may reach.
     * @param packageSources Where apt fetches from, or {@code null} for the default.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     * @param credentials Vault entries every task holds, by the destination each is for.
     * @param builds Where its builds are read, or {@code null}.
     * @param imageVariant The repository whose own image this is, or {@code null}.
     * @param parameters What a start may be given.
     * @param nickname The name its own repository's agent goes by, or {@code null}.
     * @param branch How a task's branch at its forge is named, or {@code null}.
     * @param review Whether a merge in its own repository needs approval.
     * @param imageEnv Variables its own image sets.
     * @param baseBranch Starting branch, or {@code null}.
     * @param providers The model each provider's tasks run on, by provider.
     * @param shortName Optional container spelling, or {@code null}.
     */
    public Project(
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
            @org.jspecify.annotations.Nullable String shortName) {
        this(
                name,
                description,
                securityClass,
                baseImage,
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
                java.util.List.of(),
                java.util.Map.of(),
                SECRETS_WARN);
    }

    /**
     * Constructor for a project that leaves a credential in the workspace to a warning.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass Trust level.
     * @param baseImage Base image.
     * @param imageSnippet Extra build lines, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What the project's own tooling may reach.
     * @param packageSources Where apt fetches from, or {@code null} for the default.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     * @param credentials Vault entries every task holds, by the destination each is for.
     * @param builds Where its builds are read, or {@code null}.
     * @param imageVariant The repository whose own image this is, or {@code null}.
     * @param parameters What a start may be given.
     * @param nickname The name its own repository's agent goes by, or {@code null}.
     * @param branch How a task's branch at its forge is named, or {@code null}.
     * @param review Whether a merge in its own repository needs approval.
     * @param imageEnv Variables its own image sets.
     * @param baseBranch Starting branch, or {@code null}.
     * @param providers The model each provider's tasks run on, by provider.
     * @param shortName Optional container spelling, or {@code null}.
     * @param toolRepositories The repositories its build tools reach.
     * @param extensions The block the file keeps for each ecosystem adapter.
     */
    public Project(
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
            java.util.Map<String, java.util.Map<String, Object>> extensions) {
        this(
                name,
                description,
                securityClass,
                baseImage,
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
                SECRETS_WARN);
    }

    /** Constructor for a project without a short spelling. */
    public Project(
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
            java.util.Map<String, ModelDefault> providers) {
        this(
                name,
                description,
                securityClass,
                baseImage,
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
                null);
    }

    /**
     * Constructor for a project that names no provider's model.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass Trust level.
     * @param baseImage Base image.
     * @param imageSnippet Extra build lines, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What the project's own tooling may reach.
     * @param packageSources Where apt fetches from, or {@code null} for the default.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     * @param credentials Vault entries every task holds, by the destination each is for.
     * @param builds Where its builds are read, or {@code null}.
     * @param imageVariant The repository whose own image this is, or {@code null}.
     * @param parameters What a start may be given.
     * @param nickname The name its own repository's agent goes by, or {@code null}.
     * @param branch How a task's branch at its forge is named, or {@code null}.
     * @param review Whether a merge in its own repository needs approval.
     * @param imageEnv Variables its own image sets.
     * @param baseBranch Starting branch, or {@code null}.
     */
    public Project(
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
            @org.jspecify.annotations.Nullable String baseBranch) {
        this(
                name,
                description,
                securityClass,
                baseImage,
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
                java.util.Map.of());
    }

    /**
     * Constructor for a project whose own image sets no variables.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass Trust level.
     * @param baseImage Base image.
     * @param imageSnippet Extra build lines, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What the project's own tooling may reach.
     * @param packageSources Where apt fetches from, or {@code null} for the default.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     * @param credentials Vault entries every task holds, by the destination each is for.
     * @param builds Where its builds are read, or {@code null}.
     * @param imageVariant The repository whose own image this is, or {@code null}.
     * @param parameters What a start may be given.
     * @param nickname The name its own repository's agent goes by, or {@code null}.
     * @param branch How a task's branch at its forge is named, or {@code null}.
     * @param review Whether a merge in its own repository needs approval.
     */
    public Project(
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
            String review) {
        this(
                name,
                description,
                securityClass,
                baseImage,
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
                java.util.Map.of(),
                null);
    }

    /**
     * Constructor for a project that says nothing of a review: one is optional.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass Trust level.
     * @param baseImage Base image.
     * @param imageSnippet Extra build lines, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What the project's own tooling may reach.
     * @param packageSources Where apt fetches from, or {@code null} for the default.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     * @param credentials Vault entries every task holds, by the destination each is for.
     * @param builds Where its builds are read, or {@code null}.
     * @param imageVariant The repository whose own image this is, or {@code null}.
     * @param parameters What a start may be given.
     * @param nickname The name its own repository's agent goes by, or {@code null}.
     * @param branch How a task's branch at its forge is named, or {@code null}.
     */
    public Project(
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
            @org.jspecify.annotations.Nullable BranchScheme branch) {
        this(
                name,
                description,
                securityClass,
                baseImage,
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
                Repository.REVIEW_OPTIONAL);
    }

    /**
     * Constructor for a project that says nothing of its task's branches: {@code porelo/<task>}.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass Trust level.
     * @param baseImage Base image.
     * @param imageSnippet Extra build lines, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What the project's own tooling may reach.
     * @param packageSources Where apt fetches from, or {@code null} for the default.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     * @param credentials Vault entries every task holds, by the destination each is for.
     * @param builds Where its builds are read, or {@code null}.
     * @param imageVariant The repository whose own image this is, or {@code null}.
     * @param parameters The values a task of it may be started with.
     * @param nickname The name the agent of its own repository goes by, or {@code null}.
     */
    public Project(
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
            @org.jspecify.annotations.Nullable String nickname) {
        this(
                name,
                description,
                securityClass,
                baseImage,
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
                null);
    }

    /**
     * Constructor for a project whose own repository's agent has no nickname.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass Trust level.
     * @param baseImage Base image.
     * @param imageSnippet Extra build lines, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What the project's own tooling may reach.
     * @param packageSources Where apt fetches from, or {@code null} for the default.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     * @param credentials Vault entries every task holds, by the destination each is for.
     * @param builds Where its builds are read, or {@code null}.
     * @param imageVariant The repository whose own image this is, or {@code null}.
     * @param parameters The values a task of it may be started with.
     */
    public Project(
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
            Parameters parameters) {
        this(
                name,
                description,
                securityClass,
                baseImage,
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
                null);
    }

    /**
     * Constructor for a project that declares no parameters, as every project did before they
     * could.
     *
     * @param name Project name.
     * @param description What it is for.
     * @param securityClass How contained its tasks are.
     * @param baseImage Image its task image is built from.
     * @param imageSnippet Extra build fragment, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What a task may reach.
     * @param packageSources Where apt fetches from, or {@code null}.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     * @param credentials Vault entries every task holds, by the destination each is for.
     * @param builds Where its builds are read, or {@code null}.
     * @param imageVariant The repository whose own image this is, or {@code null}.
     */
    public Project(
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
            @org.jspecify.annotations.Nullable String imageVariant) {
        this(
                name,
                description,
                securityClass,
                baseImage,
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
                Parameters.none());
    }

    /**
     * Constructor for a project built from its own image, as every project was before a repository
     * could name its own.
     *
     * @param name Project name.
     * @param description What it is for.
     * @param securityClass How contained its tasks are.
     * @param baseImage Image its task image is built from.
     * @param imageSnippet Extra build fragment, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What a task may reach.
     * @param packageSources Where apt fetches from, or {@code null}.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     * @param credentials Vault entries every task holds, by the destination each is for.
     * @param builds Where its builds are read, or {@code null}.
     */
    public Project(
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
            @org.jspecify.annotations.Nullable Builds builds) {
        this(
                name,
                description,
                securityClass,
                baseImage,
                imageSnippet,
                upstream,
                limits,
                egress,
                packageSources,
                mail,
                repositories,
                credentials,
                builds,
                null);
    }

    /**
     * Constructor for a project whose tasks learn nothing of a build elsewhere - every project
     * before they could.
     *
     * @param name Project name.
     * @param description What it is for.
     * @param securityClass How contained its tasks are.
     * @param baseImage Image its task image is built from.
     * @param imageSnippet Extra build fragment, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What a task may reach.
     * @param packageSources Where apt fetches from, or {@code null}.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     * @param credentials Vault entries every task holds, by the destination each is for.
     */
    public Project(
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
            java.util.Map<String, String> credentials) {
        this(
                name,
                description,
                securityClass,
                baseImage,
                imageSnippet,
                upstream,
                limits,
                egress,
                packageSources,
                mail,
                repositories,
                credentials,
                null);
    }

    /**
     * Constructor for a project that declares no credentials beyond its agent's own - every project
     * before a task could hold more than one.
     *
     * @param name Project name.
     * @param description What it is for.
     * @param securityClass How contained its tasks are.
     * @param baseImage Image a task's image is built from.
     * @param imageSnippet Extra build lines, or {@code null}.
     * @param upstream The repository the work belongs to, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What a task may reach.
     * @param packageSources Where apt fetches from, or {@code null}.
     * @param mail The peers its tasks may address.
     * @param repositories The work repositories it names.
     */
    public Project(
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
            java.util.List<Repository> repositories) {
        this(
                name,
                description,
                securityClass,
                baseImage,
                imageSnippet,
                upstream,
                limits,
                egress,
                packageSources,
                mail,
                repositories,
                java.util.Map.of());
    }

    /**
     * Constructor for a project whose only repository is its own.
     *
     * @param name Project name.
     * @param description What it is for.
     * @param securityClass How contained its tasks are.
     * @param baseImage Image its task image is built from.
     * @param imageSnippet Extra build fragment, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may use.
     * @param egress What a task may reach.
     * @param packageSources Where apt fetches from.
     * @param mail The peers its tasks may address.
     */
    public Project(
            String name,
            String description,
            SecurityClass securityClass,
            String baseImage,
            @org.jspecify.annotations.Nullable String imageSnippet,
            @org.jspecify.annotations.Nullable String upstream,
            Limits limits,
            Egress egress,
            java.util.@org.jspecify.annotations.Nullable List<String> packageSources,
            Mail mail) {
        this(
                name,
                description,
                securityClass,
                baseImage,
                imageSnippet,
                upstream,
                limits,
                egress,
                packageSources,
                mail,
                java.util.List.of());
    }

    /**
     * Constructor for a project that exchanges no messages.
     *
     * <p>Every caller that predates the mail section keeps working through this, and reads as what
     * it is: a project whose tasks address nobody.
     *
     * @param name Project name.
     * @param description What it is for.
     * @param securityClass How contained its tasks are.
     * @param baseImage Image its task image is built from.
     * @param imageSnippet Extra build fragment, or {@code null}.
     * @param upstream Where approved work goes, or {@code null}.
     * @param limits What a task may use.
     * @param egress What a task may reach.
     * @param packageSources Where apt fetches from.
     */
    public Project(
            String name,
            String description,
            SecurityClass securityClass,
            String baseImage,
            @org.jspecify.annotations.Nullable String imageSnippet,
            @org.jspecify.annotations.Nullable String upstream,
            Limits limits,
            Egress egress,
            java.util.@org.jspecify.annotations.Nullable List<String> packageSources) {
        this(
                name,
                description,
                securityClass,
                baseImage,
                imageSnippet,
                upstream,
                limits,
                egress,
                packageSources,
                Mail.none());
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
     * Constructor without package sources, which take their default.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass How much the agent is trusted.
     * @param baseImage Image the task image is built from.
     * @param imageSnippet Extra container-build lines, or {@code null}.
     * @param upstream Repository the work belongs to, or {@code null}.
     * @param limits What a task may consume.
     * @param egress What it may reach.
     */
    public Project(
            String name,
            String description,
            SecurityClass securityClass,
            String baseImage,
            @org.jspecify.annotations.Nullable String imageSnippet,
            @org.jspecify.annotations.Nullable String upstream,
            Limits limits,
            Egress egress) {
        this(
                name,
                description,
                securityClass,
                baseImage,
                imageSnippet,
                upstream,
                limits,
                egress,
                null);
    }

    /**
     * Constructor without a declared egress.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass How much the agent is trusted.
     * @param baseImage Image the task image is built from.
     * @param imageSnippet Extra container-build lines, or {@code null}.
     * @param upstream Repository the work belongs to, or {@code null}.
     * @param limits What a task may consume.
     */
    public Project(
            String name,
            String description,
            SecurityClass securityClass,
            String baseImage,
            @org.jspecify.annotations.Nullable String imageSnippet,
            @org.jspecify.annotations.Nullable String upstream,
            Limits limits) {
        this(
                name,
                description,
                securityClass,
                baseImage,
                imageSnippet,
                upstream,
                limits,
                Egress.none());
    }

    /**
     * Constructor with the default limits.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass How much the agent is trusted.
     * @param baseImage Image the task image is built from.
     * @param imageSnippet Extra container-build lines, or {@code null}.
     * @param upstream Repository the work belongs to, or {@code null}.
     */
    public Project(
            String name,
            String description,
            SecurityClass securityClass,
            String baseImage,
            @org.jspecify.annotations.Nullable String imageSnippet,
            @org.jspecify.annotations.Nullable String upstream) {
        this(
                name,
                description,
                securityClass,
                baseImage,
                imageSnippet,
                upstream,
                Limits.defaults());
    }

    /**
     * Constructor for a project with no upstream.
     *
     * @param name Short name.
     * @param description Human-readable description.
     * @param securityClass How much the agent is trusted.
     * @param baseImage Image the task image is built from.
     * @param imageSnippet Extra container-build lines, or {@code null}.
     */
    public Project(
            String name,
            String description,
            SecurityClass securityClass,
            String baseImage,
            @org.jspecify.annotations.Nullable String imageSnippet) {
        this(name, description, securityClass, baseImage, imageSnippet, null);
    }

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
        parameters = parameters == null ? Parameters.none() : parameters;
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
     * Returns the project's own repository - where {@code project.yml}, the planning and the issues
     * live.
     *
     * <p>It is named after the project, which is why a declared repository may not take that name.
     * It is worked in only when the file names no other repository; see {@link
     * #workRepositories()}.
     *
     * @return Never {@code null}. Every project has one.
     */
    public Repository ownRepository() {
        return new Repository(name, upstream, description, java.util.List.of(), null, nickname);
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
        return new Project(
                name,
                description,
                securityClass,
                baseImage,
                imageSnippet,
                upstream,
                limits,
                egress,
                packageSources,
                mail,
                each,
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
                reviews);
    }

    /**
     * Returns this project with another egress, as a run that may reach less is started with.
     *
     * @param each The egress.
     * @return The project.
     */
    public Project withEgress(final Egress each) {
        return new Project(
                name,
                description,
                securityClass,
                baseImage,
                imageSnippet,
                upstream,
                limits,
                each,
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
                reviews);
    }

    /**
     * Returns this project with other providers' models, as a repository's own file names them.
     *
     * @param each The models by provider.
     * @return The project.
     */
    public Project withProviders(final java.util.Map<String, ModelDefault> each) {
        return new Project(
                name,
                description,
                securityClass,
                baseImage,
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
                each,
                shortName,
                toolRepositories,
                extensions,
                secrets,
                git,
                reviews);
    }

    /**
     * Returns the repositories work happens in: the ones the file names, or the project's own when
     * it names none.
     *
     * <p>A project that names repositories keeps its own for its file, its planning and its issues,
     * and no task is started there - that repository's content decides what every task may reach.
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
        return new Project(
                name,
                description,
                securityClass,
                base,
                snippet,
                upstream,
                limits,
                egress,
                packageSources,
                mail,
                repositories,
                credentials,
                builds,
                repository,
                parameters,
                nickname,
                branch,
                review,
                java.util.Map.of(),
                baseBranch,
                providers,
                shortName,
                toolRepositories,
                extensions,
                secrets,
                git,
                reviews);
    }
}
