package org.fuin.porelo.core.project.file;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.UnaryOperator;
import org.fuin.porelo.core.project.AddressCredential;
import org.fuin.porelo.core.project.BranchScheme;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.CommitTrailers;
import org.fuin.porelo.core.project.Egress;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.core.project.ModelDefault;
import org.fuin.porelo.core.project.Parameter;
import org.fuin.porelo.core.project.Parameters;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.ProjectKey;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.SecurityClass;
import org.fuin.porelo.core.project.ServiceInstance;
import org.fuin.porelo.core.project.SnippetFiles;
import org.fuin.porelo.core.project.TaskRuntime;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.core.project.ToolReleases;
import org.fuin.porelo.core.project.ToolRepository;
import org.jspecify.annotations.Nullable;

/**
 * Reads a {@code project.yml} into a {@link Project}: through {@link ProjectFileReader}, which
 * refuses a file with anything wrong in it, and then resolved into what a task runs under.
 *
 * <p>This reader never writes.
 */
public final class ProjectReader {

    private final UnaryOperator<Project> placement;

    private ProjectReader(final UnaryOperator<Project> placement) {
        this.placement = Objects.requireNonNull(placement, "placement");
    }

    /**
     * Returns a reader that keeps every address as the project file declares it.
     *
     * @return The reader.
     */
    public static ProjectReader plain() {
        return new ProjectReader(UnaryOperator.identity());
    }

    /**
     * Returns a reader that places a project's repositories where its caller reaches them. Reads
     * from text for a signature check remain unplaced.
     *
     * @param placement What the caller makes of a project as its file declares it.
     * @return The reader.
     */
    public static ProjectReader placing(final UnaryOperator<Project> placement) {
        return new ProjectReader(placement);
    }

    /**
     * Returns this reader with one more change to each project it reads, after its own placement.
     *
     * @param next The change.
     * @return The reader.
     */
    public ProjectReader then(final UnaryOperator<Project> next) {
        return new ProjectReader(project -> next.apply(placement.apply(project)));
    }

    /**
     * Reads a project definition from a file.
     *
     * @param file Path to {@code project.yml}.
     * @return The project.
     * @throws ProjectException If the file cannot be read or does not describe a usable project.
     */
    public Project read(Path file) {
        return placement.apply(
                withoutCredentials(fromFile(file), file.toAbsolutePath().toString()));
    }

    private static Project fromFile(Path file) {
        if (!Files.isRegularFile(file)) {
            throw new ProjectException(
                    "No project file at "
                            + file
                            + ". Run 'porelo task run' in a terminal and it will offer to write"
                            + " one.");
        }
        try (Reader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            // Absolute, because the message is read somewhere else than it was typed: "project.yml
            // has no 'project' section" leaves a reader guessing which project.yml, and a person
            // driving this over a socket or from a script has no working directory in front of them
            // at all.
            return read(reader, file.toAbsolutePath().toString());
        } catch (IOException ex) {
            throw new ProjectException("Cannot read " + file, ex);
        }
    }

    /**
     * Returns a project whose repositories' addresses hold no credential, as a machine uses it:
     * they reach a mirror's settings, a task and what is printed. A read from text for a signature
     * check keeps them as declared.
     *
     * @param project The project as its file declares it.
     * @param origin The file, for the message.
     * @return It, each credential that can be told apart left out.
     * @throws ProjectException If a password in an address cannot be told apart from the rest; it
     *     names the file and the repository, and repeats nothing of the address.
     */
    public static Project withoutCredentials(final Project project, final String origin) {
        final String upstream = plain(project.upstream(), origin, "project.central");
        final List<Repository> repositories = new ArrayList<>();
        for (final Repository each : project.repositories()) {
            final String key = "repositories." + each.name();
            repositories.add(
                    each.addressed(
                            plain(each.upstream(), origin, key + ".central"),
                            plain(each.central(), origin, key + ".central")));
        }
        return Objects.equals(upstream, project.upstream())
                        && repositories.equals(project.repositories())
                ? project
                : project.toBuilder().upstream(upstream).repositories(repositories).build();
    }

    private static @Nullable String plain(
            final @Nullable String address, final String origin, final String key) {
        if (address == null) {
            return null;
        }
        final String plain = AddressCredential.without(address);
        if (plain == null) {
            throw new ProjectException(
                    origin
                            + ": '"
                            + key
                            + "' may hold a password that cannot be told apart from the rest of"
                            + " the address; give the address there without one");
        }
        return plain;
    }

