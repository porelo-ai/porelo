package org.fuin.porelo.ci;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Element;
import org.w3c.dom.Node;

/**
 * Assigns reactor modules and App tests to the CI's parts, refusing gaps and overlap. The workflow
 * runs this one file with the JDK's source launcher, before anything is compiled, so it uses the
 * JDK alone.
 */
public final class UnitTestParts {
    private static final String APP = "apps/app";
    private static final Pattern TEST =
            Pattern.compile("(?:Test.*|.*Test|.*Tests|.*TestCase)\\.java");

    private UnitTestParts() {}

    private record Entry(int part, String kind, String name) {}

    private record Plan(List<Entry> entries, List<Integer> app, int count) {}

    private static Plan plan(Path file) throws Exception {
        final List<Entry> entries = new ArrayList<>();
        final List<Integer> app = new ArrayList<>();
        boolean appSeen = false;
        int highest = 0;
        for (String line : Files.readAllLines(file)) {
            line = line.split("#", 2)[0].strip();
            if (line.isEmpty()) continue;
            final String[] words = line.split("\\s+");
            if (words[0].equals("app")) {
                if (appSeen) throw new IllegalArgumentException("App parts repeat");
                appSeen = true;
                for (int i = 1; i < words.length; i++) {
                    final int part = Integer.parseInt(words[i]);
                    if (part < 1 || app.contains(part))
                        throw new IllegalArgumentException("App parts repeat or are invalid");
                    app.add(part);
                    highest = Math.max(highest, part);
                }
            } else {
                if (words.length != 3 || !(words[1].equals("module") || words[1].equals("class"))) {
                    throw new IllegalArgumentException("invalid part list line: " + line);
                }
                final int part = Integer.parseInt(words[0]);
                if (part < 1) throw new IllegalArgumentException("invalid part number");
                entries.add(new Entry(part, words[1], words[2]));
                highest = Math.max(highest, part);
            }
        }
        if (highest == 0) throw new IllegalArgumentException("empty part list");
        for (int part = 1; part <= highest; part++) {
            final int id = part;
            if (!app.contains(id)
                    && entries.stream()
                            .noneMatch(e -> e.part() == id && e.kind().equals("module"))) {
                throw new IllegalArgumentException(
                        "part count and part list differ: missing part " + id);
            }
        }
        return new Plan(entries, app, highest);
    }

