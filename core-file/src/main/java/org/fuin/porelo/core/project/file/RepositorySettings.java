package org.fuin.porelo.core.project.file;

import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.fuin.porelo.core.project.ProjectException;
import org.fuin.porelo.core.project.SnippetFiles;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.DumperOptions;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * A project file with the files of a repository added to it: the project's form, less what makes a
 * project the one it is, each value merged as {@link SettingsMerge} does, and the whole judged as
 * the project file is. The image lines stay the project's own: an added file's lines are read and
 * judged beside that file and joined after the project's where the image is chosen.
 */
public final class RepositorySettings {

    /** Where the project's own values come from, in every source list. */
    public static final String PROJECT = "the project";

    /** The one section whose presence is a value: empty, it asks for a view all the same. */
    private static final String VIEW = "view";

    /** What the presence of {@link #VIEW} is asked for as. */
    private static final String PRESENT = "{}";

    private static final String RUN = "run";
    private static final String RUN_FILE = "run_file";

    private RepositorySettings() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * A file that adds to the project's.
     *
     * @param source What it is called in a message and a source list, {@code porelo.yml of shop}.
     * @param text Its content.
     */
    public record Layer(String source, String text) {}

    /**
     * A value the added files set otherwise than the project, outside the image: what a machine is
     * asked to allow.
     *
     * @param key Its dotted path, a list's entry as {@code path[entry]}.
     * @param value What it is now, or {@code ""} when removed.
     * @param was What the project said, or {@code ""} when it is new.
     * @param removed Whether it was taken away.
     */
    public record Asked(String key, String value, String was, boolean removed) {}

    /**
     * A value an added file took away, and which file did.
     *
     * @param key Its dotted path, a list's entry as {@code path[entry]}.
     * @param by The file that took it away, as its layer's source names it.
     */
    public record Removal(String key, String by) {}

    /**
     * What the files make together.
     *
     * @param file The project file they make, judged.
     * @param asked What they set otherwise than the project, in the order written, removals last.
     * @param sources Each value's path to the file that set it.
     * @param removed What they took away and is not there again, in order.
     */
    public record Read(
            ProjectFile file,
            List<Asked> asked,
            Map<String, String> sources,
            List<Removal> removed) {}

    /**
     * Reads a project file and adds the given files to it.
     *
     * @param project The project file's content.
     * @param origin The project file, for messages.
     * @param snippets Where a {@code run_file} is read from, or {@code null} to check its name
     *     only.
     * @param layers The files that add to it, earliest first.
     * @return What they make.
     * @throws ProjectException If a file says what only the project may, or the merge refuses.
     * @throws ProjectFileException If what they make is no valid project file.
     */
    public static Read read(
            final Reader project,
            final String origin,
            final @Nullable SnippetFiles snippets,
            final List<Layer> layers) {
        final Node root = ProjectFileReader.root(project, origin);
        // Before the merge: it builds on the project's nodes.
        final Map<String, String> was = values(root);
        final List<SettingsMerge.Layer> all = new ArrayList<>();
        all.add(new SettingsMerge.Layer(PROJECT, root));
        final List<String> faults = new ArrayList<>(imagesTwice(PROJECT, root));
        for (final Layer layer : layers) {
            final Node added = Binding.compose(new StringReader(layer.text()), layer.source());
            faults.addAll(theProjects(layer.source(), added));
            faults.addAll(withoutImageLines(layer.source(), added));
            faults.addAll(imagesTwice(layer.source(), added));
            all.add(new SettingsMerge.Layer(layer.source(), added));
        }
        if (!faults.isEmpty()) {
            throw new ProjectException(String.join("; ", faults));
        }
        final SettingsMerge.Merged merged = SettingsMerge.merge(all);
        imagesOnce(merged.root());
        final Binding binding = new Binding(origin, Sections.PROJECT);
        final ProjectFile file = FileBinder.project(binding, merged.root());
        ProjectFileReader.refuse(binding);
        ProjectFileCheck.check(file, snippets).forEach(binding::fault);
        ProjectFileReader.refuse(binding);
        final Map<String, String> now = values(merged.root());
        return new Read(
                file,
                asked(was, now),
                sources(merged, all, now.containsKey(VIEW)),
                removals(merged, now.containsKey(VIEW)));
    }

