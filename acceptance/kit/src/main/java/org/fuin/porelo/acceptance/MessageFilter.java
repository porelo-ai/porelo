package org.fuin.porelo.acceptance;

import io.cucumber.java.Before;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Properties;
import java.util.Set;
import java.util.regex.Pattern;
import org.fuin.porelo.machines.Ssh;

/**
 * Installs the message filter into each account of the run, before its first scenario.
 *
 * <p><strong>Without it a task's outbox never empties.</strong> Porelo sends nothing a filter has
 * not passed, so a run without one fails the first scenario that talks, as something else. So the
 * run stops at its start instead, naming the filter.
 *
 * <p><strong>Per account, never system-wide.</strong> The filter goes where Porelo looks first,
 * {@code $XDG_DATA_HOME/porelo/adapters/<name>/adapter}, executable by the account alone, where
 * {@code <name>} is the adapter name the filter's own {@code describe} gives: Porelo refuses an
 * adapter whose directory is named otherwise. The machine's own setup is left as it is.
 *
 * <p><strong>The newest snapshot.</strong> The kit's {@code message-filter.properties} names where
 * Artifactory keeps the packages; the run takes the newest snapshot there and the sha256
 * Artifactory names for it: a .deb where {@code dpkg-deb} is, an .rpm where {@code rpm2cpio} and
 * {@code cpio} are. The digest is checked before the package is unpacked, and a package that
 * differs leaves nothing executable. {@code PORELO_ACCEPTANCE_FILTER} and {@code
 * PORELO_ACCEPTANCE_FILTER_SHA256} name an executable on the machine and its digest instead, for a
 * filter not yet published.
 */
public final class MessageFilter {

    /** The filter's file name, as Porelo looks for it. */
    static final String FILTER = "porelo-message-sluice-filter";

    /** The resource naming where the filter's packages are published. */
    static final String ORIGIN = "org/fuin/porelo/acceptance/message-filter.properties";

    /** The environment variable naming an executable on the machine to install instead. */
    static final String OVERRIDE = "PORELO_ACCEPTANCE_FILTER";

    /** The environment variable holding that executable's sha256. */
    static final String OVERRIDE_SHA256 = "PORELO_ACCEPTANCE_FILTER_SHA256";

    private static final Pattern SHA256 = Pattern.compile("[0-9a-f]{64}");

    /** A repository and folder in Artifactory, without a step up. */
    private static final Pattern FOLDER =
            Pattern.compile("[A-Za-z0-9_-][A-Za-z0-9._-]*(/[A-Za-z0-9_-][A-Za-z0-9._-]*)*");

    /** A package's file name, with its version left open. */
    private static final Pattern NAME =
            Pattern.compile("[A-Za-z0-9._-]*\\{version\\}[A-Za-z0-9._-]*");

    /**
     * A program installed into each account from its newest published package, the way the filter
     * is.
     *
     * @param label What it is, as a failure names it.
     * @param name What it is called in a failure and in the line saying it was installed.
     * @param file Its file name in the account's directory.
     * @param origin The resource naming where its packages are published.
     * @param override The environment variable naming an executable on the machine instead.
     * @param overrideSha256 The environment variable holding that executable's sha256.
     * @param packaged Where the packages hold it, from their root.
     * @param directory The account's directory it goes into, for a POSIX shell; for an adapter the
     *     {@code adapters} directory, in which a directory of the adapter's own name is made.
     * @param adapter Whether it is an adapter, installed under the name its {@code describe} gives.
     */
    record Tool(
            String label,
            String name,
            String file,
            String origin,
            String override,
            String overrideSha256,
            String packaged,
            String directory,
            boolean adapter) {}

    /** The message filter, where Porelo looks for it first. */
    static final Tool THE_FILTER =
            new Tool(
                    "The message filter",
                    FILTER,
                    "adapter",
                    ORIGIN,
                    OVERRIDE,
                    OVERRIDE_SHA256,
                    "usr/libexec/porelo/adapters/sluice/adapter",
                    "${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters",
                    true);