    private static List<Element> children(Element parent, String name) {
        final List<Element> result = new ArrayList<>();
        for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
            if (node instanceof Element element && element.getTagName().equals(name))
                result.add(element);
        }
        return result;
    }

    private static void modules(Element owner, String directory, Path root, TreeSet<String> found)
            throws Exception {
        for (Element modules : children(owner, "modules")) {
            for (Element module : children(modules, "module")) {
                reactor(
                        root,
                        Path.of(directory)
                                .resolve(module.getTextContent().strip())
                                .normalize()
                                .toString(),
                        found);
            }
        }
    }

    private static void reactor(Path root, String directory, TreeSet<String> found)
            throws Exception {
        if (!found.add(directory))
            throw new IllegalArgumentException("reactor module appears twice: " + directory);
        final DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        final Element pom =
                factory.newDocumentBuilder()
                        .parse(root.resolve(directory).resolve("pom.xml").toFile())
                        .getDocumentElement();
        modules(pom, directory, root, found);
        for (Element profiles : children(pom, "profiles")) {
            for (Element profile : children(profiles, "profile")) {
                if (children(profile, "id").stream()
                        .anyMatch(id -> id.getTextContent().strip().equals("tools")))
                    modules(profile, directory, root, found);
            }
        }
    }

    private static List<String> classes(Path root) throws Exception {
        final Path source = root.resolve(APP).resolve("src/test/java");
        try (var files = Files.walk(source)) {
            return files.filter(Files::isRegularFile)
                    .filter(p -> TEST.matcher(p.getFileName().toString()).matches())
                    .map(
                            p ->
                                    source.relativize(p)
                                            .toString()
                                            .replace('/', '.')
                                            .replace('\\', '.')
                                            .replaceFirst("\\.java$", ""))
                    .sorted()
                    .toList();
        }
    }

    private static Map<Integer, List<String>> checked(
            Plan plan, TreeSet<String> modules, List<String> classes) throws Exception {
        final List<String> problems = new ArrayList<>();
        final Map<Integer, List<String>> selected = new LinkedHashMap<>();
        for (int part = 1; part <= plan.count(); part++) selected.put(part, new ArrayList<>());
        final Map<String, Integer> counts = new HashMap<>();
        for (Entry entry : plan.entries()) {
            if (entry.kind().equals("module")) {
                counts.merge(entry.name(), 1, Integer::sum);
                if (!modules.contains(entry.name()))
                    problems.add("unknown reactor module: " + entry.name());
                if (plan.app().contains(entry.part()) && !entry.name().equals(APP))
                    problems.add("an App test part also owns other modules");
                if (entry.name().equals(APP) && !plan.app().contains(entry.part()))
                    problems.add("the App module owner is not an App test part");
            } else if (!classes.contains(entry.name()))
                problems.add("fixed App class does not exist: " + entry.name());
        }
        for (String module : modules) {
            final int count = counts.getOrDefault(module, 0);
            if (count != 1) problems.add("module " + module + ": " + count + " parts");
        }
        if (classes.isEmpty()) problems.add("no App test classes found");
        for (String name : classes) {
            final List<Integer> fixed =
                    plan.entries().stream()
                            .filter(e -> e.kind().equals("class") && e.name().equals(name))
                            .map(Entry::part)
                            .toList();
            List<Integer> owners = fixed;
            if (fixed.isEmpty() && !plan.app().isEmpty()) {
                // The first four SHA-256 bytes of the UTF-8 fully qualified class name,
                // unsigned and big-endian, modulo the number of App parts. Unlike a process
                // hash, this assignment is stable between machines and invocations.
                final byte[] digest =
                        MessageDigest.getInstance("SHA-256")
                                .digest(name.getBytes(StandardCharsets.UTF_8));
                final long hash = Integer.toUnsignedLong(ByteBuffer.wrap(digest).getInt());
                owners = List.of(plan.app().get((int) (hash % plan.app().size())));
            }
            int count = 0;
            for (int owner : owners) {
                if (plan.app().contains(owner)) {
                    selected.get(owner).add(name);
                    count++;
                }
            }
            if (count != 1) problems.add("App class " + name + ": " + count + " parts");
        }
        for (int part : plan.app()) {
            if (selected.get(part).isEmpty())
                problems.add(
                        "App part "
                                + part
                                + " has no classes; an empty Surefire includes file can select"
                                + " defaults");
        }
        if (!problems.isEmpty()) throw new IllegalArgumentException(String.join("\n", problems));
        return selected;
    }

    /** Runs directly with the pinned JDK's source-file launcher. */
    public static void main(String[] args) throws Exception {
        try {
            Path root = Path.of("").toAbsolutePath();
            if (!Files.isDirectory(root.resolve("ci-check"))) root = root.getParent();
            Path file = root.resolve("ci-check/test-parts");
            final List<String> command = new ArrayList<>();
            for (int i = 0; i < args.length; i++) {
                if (args[i].equals("--root")) root = Path.of(args[++i]);
                else if (args[i].equals("--plan")) file = Path.of(args[++i]);
                else command.add(args[i]);
            }
            final Plan plan = plan(file);
            final TreeSet<String> modules = new TreeSet<>();
            reactor(root, ".", modules);
            final List<String> classes = classes(root);
            final Map<Integer, List<String>> selected = checked(plan, modules, classes);
            if (command.equals(List.of("prepare"))) {
                final Path output = Files.createDirectories(root.resolve("target/test-parts"));
                for (int part : plan.app()) {
                    // JUnit discovers nested tests through the selected enclosing class.
                    Files.write(
                            output.resolve(part + ".includes"),
                            selected.get(part).stream()
                                    .map(name -> name.replace('.', '/') + ".java")
                                    .toList());
                }
                System.out.println("prepared " + plan.app().size() + " App includes files");
            } else if (command.size() == 2 && command.getFirst().equals("modules")) {
                final int part = Integer.parseInt(command.get(1));
                if (!selected.containsKey(part))
                    throw new IllegalArgumentException("name a part in the part list");
                System.out.println(
                        String.join(
                                ",",
                                plan.app().contains(part)
                                        ? List.of(APP)
                                        : plan.entries().stream()
                                                .filter(
                                                        e ->
                                                                e.part() == part
                                                                        && e.kind()
                                                                                .equals("module"))
                                                .map(Entry::name)
                                                .toList()));
            } else if (command.equals(List.of("check"))) {
                System.out.println(
                        modules.size()
                                + " reactor modules and "
                                + classes.size()
                                + " App test classes each in exactly one of "
                                + plan.count()
                                + " parts");
            } else throw new IllegalArgumentException("use prepare, modules <part> or check");
        } catch (IllegalArgumentException ex) {
            System.err.println(ex.getMessage());
            System.exit(1);
        }
    }
}