    /** What the files took away: a later one may ask again for the view an earlier one took. */
    private static List<Removal> removals(final SettingsMerge.Merged merged, final boolean viewed) {
        return merged.removed().stream()
                .filter(each -> !VIEW.equals(each.path()) || !viewed)
                .map(each -> new Removal(each.path(), each.by()))
                .toList();
    }

    /**
     * What a repository's file makes of a project's view.
     *
     * @param view The view its tasks have, or {@code null} for none.
     * @param asked What of it the file sets otherwise than the project, removals last.
     * @param from Which file had the last word on it, as {@link #viewFrom} names it.
     */
    public record OwnView(
            org.fuin.porelo.core.project.@Nullable View view, List<Asked> asked, String from) {}

    /**
     * Returns which file had the last word on a view, also when it says what the project does or
     * takes the view away. A bare {@code view: {}} over a view that is there says nothing.
     *
     * @param sources Each value's path to the file that set it.
     * @param removed What the files took away, each with the file that did.
     * @return Its source, {@link #PROJECT} when no other file says anything of the view.
     */
    public static String viewFrom(final Map<String, String> sources, final List<Removal> removed) {
        final String browser = VIEW + ".browser";
        for (final String gone : List.of(VIEW, browser)) {
            for (final Removal each : removed) {
                if (gone.equals(each.key())) {
                    return each.by();
                }
            }
        }
        return sources.getOrDefault(browser, sources.getOrDefault(VIEW, PROJECT));
    }

    /**
     * Adds the {@code view} of a file to the one before it, and nothing else of the file.
     *
     * @param project The view it adds to, the project's own or what a file before it made of it, or
     *     {@code null} for none.
     * @param layer The file.
     * @return What they make together.
     * @throws ProjectException If the file is no YAML or the merge refuses.
     * @throws ProjectFileException If the section is wrong.
     */
    public static OwnView view(
            final org.fuin.porelo.core.project.@Nullable View project, final Layer layer) {
        final Node own =
                Binding.compose(
                        new StringReader(
                                project == null
                                        ? "{}"
                                        : "view: {browser: " + project.browser() + "}"),
                        PROJECT);
        final Node added =
                viewAlone(Binding.compose(new StringReader(layer.text()), layer.source()));
        final Map<String, String> was = values(Objects.requireNonNull(own, "a mapping composes"));
        final List<SettingsMerge.Layer> layers =
                List.of(
                        new SettingsMerge.Layer(PROJECT, own),
                        new SettingsMerge.Layer(layer.source(), added));
        final SettingsMerge.Merged both = SettingsMerge.merge(layers);
        final Node merged = both.root();
        final Binding binding = new Binding(layer.source(), Sections.PROJECT);
        final View view = FileBinder.view(binding, value(merged, VIEW));
        ProjectFileReader.refuse(binding);
        final Map<String, String> now = values(merged);
        return new OwnView(
                ProjectReader.view(view),
                asked(was, now),
                viewFrom(
                        sources(both, layers, now.containsKey(VIEW)),
                        removals(both, now.containsKey(VIEW))));
    }

    /** Whether a file writes {@code view} at all, a null that takes it away included. */
    static boolean namesView(final Node root) {
        return value(root, VIEW) != null;
    }

    /** A file's {@code view} with every other key left out. */
    private static MappingNode viewAlone(final @Nullable Node root) {
        final List<NodeTuple> kept =
                root instanceof MappingNode mapping
                        ? mapping.getValue().stream()
                                .filter(each -> VIEW.equals(text(each.getKeyNode())))
                                .toList()
                        : List.of();
        return new MappingNode(Tag.MAP, new ArrayList<>(kept), DumperOptions.FlowStyle.BLOCK);
    }