    /**
     * Reads only the declared name before the project's signature is checked.
     *
     * @param reader The unverified project YAML.
     * @param origin The file named in diagnostics.
     * @return The declared name, whose shape the verifier still checks.
     * @throws ProjectException If the YAML cannot be read or names no project.
     */
    public static String name(final Reader reader, final String origin) {
        final String name = ProjectFileReader.name(reader, origin);
        if (name == null) {
            throw new ProjectException(origin + " names no project");
        }
        return name;
    }

    /**
     * Reads what a project's file allows a task's MCP endpoint.
     *
     * @param reader Source of the YAML.
     * @param origin Name used in error messages.
     * @return The endpoint's methods and limits, or empty when the file has neither an {@code mcp}
     *     section nor a {@code signed} list.
     * @throws ProjectException If the file is not usable.
     */
    public static java.util.Optional<McpEndpoint> endpoint(
            final Reader reader, final String origin) {
        return java.util.Optional.ofNullable(endpoint(ProjectFileReader.read(reader, origin)));
    }

    /**
     * Reads what a project's file on this machine allows a task's MCP endpoint.
     *
     * @param file Path to {@code project.yml}.
     * @return The endpoint's methods and limits, or empty when the file has neither an {@code mcp}
     *     section nor a {@code signed} list.
     * @throws ProjectException If the file cannot be read or is not usable.
     */
    public static java.util.Optional<McpEndpoint> endpoint(final Path file) {
        return java.util.Optional.ofNullable(endpoint(ProjectFileReader.read(file)));
    }

    /**
     * Reads what a project's file on this machine releases of its services and its MCP servers
     * outside of Porelo.
     *
     * @param file Path to {@code project.yml}.
     * @return The names a grant may name, and what is released of each.
     * @throws ProjectException If the file cannot be read or is not usable.
     */
    public static ToolReleases releases(final Path file) {
        return released(ProjectFileReader.read(file));
    }

    /**
     * Reads what a project's file releases.
     *
     * @param reader Source of the YAML.
     * @param origin Name used in error messages.
     * @return As {@link #releases(Path)}.
     * @throws ProjectException If the file is not usable.
     */
    public static ToolReleases releases(final Reader reader, final String origin) {
        return released(ProjectFileReader.read(reader, origin));
    }

    private static ToolReleases released(final ProjectFile file) {
        final java.util.Set<String> names = new java.util.HashSet<>(file.mcpServers().keySet());
        if (file.signed() != null) {
            names.addAll(file.signed());
        }
        return new ToolReleases(names, releases(file));
    }

    /**
     * Reads the run length a project's file names for a start that gives none.
     *
     * @param file Path to {@code project.yml}.
     * @return {@code mcp.minutes} when the file names it itself, never the longest run a section
     *     without it holds; empty when it has no {@code mcp} section or the section names none.
     * @throws ProjectException If the file cannot be read or is not usable.
     */
    public static java.util.OptionalInt namedMinutes(final Path file) {
        final Mcp mcp = ProjectFileReader.read(file).mcp();
        final Integer minutes = mcp == null ? null : mcp.minutes();
        return minutes == null ? java.util.OptionalInt.empty() : java.util.OptionalInt.of(minutes);
    }

    private static @Nullable McpEndpoint endpoint(final ProjectFile file) {
        final Mcp mcp = file.mcp();
        final List<String> signed = file.signed() == null ? List.of() : file.signed();
        if (mcp == null) {
            // A file that only lists services to sign for gives the endpoint that method alone.
            return signed.isEmpty()
                    ? null
                    : new McpEndpoint(
                            List.of(),
                            Map.of(),
                            McpEndpoint.DEFAULT_TASKS,
                            McpEndpoint.DEFAULT_MINUTES,
                            signed,
                            releases(file));
        }
        final Map<String, List<String>> agents = new LinkedHashMap<>();
        Objects.requireNonNull(mcp.agents(), "checked: mcp.agents")
                .forEach((agent, models) -> agents.put(agent, models == null ? List.of() : models));
        final Integer tasks = mcp.tasks();
        final Integer minutes = mcp.minutes();
        return new McpEndpoint(
                Objects.requireNonNull(mcp.methods(), "checked: mcp.methods"),
                agents,
                tasks == null ? McpEndpoint.DEFAULT_TASKS : tasks,
                minutes == null ? McpEndpoint.DEFAULT_MINUTES : minutes,
                signed,
                releases(file));
    }

