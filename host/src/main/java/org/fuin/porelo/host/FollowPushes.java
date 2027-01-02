package org.fuin.porelo.host;

import static org.fuin.porelo.host.HostJson.*;

import java.io.IOException;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Installs the existing forge hook before recording the repository's pre-judgment history. */
final class FollowPushes implements ProjectLanding.Arming {
    private final FollowContext c;

    FollowPushes(FollowContext context) {
        c = context;
    }

    private static final String SCRIPT =
            script("/var/lib/gitea", "/usr/local/libexec/porelo/pre-receive");

    /**
     * The arming as the forge's account runs it: it links the judge into each repository of the
     * project and lists the history of each it was not armed for yet. An argument after the project
     * names a repository armed already, and one with a {@code !} before it a repository to pass
     * over. A first argument of {@code =} and a name arms that repository alone; a {@code -} after
     * it lists what the objects on the standard input reach, one a line.
     *
     * <p>It never passes over a link: a linked {@code git} directory, organization or repository
     * stops it, and so does a forge hooks directory, forge hook, repository configuration or judge
     * that is a link rather than a plain directory, file or executable file. A link it made is
     * removed when it stops, so a stop leaves the repositories as they were.
     *
     * @param gitea The forge's own directory.
     * @param judge The judge each repository's hook links to.
     * @return The script.
     */
    static String script(final String gitea, final String judge) {
        return """
                made=""
                stop() { for link in $made; do rm -f "$link"; done; exit "$1"; }
                [ ! -L GITEA/git ] || exit 6
                [ -e GITEA/git/repositories ] || [ -L GITEA/git/repositories ] || exit 0
                [ -d GITEA/git/repositories ] && [ ! -L GITEA/git/repositories ] || exit 6
                organization="GITEA/git/repositories/$1"
                [ -e "$organization" ] || [ -L "$organization" ] || exit 0
                [ -d "$organization" ] && [ ! -L "$organization" ] && cd "$organization" || exit 6
                hooks="$(git config --file GITEA/home/.gitconfig core.hooksPath)" && [ -n "$hooks" ] || exit 4
                [ -d "$hooks" ] && [ ! -L "$hooks" ] && [ -f "$hooks/pre-receive" ] && [ ! -L "$hooks/pre-receive" ] && [ -x "$hooks/pre-receive" ] || exit 4
                grep -qxF 'custom_hooks_dir="./hooks/${hookname}.d"' "$hooks/pre-receive" || exit 4
                [ -f JUDGE ] && [ ! -L JUDGE ] && [ -x JUDGE ] || exit 5
                shift
                only="" found=""
                case "${1:-}" in =*) only="${1#=}"; shift ;; esac
                for repository in *.git .*.git; do
                  [ -z "$only" ] || [ "$repository" = "$only.git" ] || continue
                  [ -e "$repository" ] || [ -L "$repository" ] || continue
                  [ -d "$repository" ] && [ ! -L "$repository" ] || stop 5
                  case "$repository" in *[!a-z0-9._-]*) stop 5 ;; esac
                  name="${repository%.git}"
                  for known in "$@"; do [ "$known" = "!$name" ] && continue 2; done
                  [ ! -L "$repository/hooks" ] && [ ! -L "$repository/hooks/pre-receive.d" ] || stop 5
                  [ -f "$repository/config" ] && [ ! -L "$repository/config" ] || stop 5
                  git config --file "$repository/config" --get core.hooksPath > /dev/null; [ "$?" -eq 1 ] || stop 4
                  hook="$repository/hooks/pre-receive.d/porelo"
                  if [ ! -e "$hook" ] && [ ! -L "$hook" ]; then
                    mkdir -p "$repository/hooks/pre-receive.d" || stop 5
                    ln -s JUDGE "$hook" || stop 5
                    made="$made $hook"
                  fi
                  [ -L "$hook" ] && [ "$(readlink "$hook")" = JUDGE ] || stop 5
                  if [ -n "$only" ]; then
                    found=yes
                    printf "repository %s\\n" "$name"
                    [ "$#" -eq 0 ] || git --git-dir="$repository" rev-list --stdin || stop 3
                    continue
                  fi
                  for known in "$@"; do [ "$known" = "$name" ] && continue 2; done
                  printf "repository %s\\n" "$name"
                  git --git-dir="$repository" rev-list --all || stop 3
                done
                [ -z "$only" ] || [ -n "$found" ] || stop 5
                """
                .replace("GITEA", gitea)
                .replace("JUDGE", judge);
    }

    /**
     * Arms a project's repositories and records the history each held before.
     *
     * @param unfinished The repositories, as the forge keeps them on disk, whose landing is not
     *     settled: armed now, their commits would be taken as settled ones.
     */
    void arm(String project, String account, Set<String> unfinished) throws IOException {
        final Path directory = directory(project);
        final Set<String> recorded = new java.util.TreeSet<>();
        if (c.files.exists(directory)) {
            for (Path path : c.files.list(directory)) {
                final String name = path.getFileName().toString();
                if (!name.matches("[a-z0-9._-]{1,100}\\.jsonl")) {
                    throw new HostRefusal(73, directory + " holds an unknown entry");
                }
                if (armed(path)) {
                    recorded.add(name.substring(0, name.length() - 6));
                }
            }
        }
        final List<String> arguments = new ArrayList<>(recorded);
        unfinished.forEach(name -> arguments.add("!" + name));
        arm(
                project,
                account,
                arguments,
                "",
                name -> !recorded.contains(name) && !unfinished.contains(name));
    }

    @Override
    public boolean armed(String project, String repository) throws IOException {
        final Path path = directory(project).resolve(ProjectReadKeys.lower(repository) + ".jsonl");
        return c.files.exists(path) && armed(path);
    }