    /** Each value's source, the presence of a view named after the file that brought it. */
    private static Map<String, String> sources(
            final SettingsMerge.Merged merged,
            final List<SettingsMerge.Layer> layers,
            final boolean viewed) {
        if (!viewed) {
            return merged.sources();
        }
        String by = null;
        for (final SettingsMerge.Layer layer : layers) {
            final Node view = value(layer.root(), VIEW);
            if (view != null && Tag.NULL.equals(view.getTag())) {
                by = null;
            } else if (view != null && by == null) {
                by = layer.source();
            }
        }
        final Map<String, String> sources = new LinkedHashMap<>(merged.sources());
        sources.put(VIEW, Objects.requireNonNullElse(by, PROJECT));
        return java.util.Collections.unmodifiableMap(sources);
    }

    /**
     * Returns what a file says under {@code project}, before it is merged with anything.
     *
     * @param layer The file.
     * @param key The key, {@code central} for instance.
     * @return Its value, "" for one that says nothing, or {@code null} when the file does not name
     *     it.
     * @throws ProjectException If the file is no YAML or names it twice.
     */
    public static @Nullable String projectValue(final Layer layer, final String key) {
        String found = null;
        if (value(Binding.compose(new StringReader(layer.text()), layer.source()), "project")
                instanceof MappingNode section) {
            for (final NodeTuple tuple : section.getValue()) {
                if (!key.equals(text(tuple.getKeyNode()))) {
                    continue;
                }
                if (found != null) {
                    throw new ProjectException(
                            layer.source() + ": 'project." + key + "' is there twice");
                }
                found =
                        Tag.NULL.equals(tuple.getValueNode().getTag())
                                ? ""
                                : text(tuple.getValueNode()).strip();
            }
        }
        return found;
    }

    /** A repository adds to a project and never names, lists or becomes one. */
    private static List<String> theProjects(final String source, final @Nullable Node root) {
        final List<String> faults = new ArrayList<>();
        if (!(root instanceof MappingNode mapping)) {
            return faults;
        }
        for (final NodeTuple tuple : mapping.getValue()) {
            final String key = text(tuple.getKeyNode());
            // What a task may do through its MCP endpoint is signed with the project's file alone.
            if ("repositories".equals(key) || "mcp".equals(key)) {
                faults.add(theProjects(source, tuple.getKeyNode(), key));
            } else if ("project".equals(key)
                    && tuple.getValueNode() instanceof MappingNode section) {
                for (final NodeTuple inner : section.getValue()) {
                    final String name = text(inner.getKeyNode());
                    // Whether a credential in the workspace ends a start is not for the
                    // repository the agent pushes to, nor is whose kernel holds that agent.
                    if ("name".equals(name) || "secrets".equals(name) || "runtime".equals(name)) {
                        faults.add(theProjects(source, inner.getKeyNode(), "project." + name));
                    }
                }
            }
        }
        return faults;
    }

    /**
     * Takes a file's image lines out of what is merged: each file's lines are read beside that file
     * and follow the earlier ones in the image, so across files {@code run} and {@code run_file}
     * never meet, though within one file they still exclude each other.
     */
    private static List<String> withoutImageLines(final String source, final @Nullable Node root) {
        if (!(root instanceof MappingNode mapping)) {
            return List.of();
        }
        for (final NodeTuple tuple : mapping.getValue()) {
            if ("image".equals(text(tuple.getKeyNode()))
                    && tuple.getValueNode() instanceof MappingNode image) {
                final List<NodeTuple> lines =
                        image.getValue().stream()
                                .filter(
                                        each ->
                                                RUN.equals(text(each.getKeyNode()))
                                                        || RUN_FILE.equals(text(each.getKeyNode())))
                                .toList();
                image.getValue().removeAll(lines);
                if (lines.stream().map(each -> text(each.getKeyNode())).distinct().count() > 1) {
                    return List.of(
                            source
                                    + ", line "
                                    + (lines.getFirst().getKeyNode().getStartMark().getLine() + 1)
                                    + ": 'image.run' and 'image.run_file' are mutually exclusive");
                }
            }
        }
        return List.of();
    }