    /** The accounts each tool was installed into in this run, as tool and account. */
    private static final Set<String> INSTALLED = new HashSet<>();

    /** Why a tool's install failed, so every later scenario of the account fails the same way. */
    private static final Map<String, String> FAILED = new HashMap<>();

    /** Where each tool comes from in this run, so every account gets the same build. */
    private static final Map<String, Source> SOURCES = new HashMap<>();

    /** Where the filter comes from. */
    sealed interface Source permits Published, Override {}

    /**
     * One published package.
     *
     * @param url Its https address.
     * @param sha256 The package's digest.
     */
    record Package(String url, String sha256) {}

    /**
     * The newest published packages in both formats; the machine's tools choose which one.
     *
     * @param deb The .deb, unpacked with {@code dpkg-deb}.
     * @param rpm The .rpm, unpacked with {@code rpm2cpio} and {@code cpio}.
     */
    record Published(Package deb, Package rpm) implements Source {}

    /**
     * An executable already on the machine.
     *
     * @param path Its absolute path there.
     * @param sha256 The executable's digest.
     */
    record Override(String path, String sha256) implements Source {}

    /**
     * Installs the filter into the account this scenario runs as, the first time that account is
     * seen in the run.
     *
     * @throws IOException If the machine cannot be reached.
     * @throws AssertionError If the filter cannot be installed; it names the filter and where it
     *     was to come from.
     */
    @Before(order = 0)
    public void installIntoTheAccount() throws IOException {
        install(THE_FILTER, Accounts.forThisThread());
    }

    /**
     * Installs a tool into an account, the first time that account is seen for it in the run.
     *
     * @param tool The tool.
     * @param account The account the scenario runs as.
     * @throws IOException If the machine cannot be reached.
     * @throws AssertionError If the tool cannot be installed; it names the tool and where it was to
     *     come from.
     */
    static synchronized void install(Tool tool, String account) throws IOException {
        final String key = tool.name() + " " + account;
        if (INSTALLED.contains(key)) {
            return;
        }
        final String failed = FAILED.get(key);
        if (failed != null) {
            throw new AssertionError(failed);
        }
        final Source source;
        try {
            source =
                    SOURCES.computeIfAbsent(
                            tool.name(),
                            name ->
                                    source(
                                            tool,
                                            of(processor(), origin(tool)),
                                            System.getenv(),
                                            Artifactory::https));
        } catch (AssertionError ex) {
            FAILED.put(key, Objects.requireNonNullElse(ex.getMessage(), tool.name()));
            throw ex;
        }
        final Ssh.Output output = Machine.shared().run(command(tool, source));
        if (output.status() != 0) {
            final String failure = failure(tool, source, account, output.all().strip());
            FAILED.put(key, failure);
            throw new AssertionError(failure);
        }
        INSTALLED.add(key);
    }

