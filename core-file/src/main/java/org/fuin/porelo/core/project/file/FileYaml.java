package org.fuin.porelo.core.project.file;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.representer.Representer;

/**
 * Turns the file models into the maps SnakeYAML writes, in the order the reader knows the keys,
 * leaving out whatever the model leaves out.
 */
final class FileYaml {

    private FileYaml() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Writes a tree of maps, lists and values as block YAML.
     *
     * @param tree The tree; only maps, lists, strings, integers and booleans.
     * @return The text.
     */
    static String dump(final Map<String, Object> tree) {
        final DumperOptions options = new DumperOptions();
        options.setDefaultFlowStyle(DumperOptions.FlowStyle.BLOCK);
        options.setIndent(2);
        options.setIndicatorIndent(2);
        options.setIndentWithIndicator(true);
        options.setSplitLines(false);
        options.setWidth(Integer.MAX_VALUE);
        return new Yaml(new Representer(options), options).dump(tree);
    }

    /**
     * Refuses a model the check finds a fault in, since only a usable file is written.
     *
     * @param faults What the check found.
     * @throws ProjectFileException When it found anything.
     */
    static void refuse(final List<Fault> faults) {
        if (!faults.isEmpty()) {
            throw new ProjectFileException(
                    faults.stream().map(fault -> "not written: " + fault.message()).toList());
        }
    }