    private boolean armed(Path ledger) throws IOException {
        final Set<Object> verdicts = new java.util.HashSet<>();
        read(ledger, row -> verdicts.add(String.valueOf(row.get("verdict"))));
        return verdicts.contains("armed");
    }

    @Override
    public void arm(
            String account, String project, String repository, java.util.Collection<String> objects)
            throws IOException {
        final String name = ProjectReadKeys.lower(repository);
        final List<String> arguments = new ArrayList<>(List.of("=" + name));
        if (!objects.isEmpty()) {
            arguments.add("-");
        }
        // More than a command line holds.
        final String listed =
                new java.util.LinkedHashSet<>(objects)
                        .stream()
                                .map(object -> object + "\n")
                                .collect(java.util.stream.Collectors.joining());
        if (!arm(project, account, arguments, listed, name::equals).contains(name)) {
            throw new HostRefusal(69, "the forge could not arm " + project + "/" + name);
        }
    }

    private Path directory(String project) {
        final Path directory = c.path("/var/lib/porelo-host/arrivals/" + project);
        c.host.check(ProjectFiles.parent(directory), 73, false, true, 0700);
        c.host.check(directory, 73, false, true, 0700);
        return directory;
    }

    /** Runs the script and records each history it lists, which must be one that was asked for. */
    private Set<String> arm(
            String project,
            String account,
            List<String> asked,
            String objects,
            java.util.function.Predicate<String> expected)
            throws IOException {
        final Path directory = directory(project);
        final List<String> arguments = new ArrayList<>(List.of("sh", "-c", SCRIPT, "sh", project));
        arguments.addAll(asked);
        final var result =
                c.runtime.collect(
                        account,
                        arguments,
                        objects.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        if (result.exitCode() == 4) {
            throw new HostRefusal(
                    69,
                    "Forgejo's shared pre-receive hook would not run the judge for a repository of "
                            + project);
        }
        if (result.exitCode() != 0) {
            throw new HostRefusal(69, "the forge could not arm the project's repositories");
        }
        final Map<String, List<String>> histories = new LinkedHashMap<>();
        String current = null;
        for (String line : result.output().lines().toList()) {
            if (line.startsWith("repository ")) {
                current = line.substring(11);
                if (!current.matches("[a-z0-9._-]{1,100}")
                        || histories.containsKey(current)
                        || !expected.test(current)) {
                    throw new HostRefusal(69, "the forge lists an invalid repository");
                }
                histories.put(current, new ArrayList<>());
            } else if (current != null && line.matches(HostRecords.COMMIT)) {
                java.util.Objects.requireNonNull(
                                histories.get(current),
                                "A history line follows its repository header")
                        .add(line);
            } else {
                throw new HostRefusal(69, "the forge lists an invalid repository history");
            }
        }
        final String stamp =
                DateTimeFormatter.ofPattern("uuuu-MM-dd'T'HH:mm:ss'Z'")
                        .withZone(java.time.ZoneOffset.UTC)
                        .format(c.clock.instant());
        for (var entry : histories.entrySet()) {
            c.directories(directory, 0700);
            c.host.check(directory, 73, true, true, 0700);
            final Path path = directory.resolve(entry.getKey() + ".jsonl");
            final Set<String> pending = new java.util.LinkedHashSet<>(entry.getValue());
            if (c.files.exists(path)) {
                read(
                        path,
                        row -> {
                            if (row.get("commit") instanceof String commit) pending.remove(commit);
                        });
            }
            final StringBuilder text = new StringBuilder();
            for (String commit : pending) {
                text.append(
                                ProjectRecords.pythonJson(
                                        fields(
                                                "commit",
                                                commit,
                                                "verdict",
                                                "migrated",
                                                "arrived",
                                                stamp),
                                        true))
                        .append('\n');
            }
            text.append(
                            ProjectRecords.pythonJson(
                                    fields("verdict", "armed", "arrived", stamp), true))
                    .append('\n');
            new HostPush(c.host, c.runtime, c.clock)
                    .recordArming(
                            project,
                            entry.getKey(),
                            text.toString()
                                    .lines()
                                    .map(
                                            line ->
                                                    object(
                                                            ProjectRecords.json(
                                                                    line,
                                                                    "invalid arming record",
                                                                    73)))
                                    .toList());
        }
        return histories.keySet();
    }

    private void read(
            Path path,
            java.util.function.Consumer<Map<String, @org.jspecify.annotations.Nullable Object>>
                    consume)
            throws IOException {
        c.host.check(path, 73, true, false, 0600);
        try (var lock = HostConfigurationLock.acquire(path, true);
                var source =
                        new java.io.BufferedInputStream(
                                java.nio.file.Files.newInputStream(lock.descriptorPath()))) {
            c.host.checkOpened(lock.descriptorPath(), 0600);
            final var line = new java.io.ByteArrayOutputStream();
            int value;
            while ((value = source.read()) != -1) {
                if (value == '\n') {
                    final String content =
                            java.nio.charset.StandardCharsets.UTF_8
                                    .newDecoder()
                                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                                    .decode(java.nio.ByteBuffer.wrap(line.toByteArray()))
                                    .toString();
                    consume.accept(
                            object(
                                    ProjectRecords.json(
                                            content,
                                            path + " holds a malformed verdict line",
                                            73)));
                    line.reset();
                } else {
                    if (line.size() >= 128 * 1024)
                        throw new HostRefusal(73, path + " holds an oversized verdict line");
                    line.write(value);
                }
            }
            if (line.size() != 0)
                throw new HostRefusal(73, path + " holds an incomplete verdict line");
        }
    }
}