    /** Asks the test machine for its processor. */
    private static String processor() {
        final Ssh.Output asked;
        try {
            asked = Machine.shared().run("uname -m");
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        if (asked.status() != 0) {
            throw new AssertionError(
                    "the test machine does not name its processor: " + asked.all().strip());
        }
        return asked.all().strip();
    }

    /**
     * Names the packages for one processor, by each format's own word for it.
     *
     * @param processor The machine's, as {@code uname -m} says it.
     * @param origin Where the packages are published, {@code {processor}} left open in their names.
     * @return The same with the processor's names.
     * @throws AssertionError If no package is published for that processor.
     */
    static Properties of(String processor, Properties origin) {
        final String deb =
                switch (processor) {
                    case "x86_64" -> "amd64";
                    case "aarch64" -> "arm64";
                    default ->
                            throw new AssertionError(
                                    "no package is published for the test machine's processor "
                                            + processor);
                };
        final Properties named = new Properties();
        named.putAll(origin);
        named.computeIfPresent(
                "deb.name", (key, name) -> name.toString().replace("{processor}", deb));
        named.computeIfPresent(
                "rpm.name", (key, name) -> name.toString().replace("{processor}", processor));
        return named;
    }

    /**
     * Reads where the kit says the filter's packages are published.
     *
     * @return The properties, empty when the kit carries none.
     */
    static Properties origin() {
        return origin(THE_FILTER);
    }

    /**
     * Reads where the kit says a tool's packages are published.
     *
     * @param tool The tool.
     * @return The properties, empty when the kit carries none.
     */
    static Properties origin(Tool tool) {
        final Properties origin = new Properties();
        try (InputStream in =
                MessageFilter.class.getClassLoader().getResourceAsStream(tool.origin())) {
            if (in != null) {
                origin.load(in);
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return origin;
    }

    /**
     * Decides where the filter comes from: the override when it is set, the newest snapshot
     * otherwise.
     *
     * @param origin Where its packages are published.
     * @param environment The run's environment.
     * @param lookup How Artifactory is read.
     * @return The source.
     * @throws AssertionError If neither names a filter, one names it only in part, or Artifactory
     *     has none.
     */
    static Source source(
            Properties origin, Map<String, String> environment, Artifactory.Lookup lookup) {
        return source(THE_FILTER, origin, environment, lookup);
    }

    /**
     * Decides where a tool comes from: the override when it is set, the newest snapshot otherwise.
     *
     * @param tool The tool.
     * @param origin Where its packages are published.
     * @param environment The run's environment.
     * @param lookup How Artifactory is read.
     * @return The source.
     * @throws AssertionError If neither names the tool, one names it only in part, or Artifactory
     *     has none.
     */
    static Source source(
            Tool tool,
            Properties origin,
            Map<String, String> environment,
            Artifactory.Lookup lookup) {
        final String path = environment.getOrDefault(tool.override(), "").strip();
        final String pathSha256 = environment.getOrDefault(tool.overrideSha256(), "").strip();
        if (!path.isEmpty() || !pathSha256.isEmpty()) {
            if (!path.startsWith("/") || !SHA256.matcher(pathSha256).matches()) {
                throw new AssertionError(
                        tool.label()
                                + " "
                                + tool.name()
                                + " cannot be installed: set both "
                                + tool.override()
                                + " (an absolute path on the machine) and "
                                + tool.overrideSha256()
                                + " (its sha256, 64 lower-case hex digits), or neither.");
            }
            return new Override(path, pathSha256);
        }
        return new Published(
                published(tool, origin, "deb", lookup), published(tool, origin, "rpm", lookup));
    }

    /** Finds one format's newest snapshot, refusing an origin that names no https Artifactory. */
    private static Package published(
            Tool tool, Properties origin, String format, Artifactory.Lookup lookup) {
        final String base = origin.getProperty("artifactory", "").strip();
        final String folder = origin.getProperty(format + ".folder", "").strip();
        final String name = origin.getProperty(format + ".name", "").strip();
        if (!base.startsWith("https://")
                || !FOLDER.matcher(folder).matches()
                || !NAME.matcher(name).matches()) {
            throw new AssertionError(
                    tool.label()
                            + " "
                            + tool.name()
                            + " has no origin: "
                            + tool.origin()
                            + " names no https artifactory, "
                            + format
                            + ".folder and "
                            + format
                            + ".name with {version} for its package, and "
                            + tool.override()
                            + " is not set.");
        }
        try {
            return Artifactory.newest(lookup, base, folder, name);
        } catch (IOException | RuntimeException ex) {
            throw new AssertionError(
                    tool.label()
                            + " "
                            + tool.name()
                            + " has no "
                            + format
                            + " snapshot to install from "
                            + base
                            + "/"
                            + folder
                            + ", as "
                            + tool.origin()
                            + " names it: "
                            + ex.getMessage(),
                    ex);
        }
    }

    /**
     * Says why the install failed, with the packages it was to come from.
     *
     * @param source Where the filter was to come from.
     * @param account The account it was to be installed into.
     * @param output What the install wrote.
     * @return The failure's text.
     */
    static String failure(Source source, String account, String output) {
        return failure(THE_FILTER, source, account, output);
    }

    /**
     * Says why a tool's install failed, with the packages it was to come from.
     *
     * @param tool The tool.
     * @param source Where the tool was to come from.
     * @param account The account it was to be installed into.
     * @param output What the install wrote.
     * @return The failure's text.
     */
    static String failure(Tool tool, Source source, String account, String output) {
        final String from =
                switch (source) {
                    case Published published ->
                            "the newest snapshot "
                                    + published.deb().url()
                                    + " with sha256 "
                                    + published.deb().sha256()
                                    + " or "
                                    + published.rpm().url()
                                    + " with sha256 "
                                    + published.rpm().sha256()
                                    + ", found where "
                                    + tool.origin()
                                    + " names";
                    case Override local ->
                            tool.override() + " " + local.path() + " with sha256 " + local.sha256();
                };
        return tool.label()
                + " "
                + tool.name()
                + " could not be installed into account "
                + account
                + " from "
                + from
                + ": "
                + output;
    }

    /**
     * Builds the shell command that installs the filter into the account it runs as.
     *
     * <p>Everything happens in a private directory beside the target, and only a checked file is
     * made executable and moved into place. An adapter is asked {@code describe} first, as Porelo
     * asks it, within thirty seconds and 64 KiB, and is placed under the name it gives; a failed
     * describe or a name Porelo would refuse stops the install, and an older adapter stays as it is
     * until a checked one replaces it. Any other tool's older file is removed first, so a failure
     * leaves none.
     *
     * @param source Where the filter comes from.
     * @return The command, for a POSIX shell.
     */
    static String command(Source source) {
        return command(THE_FILTER, source);
    }

    /**
     * Builds the shell command that installs a tool into the account it runs as.
     *
     * @param tool The tool.
     * @param source Where it comes from.
     * @return The command, for a POSIX shell.
     */
    static String command(Tool tool, Source source) {
        final String inPackage = "\"$work/root/" + tool.packaged() + "\"";
        final String start =
                "fail() { printf '%s: %s\\n' '"
                        + tool.name()
                        + "' \"$1\" >&2; exit 1; };"
                        + " umask 077; dir=\""
                        + tool.directory()
                        + "\"; mkdir -p \"$dir\" || fail \"cannot create $dir\";"
                        + (tool.adapter()
                                ? ""
                                : " target=\"$dir/"
                                        + tool.file()
                                        + "\"; rm -f \"$target\" ||"
                                        + " fail \"cannot remove the older $target\";")
                        + " work=$(mktemp -d \"$dir/.install.XXXXXX\") || fail 'no work directory';"
                        + " trap 'rm -rf \"$work\"' EXIT;"
                        + " digest() { sha256sum \"$1\" | cut -d' ' -f1; }; ";
        final String fetch =
                switch (source) {
                    case Published published ->
                            "if command -v dpkg-deb >/dev/null 2>&1; then format=deb; url="
                                    + Shell.quote(published.deb().url())
                                    + "; sha256="
                                    + Shell.quote(published.deb().sha256())
                                    + "; elif command -v rpm2cpio >/dev/null 2>&1"
                                    + " && command -v cpio >/dev/null 2>&1; then format=rpm; url="
                                    + Shell.quote(published.rpm().url())
                                    + "; sha256="
                                    + Shell.quote(published.rpm().sha256())
                                    + "; else fail 'neither dpkg-deb nor rpm2cpio with cpio is"
                                    + " installed on this machine, and the published packages are a .deb"
                                    + " and an .rpm unpacked with them'; fi;"
                                    + " curl -fsSL --proto '=https' --tlsv1.2"
                                    + " --connect-timeout 30 --speed-limit 1024 --speed-time 60"
                                    + " --max-time 600 --retry 4 --retry-max-time 900 --retry-connrefused"
                                    + " -o \"$work/package\""
                                    + " \"$url\" || fail \"the download of $url failed\";"
                                    + " [ \"$(digest \"$work/package\")\" = \"$sha256\" ] || fail"
                                    + " \"the $format package's sha256 differs from Artifactory's; nothing"
                                    + " was unpacked\";"
                                    + " mkdir \"$work/root\" || fail 'no directory to unpack into';"
                                    + " if [ \"$format\" = deb ]; then dpkg-deb -x \"$work/package\""
                                    + " \"$work/root\"; else (cd \"$work/root\" && rpm2cpio"
                                    + " \"$work/package\" | cpio -idm --quiet); fi"
                                    + " || fail \"the $format package could not be unpacked\";"
                                    + " [ -f "
                                    + inPackage
                                    + " ] || fail 'the package holds no "
                                    + tool.packaged()
                                    + "'; cp "
                                    + inPackage
                                    + " \"$work/filter\" || fail 'cannot copy it out of the package';"
                                    + " chmod 0600 \"$work/filter\"; ";
                    case Override local ->
                            "cp "
                                    + Shell.quote(local.path())
                                    + " \"$work/filter\" || fail "
                                    + Shell.quote("cannot read " + local.path())
                                    + "; chmod 0600 \"$work/filter\";"
                                    + " [ \"$(digest \"$work/filter\")\" = "
                                    + Shell.quote(local.sha256())
                                    + " ] || fail "
                                    + Shell.quote(
                                            "the sha256 of "
                                                    + local.path()
                                                    + " differs from "
                                                    + OVERRIDE_SHA256)
                                    + "; ";
                };
        return start
                + fetch
                + (tool.adapter() ? named(tool) : "")
                + "chmod 0700 \"$work/filter\" && mv -f \"$work/filter\" \"$target\""
                + " || fail \"cannot place $target\"; printf '%s installed at %s\\n' '"
                + tool.name()
                + "' \"$target\"";
    }

    /**
     * Builds the part of an adapter's install that asks the checked file {@code describe} and sets
     * its directory to the name it gives, the way Porelo asks and checks it.
     */
    private static String named(Tool tool) {
        return "chmod 0700 \"$work/filter\";"
                + " command -v timeout >/dev/null 2>&1 || fail 'timeout is not installed on this"
                + " machine, and the adapter is asked describe within a time limit';"
                + " ( ulimit -f 128; timeout -k 5 30 \"$work/filter\" describe </dev/null"
                + " >\"$work/describe\" 2>\"$work/describe.err\" ) || fail \"the describe of the"
                + " adapter failed or took over 30 seconds or 64 KiB: $(head -c 300"
                + " \"$work/describe.err\")\";"
                + " name=$(tr -d '\\n' < \"$work/describe\" | grep -o"
                + " '\"adapter\"[[:space:]]*:[[:space:]]*\"[^\"]*\"' | head -1 | cut -d'\"' -f4);"
                + " case \"$name\" in ''|[!a-z]*|*[!a-z0-9-]*) fail \"its describe gives no valid"
                + " adapter name (a lower-case letter, then letters, digits and dashes): '$name'\";"
                + " esac; [ \"${#name}\" -le 63 ] || fail \"its describe gives an adapter name over 63"
                + " characters\";"
                + " mkdir -p \"$dir/$name\" || fail \"cannot create $dir/$name\";"
                + " target=\"$dir/$name/"
                + tool.file()
                + "\"; rm -f \"$target\" || fail \"cannot remove the older $target\"; ";
    }
}