    static Map<String, Object> project(final ProjectFile file) {
        final Map<String, Object> top = new LinkedHashMap<>();
        final ProjectInfo info = file.project();
        if (info != null) {
            final Map<String, Object> project = new LinkedHashMap<>();
            put(project, "name", info.name());
            put(project, "description", info.description());
            put(project, "security_class", info.securityClass());
            put(project, "central", info.upstream());
            put(project, "review", info.review());
            put(project, "nickname", info.nickname());
            put(project, "short", info.shortName());
            put(project, "secrets", info.secrets());
            put(project, "runtime", info.runtime());
            top.put("project", project);
        }
        final Map<String, Object> repositories = new LinkedHashMap<>();
        file.repositories().forEach((name, entry) -> repositories.put(name, repository(entry)));
        put(top, "repositories", repositories);
        if (file.image() != null) {
            top.put("image", image(file.image()));
        }
        if (file.build() != null) {
            final Map<String, Object> build = new LinkedHashMap<>();
            put(build, "package_sources", file.build().packageSources());
            top.put("build", build);
        }
        if (file.containers() != null) {
            final Map<String, Object> containers = new LinkedHashMap<>();
            put(containers, "images", file.containers().images());
            top.put("containers", containers);
        }
        view(top, file.view());
        if (file.egress() != null) {
            final Map<String, Object> egress = new LinkedHashMap<>();
            put(egress, "sets", file.egress().sets());
            put(egress, "domains", file.egress().domains());
            put(egress, "host_services", file.egress().hostServices());
            put(egress, "refused", file.egress().refused());
            top.put("egress", egress);
        }
        if (file.limits() != null) {
            final Map<String, Object> limits = new LinkedHashMap<>();
            put(limits, "memory", file.limits().memory());
            put(limits, "pids", file.limits().pids());
            put(limits, "cpus", file.limits().cpus());
            put(limits, "hand_in", file.limits().handIn());
            put(limits, "take_out", file.limits().takeOut());
            put(limits, "subagents", file.limits().subagents());
            put(limits, "pass_on", file.limits().passOn());
            put(limits, "reports", file.limits().reports());
            put(limits, "shown", file.limits().shown());
            put(limits, "shown_bytes", file.limits().shownBytes());
            top.put("limits", limits);
        }
        if (file.mail() != null) {
            top.put("mail", mail(file.mail()));
        }
        put(top, "credentials", file.credentials());
        put(top, "mcp_servers", file.mcpServers());
        if (file.builds() != null) {
            final Map<String, Object> builds = new LinkedHashMap<>();
            put(builds, "adapter", file.builds().adapter());
            put(builds, "address", file.builds().address());
            put(builds, "api", file.builds().api());
            put(builds, "logs", file.builds().logs());
            put(builds, "credential", file.builds().credential());
            top.put("builds", builds);
        }
        serviceAt(top, "git", file.git());
        serviceAt(top, "reviews", file.reviews());
        final Map<String, Object> parameters = new LinkedHashMap<>();
        file.parameters().forEach((name, parameter) -> parameters.put(name, parameter(parameter)));
        put(top, "parameters", parameters);
        if (file.branch() != null) {
            top.put("branch", branch(file.branch()));
        }
        if (file.commits() != null) {
            final Map<String, Object> commits = new LinkedHashMap<>();
            put(commits, "trailers", new LinkedHashMap<String, Object>(file.commits().trailers()));
            top.put("commits", commits);
        }
        if (file.baseBranch() != null) {
            top.put("base_branch", file.baseBranch());
        }
        final Mcp mcp = file.mcp();
        if (mcp != null) {
            final Map<String, Object> section = new LinkedHashMap<>();
            put(section, "methods", mcp.methods());
            if (mcp.agents() != null) {
                // Kept when empty, which allows no agent, unlike leaving it out; a name with
                // nothing under it is written so, and read back as taking any model.
                section.put("agents", new LinkedHashMap<>(mcp.agents()));
            }
            put(section, "tasks", mcp.tasks());
            put(section, "minutes", mcp.minutes());
            top.put("mcp", section);
        }
        put(top, "signed", file.signed());
        final Map<String, Object> tools = new LinkedHashMap<>();
        file.tools()
                .forEach(
                        (service, entry) -> {
                            final Map<String, Object> each = new LinkedHashMap<>();
                            put(each, "tools", entry.tools());
                            put(each, "patterns", entry.patterns());
                            put(each, "access", entry.access());
                            put(each, "resources", names(entry.resources()));
                            put(each, "prompts", names(entry.prompts()));
                            put(each, "sampling", entry.sampling());
                            tools.put(service, each);
                        });
        put(top, "tools", tools);
        final Map<String, Object> providers = new LinkedHashMap<>();
        file.providers()
                .forEach(
                        (name, entry) -> {
                            final Map<String, Object> each = new LinkedHashMap<>();
                            put(each, "model", entry.model());
                            put(each, "label", entry.label());
                            providers.put(name, each);
                        });
        put(top, "providers", providers);
        final List<Map<String, Object>> toolRepositories = new java.util.ArrayList<>();
        for (final ToolRepositoryEntry entry : file.toolRepositories()) {
            final Map<String, Object> each = new LinkedHashMap<>();
            put(each, "ecosystem", entry.ecosystem());
            put(each, "name", entry.name());
            put(each, "url", entry.url());
            put(each, "credential", entry.credential());
            toolRepositories.add(each);
        }
        put(top, "tool_repositories", toolRepositories);
        final Map<String, Object> extensions = new LinkedHashMap<>();
        file.extensions().forEach((adapter, block) -> extensions.put(adapter, plain(block)));
        put(top, "extensions", extensions);
        return top;
    }

    private static Map<String, Object> names(final ToolsEntry.@Nullable Names names) {
        final Map<String, Object> each = new LinkedHashMap<>();
        if (names != null) {
            put(each, "names", names.names());
            put(each, "patterns", names.patterns());
        }
        return each;
    }

    static Map<String, Object> repository(final RepositoryFile file) {
        final Map<String, Object> top = new LinkedHashMap<>();
        if (file.image() != null) {
            top.put("image", image(file.image()));
        }
        view(top, file.view());
        return top;
    }

    /** Kept when empty: the section alone asks for a view. */
    private static void view(final Map<String, Object> top, final @Nullable View view) {
        if (view != null) {
            final Map<String, Object> section = new LinkedHashMap<>();
            put(section, "browser", view.browser());
            top.put("view", section);
        }
    }