    private static Map<String, ToolRelease> releases(final ProjectFile file) {
        final Map<String, ToolRelease> releases = new LinkedHashMap<>();
        file.tools()
                .forEach(
                        (service, entry) ->
                                releases.put(
                                        service,
                                        new ToolRelease(
                                                entries(entry.tools(), entry.patterns()),
                                                entry.access() == null
                                                        ? null
                                                        : ToolRelease.Access.named(entry.access())
                                                                .orElseThrow(),
                                                entries(entry.resources()),
                                                entries(entry.prompts()),
                                                Boolean.TRUE.equals(entry.sampling()))));
        return releases;
    }

    private static ToolRelease.Entries entries(final ToolsEntry.@Nullable Names names) {
        return names == null ? ToolRelease.Entries.NONE : entries(names.names(), names.patterns());
    }

    private static ToolRelease.Entries entries(
            final @Nullable List<String> names, final @Nullable List<String> patterns) {
        return new ToolRelease.Entries(
                names == null ? List.of() : names, patterns == null ? List.of() : patterns);
    }

    /**
     * Returns the keys each section of a project file may hold, as this Porelo knows them.
     *
     * @return Section to its keys, sorted; {@code ""} is the top level, and a name the file chooses
     *     is {@code <repository>}, {@code <peer>} or {@code <parameter>}.
     */
    public static Map<String, List<String>> schema() {
        final Map<String, List<String>> sections = new LinkedHashMap<>();
        ProjectFileReader.sections()
                .forEach(
                        (section, keys) ->
                                sections.put(
                                        ProjectSchema.placeholder(section),
                                        keys.stream().sorted().toList()));
        return sections;
    }

    /**
     * Returns every key a project file may hold, each described - what it means, its type, the
     * values it takes, its default and whether it is required - for an editor a person new to
     * Porelo can fill.
     *
     * @return The keys, in the order a first project file is written in.
     */
    public static List<ProjectKey> keys() {
        return ProjectSchema.keys();
    }

    /**
     * Returns the places where a project file holds what is not Porelo's to know: the project's own
     * names ({@code credentials}, {@code repositories}), each transport's settings ({@code
     * mail.transports.<scheme>}), the agents an MCP endpoint may start ({@code mcp.agents}), by the
     * names this machine's agents go by, and each ecosystem adapter's block ({@code extensions}).
     *
     * @return Their paths.
     */
    public static List<String> openSections() {
        return List.of(
                "credentials",
                "repositories",
                "mail.transports.<scheme>",
                "mcp.agents",
                "extensions");
    }

    /**
     * Reads a project definition from a reader.
     *
     * @param reader Source of the YAML.
     * @param origin Name used in error messages.
     * @return The project.
     * @throws ProjectException If the content does not describe a usable project.
     */
    public static Project read(Reader reader, String origin) {
        return read(reader, origin, SnippetFiles.beside(Path.of(origin)));
    }

    /**
     * Reads a project from YAML whose {@code run_file} lies somewhere other than beside its origin.
     *
     * @param reader Source of the YAML.
     * @param origin Name used in error messages.
     * @param snippets Where a {@code run_file} is read from.
     * @return The project.
     * @throws ProjectException If the content does not describe a usable project.
     */
    public static Project read(Reader reader, String origin, SnippetFiles snippets) {
        return project(ProjectFileReader.read(reader, origin, snippets), snippets, origin);
    }

    /**
     * A project with the files of a repository added to it.
     *
     * @param project The project a task runs under.
     * @param asked What the added files set otherwise than the project, outside the image.
     * @param sources Each value's path to the file that set it.
     * @param removed What the files took away, each with the file that did.
     */
    public record WithRepository(
            Project project,
            List<RepositorySettings.Asked> asked,
            java.util.Map<String, String> sources,
            List<RepositorySettings.Removal> removed) {}

    /**
     * Reads a project file on this machine and adds the files of a repository to it, each as {@link
     * RepositorySettings} merges them.
     *
     * @param reader Source of the project's YAML.
     * @param origin Name used in error messages.
     * @param snippets Where a {@code run_file} is read from.
     * @param layers The files that add to it, earliest first.
     * @return The project, and what the files ask of the machine.
     * @throws ProjectException If what they make does not describe a usable project.
     */
    public WithRepository read(
            final Reader reader,
            final String origin,
            final SnippetFiles snippets,
            final List<RepositorySettings.Layer> layers) {
        final RepositorySettings.Read read =
                RepositorySettings.read(reader, origin, snippets, layers);
        // A file on this machine, as read(Path) reads it: placed where this machine reaches it.
        return new WithRepository(
                placement.apply(
                        withoutCredentials(
                                project(read.file(), snippets, origin)
                                        .withProviders(providers(read.file(), read.sources())),
                                origin)),
                read.asked(),
                read.sources(),
                read.removed());
    }