    /** One file names a container image once, as the project's own does. */
    private static List<String> imagesTwice(final String source, final @Nullable Node root) {
        final List<String> faults = new ArrayList<>();
        final Set<String> named = new HashSet<>();
        for (final Node image : containerImages(root)) {
            if (image instanceof ScalarNode && !named.add(text(image))) {
                faults.add(
                        source
                                + ", line "
                                + (image.getStartMark().getLine() + 1)
                                + ": 'containers.images' names '"
                                + ProjectFileCheck.shown(text(image))
                                + "' twice");
            }
        }
        return faults;
    }

    /** An image two files name is one image, not a fault neither file has. */
    private static void imagesOnce(final Node root) {
        final Set<String> named = new HashSet<>();
        containerImages(root)
                .removeIf(image -> image instanceof ScalarNode && !named.add(text(image)));
    }

    /** The entries of {@code containers.images}, as the tree holds them. */
    private static List<Node> containerImages(final @Nullable Node root) {
        return value(value(root, "containers"), "images") instanceof SequenceNode images
                ? images.getValue()
                : new ArrayList<>();
    }

    private static @Nullable Node value(final @Nullable Node node, final String key) {
        if (node instanceof MappingNode mapping) {
            for (final NodeTuple tuple : mapping.getValue()) {
                if (key.equals(text(tuple.getKeyNode()))) {
                    return tuple.getValueNode();
                }
            }
        }
        return null;
    }

    private static String theProjects(final String source, final Node at, final String key) {
        return source
                + ", line "
                + (at.getStartMark().getLine() + 1)
                + ": '"
                + key
                + "' is the project's to say, not a repository's";
    }

    /** The image is chosen and shown apart, so it is never asked here. */
    private static List<Asked> asked(final Map<String, String> was, final Map<String, String> now) {
        final List<Asked> asked = new ArrayList<>();
        now.forEach(
                (key, value) -> {
                    if (!image(key) && !Objects.equals(was.get(key), value)) {
                        asked.add(new Asked(key, value, was.getOrDefault(key, ""), false));
                    }
                });
        was.forEach(
                (key, value) -> {
                    if (!image(key) && !now.containsKey(key)) {
                        asked.add(new Asked(key, "", value, true));
                    }
                });
        return List.copyOf(asked);
    }

    private static boolean image(final String key) {
        return "image".equals(key) || key.startsWith("image.") || key.startsWith("image[");
    }

    /**
     * Every scalar under the root by its path, named as the merge names it, and a view's presence.
     */
    private static Map<String, String> values(final Node root) {
        final Map<String, String> values = new LinkedHashMap<>();
        values(root, "", values);
        return values;
    }

    private static void values(final Node node, final String path, final Map<String, String> into) {
        switch (node) {
            case MappingNode map -> {
                if (VIEW.equals(path)) {
                    into.put(path, PRESENT);
                }
                for (final NodeTuple tuple : map.getValue()) {
                    values(
                            tuple.getValueNode(),
                            Binding.join(path, text(tuple.getKeyNode())),
                            into);
                }
            }
            case SequenceNode list -> {
                for (int at = 0; at < list.getValue().size(); at++) {
                    final Node entry = list.getValue().get(at);
                    values(
                            entry,
                            path
                                    + "["
                                    + (entry instanceof ScalarNode scalar ? scalar.getValue() : at)
                                    + "]",
                            into);
                }
            }
            case ScalarNode scalar -> into.put(path, scalar.getValue());
            default -> {
                // Nothing else composes.
            }
        }
    }

    private static String text(final Node node) {
        return node instanceof ScalarNode scalar ? scalar.getValue() : "";
    }
}