    private static Map<String, Object> repository(final RepositoryEntry entry) {
        final Map<String, Object> repository = new LinkedHashMap<>();
        // A row names its central. An 'upstream' read from a file not yet renamed keeps its old
        // name
        // where it says something 'central' does not, as written as 'central' it would be placed
        // anew on a host.
        if (entry.upstream() != null && !entry.upstream().equals(entry.central())) {
            put(repository, "upstream", entry.upstream());
        }
        put(repository, "central", entry.central());
        put(repository, "review", entry.review());
        put(repository, "description", entry.description());
        put(repository, "agent", entry.agent());
        put(repository, "nickname", entry.nickname());
        put(repository, "maturity", entry.maturity());
        if (entry.branch() != null) {
            repository.put("branch", branch(entry.branch()));
        }
        return repository;
    }

    private static Map<String, Object> image(final Image image) {
        final Map<String, Object> written = new LinkedHashMap<>();
        put(written, "from", image.from());
        put(written, "env", image.env());
        put(written, "run", image.run());
        put(written, "run_file", image.runFile());
        return written;
    }

    private static Map<String, Object> mail(final Mail mail) {
        final Map<String, Object> written = new LinkedHashMap<>();
        final Map<String, Object> peers = new LinkedHashMap<>();
        mail.peers()
                .forEach(
                        (name, peer) -> {
                            final Map<String, Object> each = new LinkedHashMap<>();
                            put(each, "address", peer.address());
                            put(each, "trust", peer.trust());
                            put(each, "per_day", peer.perDay());
                            put(each, "mode", peer.mode());
                            peers.put(name, each);
                        });
        put(written, "peers", peers);
        if (mail.rules() != null) {
            final Map<String, Object> rules = new LinkedHashMap<>();
            put(rules, "project", mail.rules().project());
            put(rules, "room", mail.rules().room());
            put(rules, "others", mail.rules().others());
            written.put("rules", rules);
        }
        put(written, "outgoing_filter", mail.outgoingFilter());
        final Map<String, Object> transports = new LinkedHashMap<>();
        mail.transports()
                .forEach(
                        (scheme, transport) ->
                                transports.put(scheme, new LinkedHashMap<>(transport.settings())));
        put(written, "transports", transports);
        return written;
    }

    private static Map<String, Object> parameter(final Parameter parameter) {
        final Map<String, Object> written = new LinkedHashMap<>();
        put(written, "description", parameter.description());
        if (parameter.values() != null) {
            written.put("values", parameter.values());
        }
        put(written, "pattern", parameter.pattern());
        if (Boolean.TRUE.equals(parameter.list())) {
            put(written, "list", true);
        }
        final java.util.List<String> defaults = parameter.defaultValue();
        if (defaults != null) {
            written.put(
                    "default",
                    Boolean.TRUE.equals(parameter.list()) || defaults.size() != 1
                            ? defaults
                            : defaults.get(0));
        }
        put(written, "required", parameter.required());
        put(written, "env", parameter.env());
        return written;
    }

    private static Map<String, Object> branch(final BranchScheme branch) {
        final Map<String, Object> written = new LinkedHashMap<>();
        put(written, "template", branch.template());
        put(written, "pattern", branch.pattern());
        return written;
    }

    /** A block of plain values, copied so the writer's own types are the ones it writes. */
    private static Object plain(final Object value) {
        if (value instanceof Map<?, ?> map) {
            final Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, each) -> copy.put(String.valueOf(key), plain(each)));
            return copy;
        }
        if (value instanceof List<?> list) {
            return list.stream().map(FileYaml::plain).toList();
        }
        return value;
    }

    /** Puts a value the model holds; an absent one, or an empty list or map, is not written. */
    private static void serviceAt(
            final Map<String, Object> top, final String key, final @Nullable ServiceAt at) {
        if (at == null) {
            return;
        }
        final Map<String, Object> section = new LinkedHashMap<>();
        put(section, "adapter", at.adapter());
        put(section, "address", at.address());
        put(section, "credential", at.credential());
        put(section, "comments", at.comments());
        put(section, "ci_paths", at.ciPaths());
        top.put(key, section);
    }

    private static void put(
            final Map<String, Object> map, final String key, final @Nullable Object value) {
        if (value == null
                || value instanceof List<?> list && list.isEmpty()
                || value instanceof Map<?, ?> each && each.isEmpty()) {
            return;
        }
        map.put(key, value instanceof Map<?, ?> each ? new LinkedHashMap<>(each) : value);
    }
}