    /**
     * Resolves a checked project file into the project a task runs under.
     *
     * @param file The file, checked.
     * @param snippets Where its {@code run_file} is read from.
     * @param origin The file, for messages.
     * @return The project.
     */
    private static Project project(ProjectFile file, SnippetFiles snippets, String origin) {
        final ProjectInfo info = Objects.requireNonNull(file.project(), "checked: project");
        final Image image = Objects.requireNonNull(file.image(), "checked: image");
        final SecurityClass securityClass =
                SecurityClass.parse(
                        Objects.requireNonNull(info.securityClass(), "checked: security_class"));
        final String runFile = image.runFile();
        final BuildSources build = file.build();
        return Project.builder()
                .name(Objects.requireNonNull(info.name(), "checked: name"))
                .description(text(info.description()))
                .securityClass(securityClass)
                .baseImage(Objects.requireNonNull(image.from(), "checked: from"))
                .imageSnippet(runFile == null ? image.run() : snippets.read(runFile, origin))
                .upstream(blankless(info.upstream()))
                .limits(limits(file.limits()))
                .egress(egress(file.egress()))
                .packageSources(build == null ? null : build.packageSources())
                .mail(mail(file.mail()))
                .repositories(repositories(file.repositories(), review(info.review())))
                .credentials(file.credentials())
                .mcpServers(file.mcpServers())
                .builds(builds(file.builds()))
                .parameters(parameters(file.parameters()))
                .nickname(info.nickname())
                .branch(branch(file.branch()))
                .review(review(info.review()))
                .imageEnv(image.env())
                .baseBranch(file.baseBranch())
                .providers(providers(file, Map.of()))
                .shortName(info.shortName())
                .toolRepositories(toolRepositories(file))
                .extensions(extensions(file))
                .secrets(
                        info.secrets() == null
                                ? Project.SECRETS_WARN
                                : Objects.requireNonNull(info.secrets()))
                .runtime(runtime(info.runtime()))
                .containerImages(file.containers() == null ? List.of() : file.containers().images())
                .view(view(file.view()))
                .git(instance(file.git()))
                .reviews(instance(file.reviews()))
                .commits(
                        file.commits() == null
                                ? CommitTrailers.NONE
                                : new CommitTrailers(file.commits().trailers()))
                .build();
    }

    private static TaskRuntime runtime(final @Nullable String word) {
        return word == null
                ? TaskRuntime.STANDARD
                : TaskRuntime.of(word)
                        .orElseThrow(() -> new IllegalStateException("checked: runtime"));
    }

    /**
     * Resolves a file's {@code view} section.
     *
     * @param section The section, or {@code null} for none.
     * @return The view, or {@code null} for none.
     */
    static org.fuin.porelo.core.project.@Nullable View view(final @Nullable View section) {
        return section == null
                ? null
                : new org.fuin.porelo.core.project.View(Boolean.TRUE.equals(section.browser()));
    }

    private static @Nullable ServiceInstance instance(@Nullable ServiceAt at) {
        // The file's check refused one without both; a checked file gives both.
        if (at == null || at.adapter() == null || at.address() == null) {
            return null;
        }
        return new ServiceInstance(
                Objects.requireNonNull(at.adapter()),
                Objects.requireNonNull(at.address()),
                at.credential(),
                "trusted".equals(at.comments())
                        ? ServiceInstance.Comments.TRUSTED
                        : ServiceInstance.Comments.EXTENDED,
                at.ciPaths());
    }

    private static List<ToolRepository> toolRepositories(final ProjectFile file) {
        return file.toolRepositories().stream()
                .map(
                        entry ->
                                new ToolRepository(
                                        Objects.requireNonNull(
                                                entry.ecosystem(), "checked: ecosystem"),
                                        Objects.requireNonNull(entry.name(), "checked: name"),
                                        Objects.requireNonNull(entry.url(), "checked: url"),
                                        entry.credential()))
                .toList();
    }

    private static Map<String, Map<String, Object>> extensions(final ProjectFile file) {
        final Map<String, Map<String, Object>> read = new LinkedHashMap<>();
        file.extensions()
                .forEach(
                        (adapter, block) -> {
                            final Map<String, Object> values = new LinkedHashMap<>();
                            ((Map<?, ?>) block)
                                    .forEach(
                                            (key, value) ->
                                                    values.put(
                                                            String.valueOf(key),
                                                            Objects.requireNonNull(value)));
                            read.put(adapter, java.util.Collections.unmodifiableMap(values));
                        });
        return read;
    }

    /**
     * Returns each provider's model, with the file that named it: the project's, unless a
     * repository's own file set it. A label goes with its model, so a repository's model takes no
     * label from the project's.
     *
     * @param file The file, checked.
     * @param sources Each value's path to the file that set it; empty for the project's alone.
     */
    private static Map<String, ModelDefault> providers(
            final ProjectFile file, final Map<String, String> sources) {
        final Map<String, ModelDefault> read = new LinkedHashMap<>();
        file.providers()
                .forEach(
                        (provider, entry) -> {
                            final String path = "providers." + provider;
                            final String modelBy =
                                    sources.getOrDefault(path + ".model", PROJECT_SOURCE);
                            final String labelBy =
                                    sources.getOrDefault(path + ".label", PROJECT_SOURCE);
                            // A later file's label would name the model of an earlier one.
                            if (entry.label() != null
                                    && !labelBy.equals(modelBy)
                                    && !PROJECT_SOURCE.equals(labelBy)) {
                                throw new ProjectException(
                                        labelBy
                                                + ": '"
                                                + path
                                                + ".label' is set without '"
                                                + path
                                                + ".model'; a label belongs to the model"
                                                + " written beside it");
                            }
                            read.put(
                                    provider,
                                    new ModelDefault(
                                            Objects.requireNonNull(
                                                    entry.model(), "checked: " + path + ".model"),
                                            entry.label() == null || !labelBy.equals(modelBy)
                                                    ? ""
                                                    : entry.label(),
                                            PROJECT_SOURCE.equals(modelBy)
                                                    ? ModelDefault.PROJECT
                                                    : ModelDefault.REPOSITORY));
                        });
        return read;
    }

    /** Where the project's own values come from in a merge's sources. */
    private static final String PROJECT_SOURCE = RepositorySettings.PROJECT;

    private static Limits limits(org.fuin.porelo.core.project.file.@Nullable Limits limits) {
        if (limits == null) {
            return Limits.defaults();
        }
        final String memory = limits.memory();
        final String cpus = limits.cpus();
        final Integer pids = limits.pids();
        final String handIn = limits.handIn();
        final Integer subagents = limits.subagents();
        final String passOn = limits.passOn();
        final Integer reports = limits.reports();
        final Integer shown = limits.shown();
        final String shownBytes = limits.shownBytes();
        final String takeOut = limits.takeOut();
        // 'none' is how a project opts out on purpose, which reads differently from having
        // forgotten to set one.
        return new Limits(
                memory == null ? Limits.DEFAULT_MEMORY : Limits.NONE.equals(memory) ? null : memory,
                cpus == null ? Limits.DEFAULT_CPUS : Limits.NONE.equals(cpus) ? null : cpus,
                pids == null ? Limits.DEFAULT_PIDS : pids,
                handIn == null ? Limits.DEFAULT_HAND_IN : Limits.bytes(handIn, "limits.hand_in"),
                subagents == null ? 0 : subagents,
                passOn == null ? Limits.DEFAULT_PASS_ON : Limits.passOn(passOn, "limits.pass_on"),
                // Read at each report, so a changed bound holds for the next one.
                reports == null ? 0 : reports,
                // Read at each Show, as the reports' bound is.
                shown == null ? 0 : shown,
                shownBytes == null
                        ? Limits.DEFAULT_SHOWN_BYTES
                        : Limits.bytes(shownBytes, "limits.shown_bytes"),
                takeOut == null
                        ? Limits.DEFAULT_TAKE_OUT
                        : Limits.bytes(takeOut, "limits.take_out"));
    }

    private static Egress egress(org.fuin.porelo.core.project.file.@Nullable Egress egress) {
        return egress == null
                ? Egress.none()
                : new Egress(
                        egress.sets(), egress.domains(), egress.refused(), egress.hostServices());
    }

    private static Mail mail(org.fuin.porelo.core.project.file.@Nullable Mail mail) {
        if (mail == null) {
            return Mail.none();
        }
        final List<Mail.Peer> peers = new ArrayList<>();
        mail.peers()
                .forEach(
                        (name, peer) -> {
                            final Integer perDay = peer.perDay();
                            peers.add(
                                    new Mail.Peer(
                                            name,
                                            text(peer.address()),
                                            // Vouched is the narrower promise - it skips the check
                                            // on the way in - so an omitted trust level is the
                                            // wider one rather than the convenient one.
                                            peer.trust() == null
                                                    ? Mail.Peer.EXTERNAL
                                                    : text(peer.trust()),
                                            perDay == null ? Mail.Peer.DEFAULT_PER_DAY : perDay,
                                            peer.mode()));
                        });
        final Map<String, Object> transports = new LinkedHashMap<>();
        mail.transports()
                .forEach((scheme, transport) -> transports.put(scheme, transport.settings()));
        final org.fuin.porelo.core.project.file.Mail.Rules rules = mail.rules();
        return new Mail(
                List.copyOf(peers),
                java.util.Collections.unmodifiableMap(transports),
                "reporting".equals(mail.outgoingFilter()),
                rules == null
                        ? Mail.Rules.UNSAID
                        : new Mail.Rules(rules.project(), rules.room(), rules.others()));
    }

    private static List<Repository> repositories(
            final Map<String, RepositoryEntry> entries, final String projectReview) {
        final List<Repository> read = new ArrayList<>();
        // A repository names no image, egress or limits: its image is its own file's, and what a
        // task may reach or consume is the project's alone.
        entries.forEach(
                (name, entry) ->
                        read.add(
                                new Repository(
                                        name,
                                        blankless(entry.upstream()),
                                        text(entry.description()),
                                        entry.agent(),
                                        entry.nickname(),
                                        branch(entry.branch()),
                                        // A repository that names no review of its own takes the
                                        // project's.
                                        Objects.requireNonNullElse(entry.review(), projectReview),
                                        blankless(entry.central()))));
        return List.copyOf(read);
    }

    private static @Nullable Builds builds(
            org.fuin.porelo.core.project.file.@Nullable Builds builds) {
        if (builds == null) {
            return null;
        }
        return new Builds(
                text(builds.adapter()),
                text(builds.address()),
                text(builds.api()),
                builds.logs() == null ? Builds.FAILURE : text(builds.logs()),
                builds.credential());
    }

    private static Parameters parameters(
            Map<String, org.fuin.porelo.core.project.file.Parameter> declared) {
        final Map<String, Parameter> read = new LinkedHashMap<>();
        declared.forEach(
                (name, one) -> {
                    final String env = one.env();
                    read.put(
                            name,
                            new Parameter(
                                    name,
                                    text(one.description()),
                                    Boolean.TRUE.equals(one.list()),
                                    one.values(),
                                    one.pattern(),
                                    one.defaultValue(),
                                    Boolean.TRUE.equals(one.required()),
                                    env == null
                                            ? Parameter.defaultEnv(name)
                                            : Parameter.NO_ENV.equals(env) ? null : env));
                });
        return new Parameters(read);
    }

    private static @Nullable BranchScheme branch(
            org.fuin.porelo.core.project.file.@Nullable BranchScheme branch) {
        if (branch == null) {
            return null;
        }
        final String template = branch.template();
        final String pattern = branch.pattern();
        return new BranchScheme(
                template == null ? BranchScheme.DEFAULT.template() : template,
                pattern == null ? BranchScheme.DEFAULT.pattern() : pattern);
    }

    private static String review(@Nullable String review) {
        return review == null ? Repository.REVIEW_OPTIONAL : review;
    }

    /**
     * Tells whether a central address is one a row with this upstream may name: the host's forge
     * names a repository after its central one, so the two must end alike.
     *
     * @param central The central address.
     * @param upstream The upstream's address, or empty for none.
     * @return Whether it fits.
     */
    public static boolean centralFits(final String central, final String upstream) {
        return upstream.isEmpty() || lastName(upstream).equals(lastName(central));
    }

    private static String lastName(String address) {
        final String bare = address.replaceFirst("/+$", "").replaceFirst("\\.git$", "");
        return bare.substring(Math.max(bare.lastIndexOf('/'), bare.lastIndexOf(':')) + 1);
    }

    private static @Nullable String blankless(@Nullable String value) {
        return value == null || value.isBlank() ? null : value;
    }

    private static String text(@Nullable String value) {
        return value == null ? "" : value;
    }
}
