package org.fuin.porelo.ecosystem.stub;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.base.JsonException;
import org.fuin.porelo.ecosystem.api.Detection;
import org.fuin.porelo.ecosystem.api.Ecosystem;
import org.fuin.porelo.ecosystem.api.EcosystemContracts;
import org.fuin.porelo.ecosystem.api.EcosystemMain;
import org.fuin.porelo.ecosystem.api.EcosystemRefused;
import org.fuin.porelo.ecosystem.api.File;
import org.fuin.porelo.ecosystem.api.Finding;
import org.fuin.porelo.ecosystem.api.NotOffered;
import org.fuin.porelo.ecosystem.api.Offer;
import org.fuin.porelo.ecosystem.api.OfferGone;
import org.fuin.porelo.ecosystem.api.Offers;
import org.fuin.porelo.ecosystem.api.ProjectKind;
import org.fuin.porelo.ecosystem.api.Repository;
import org.fuin.porelo.ecosystem.api.Resolution;
import org.fuin.porelo.ecosystem.api.Tool;
import org.fuin.porelo.ecosystem.api.ToolAsk;
import org.fuin.porelo.ecosystem.api.Unplaced;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;
import org.jspecify.annotations.Nullable;

/**
 * A build-tool plugin for the tests: it answers from a file instead of a build tool, read again on
 * every call, so a test changes what it says by writing the file.
 *
 * <p>The file is {@code answers.json} beside the executable, or what {@code
 * PORELO_ECOSYSTEM_STUB_ANSWERS} names, and holds the contract's answers as they go on the wire:
 *
 * <pre>
 * {"detect": {"kind": {"key": "java", "name": "Java"},
 *             "findings": [{"part": "TOOLS", "key": "java.version", "value": "25", "file": "pom.xml", "line": 14,
 *                           "origin": "CHECKOUT", "unknown": false, "note": ""}],
 *             "tools": [{"key": "java", "name": "Java", "version": "25", "failure": "",
 *                        "asks": [{"value": "25", "file": "pom.xml", "line": 14, "origin": "CHECKOUT"}],
 *                        "findings": ["java.version"]}],
 *             "unplaced": [{"file": "pom.xml", "line": 40, "note": "…", "failure": false}]},
 *  "resolve": {"findings": [{"part": "TOOLS", "key": "run.java", "value": "RUN …", "file": "pom.xml", "line": 14,
 *                            "origin": "CHECKOUT", "unknown": false, "note": ""}],
 *              "tools": []},
 *  "configure": {"files": [{"path": ".stub/settings", "content": "…", "ownerOnly": false}]},
 *  "offered": {"offers": [{"id": "corp", "address": "https://127.0.0.1:8443/maven/", "addressFrom": "YOURS",
 *                          "kind": "basic", "login": "builder", "header": "", "file": ".m2/settings.xml", "line": 7,
 *                          "origin": "YOURS", "typed": false}],
 *              "notOffered": [{"id": "old", "reason": "no login", "file": ".m2/settings.xml", "line": 12,
 *                              "origin": "YOURS"}],
 *              "secrets": {"corp": "a plain secret"}},
 *  "refuse": {"reason": "UNREADABLE", "detail": "…"},
 *  "end": {"code": 3, "says": "java.lang.IllegalStateException: …"}}
 * </pre>
 *
 * A {@code detect} without a {@code kind} is of the kind "Stub", tools left out are none, and an
 * unplaced value without {@code failure} is a remark. Without {@code detect} it recognizes nothing,
 * without {@code resolve} it cannot say, without {@code configure} it writes no file, and without
 * {@code offered} it offers no credential. An offer's id is answered a secret from {@code secrets},
 * and is gone when it has none or only typed offers, as an id no offer has is. It opens no
 * connection, {@code resolve} included. A {@code refuse} refuses every call, and an {@code end}
 * prints what it says and ends the process with its code at any call, unanswered. A file it cannot
 * read or understand is {@code Unreadable}.
 */
public final class StubEcosystem implements Ecosystem {

    /** The ecosystem this plugin serves, and the name its executable is installed under. */
    public static final String NAME = "stub-ecosystem";

    /**
     * The environment variable that names the answers, for a test that cannot write beside the
     * executable.
     */
    public static final String ANSWERS = "PORELO_ECOSYSTEM_STUB_ANSWERS";

    private final Path answers;

    /**
     * Constructor.
     *
     * @param answers The file to answer from.
     */
    public StubEcosystem(final Path answers) {
        this.answers = answers;
    }

    /**
     * Runs the stub as a plugin executable.
     *
     * @param arguments {@code describe}, or {@code serve <socket>}.
     */
    public static void main(final String[] arguments) {
        EcosystemMain.run(
                new StubEcosystem(
                        answers(
                                System.getenv(ANSWERS),
                                ProcessHandle.current().info().command().orElse(NAME))),
                arguments);
    }

    /**
     * Returns where the answers are.
     *
     * @param named What {@link #ANSWERS} says, or {@code null}.
     * @param command The running executable.
     * @return The file.
     */
    static Path answers(final @Nullable String named, final String command) {
        if (named != null && !named.isBlank()) {
            return Path.of(named);
        }
        final Path parent = Path.of(command).toAbsolutePath().getParent();
        return (parent == null ? Path.of(".") : parent).resolve("answers.json");
    }

    @Override
    public AdapterDescription describe() {
        return AdapterDescription.of(
                NAME,
                List.of(),
                AdapterDescription.Service.of(
                        EcosystemContracts.BUILD_TOOL,
                        List.of("basic", "header"),
                        "detect",
                        "configure",
                        "resolve",
                        "offered-credentials",
                        "offered-secret"));
    }

    @Override
    public Detection detect(final Path directory, final Path home) {
        if (!(read().get("detect") instanceof Map<?, ?> detect)) {
            throw new EcosystemRefused(EcosystemRefused.Reason.NOT_RECOGNIZED, "");
        }
        try {
            return new Detection(
                    detect.get("kind") instanceof Map<?, ?> kind
                            ? new ProjectKind(
                                    held(kind, "key", String.class),
                                    held(kind, "name", String.class))
                            : new ProjectKind("stub-ecosystem", "Stub ecosystem"),
                    listed(detect, "findings", StubEcosystem::finding),
                    tools(detect),
                    listed(detect, "unplaced", StubEcosystem::unplaced));
        } catch (IllegalArgumentException ex) {
            throw unreadable(ex.getMessage());
        }
    }

    @Override
    public Resolution resolve(
            final Path directory,
            final Path home,
            final List<Finding> findings,
            final List<Tool> tools) {
        if (!(read().get("resolve") instanceof Map<?, ?> resolve)) {
            throw new FunctionNotSupported("resolve");
        }
        try {
            return new Resolution(
                    listed(resolve, "findings", StubEcosystem::finding), tools(resolve));
        } catch (IllegalArgumentException ex) {
            throw unreadable(ex.getMessage());
        }
    }

    @Override
    public List<File> configure(final List<Repository> repositories) {
        if (!(read().get("configure") instanceof Map<?, ?> configure)) {
            return List.of();
        }
        try {
            return listed(configure, "files", StubEcosystem::file);
        } catch (IllegalArgumentException ex) {
            throw unreadable(ex.getMessage());
        }
    }

    @Override
    public Offers offeredCredentials(final Path directory, final Path home) {
        if (!(read().get("offered") instanceof Map<?, ?> offered)) {
            return Offers.none();
        }
        final List<Offer> offers = new java.util.ArrayList<>();
        for (final Map<?, ?> one : objects(offered, "offers")) {
            try {
                offers.add(
                        new Offer(
                                text(one, "id"),
                                text(one, "address"),
                                Offer.Named.valueOf(
                                        one.get("addressFrom") == null
                                                ? "YOURS"
                                                : text(one, "addressFrom")),
                                Offer.Kind.valueOf(text(one, "kind").toUpperCase(Locale.ROOT)),
                                text(one, "login"),
                                text(one, "header"),
                                text(one, "file"),
                                number(one, "line"),
                                origin(one),
                                Boolean.TRUE.equals(one.get("typed"))));
            } catch (IllegalArgumentException ex) {
                throw unreadable(ex.getMessage());
            }
        }
        final List<NotOffered> left = new java.util.ArrayList<>();
        for (final Map<?, ?> one : objects(offered, "notOffered")) {
            try {
                left.add(
                        new NotOffered(
                                text(one, "id"),
                                text(one, "reason"),
                                text(one, "file"),
                                number(one, "line"),
                                origin(one)));
            } catch (IllegalArgumentException ex) {
                throw unreadable(ex.getMessage());
            }
        }
        return new Offers(offers, left);
    }

    @Override
    public String offeredSecret(final Path directory, final Path home, final String id) {
        if (read().get("offered") instanceof Map<?, ?> offered
                && offered.get("secrets") instanceof Map<?, ?> secrets
                && secrets.get(id) instanceof String secret
                && !secret.isBlank()
                && objects(offered, "offers").stream()
                        .anyMatch(
                                one ->
                                        id.equals(text(one, "id"))
                                                && !Boolean.TRUE.equals(one.get("typed")))) {
            return secret;
        }
        throw new OfferGone(id);
    }

    private static Finding finding(final Map<?, ?> one) {
        return new Finding(
                Finding.Part.valueOf(held(one, "part", String.class)),
                held(one, "key", String.class),
                held(one, "value", String.class),
                held(one, "file", String.class),
                line(one),
                Finding.Origin.valueOf(held(one, "origin", String.class)),
                held(one, "unknown", Boolean.class),
                held(one, "note", String.class));
    }

    private static Unplaced unplaced(final Map<?, ?> one) {
        return new Unplaced(
                held(one, "file", String.class),
                line(one),
                held(one, "note", String.class),
                one.get("failure") != null && held(one, "failure", Boolean.class));
    }

    private static List<Tool> tools(final Map<?, ?> from) {
        return from.get("tools") == null ? List.of() : listed(from, "tools", StubEcosystem::tool);
    }

    private static Tool tool(final Map<?, ?> one) {
        return new Tool(
                held(one, "key", String.class),
                held(one, "name", String.class),
                held(one, "version", String.class),
                held(one, "failure", String.class),
                listed(one, "asks", StubEcosystem::ask),
                ((List<?>) held(one, "findings", List.class))
                        .stream().map(String::valueOf).toList());
    }

    private static ToolAsk ask(final Map<?, ?> one) {
        return new ToolAsk(
                held(one, "value", String.class),
                held(one, "file", String.class),
                line(one),
                Finding.Origin.valueOf(held(one, "origin", String.class)));
    }

    private static File file(final Map<?, ?> one) {
        return new File(
                held(one, "path", String.class),
                held(one, "content", String.class),
                held(one, "ownerOnly", Boolean.class));
    }

    private static int line(final Map<?, ?> one) {
        final Number line = held(one, "line", Number.class);
        if (line.intValue() != line.doubleValue()) {
            throw new IllegalArgumentException("no int line");
        }
        return line.intValue();
    }

    /** Reads a list of objects, refusing one that is missing or holds anything else. */
    private static <T> List<T> listed(
            final Map<?, ?> from, final String name, final Function<Map<?, ?>, T> read) {
        final List<T> all = new java.util.ArrayList<>();
        for (final Object each : held(from, name, List.class)) {
            if (!(each instanceof Map<?, ?> one)) {
                throw new IllegalArgumentException(name + " holds a non-object");
            }
            all.add(read.apply(one));
        }
        return all;
    }

    /** Returns a field a test must write, refusing one that is missing or of another type. */
    private static <T> T held(final Map<?, ?> from, final String name, final Class<T> type) {
        final Object value = from.get(name);
        if (!type.isInstance(value)) {
            throw new IllegalArgumentException("no " + type.getSimpleName() + " " + name);
        }
        return type.cast(value);
    }

    private List<Map<?, ?>> objects(final Map<?, ?> from, final String name) {
        if (from.get(name) == null) {
            return List.of();
        }
        if (!(from.get(name) instanceof List<?> listed)) {
            throw unreadable("offered holds no " + name + " list");
        }
        final List<Map<?, ?>> objects = new java.util.ArrayList<>();
        for (final Object each : listed) {
            if (!(each instanceof Map<?, ?> one)) {
                throw unreadable("an entry of " + name + " is no object");
            }
            objects.add(one);
        }
        return objects;
    }

    private static int number(final Map<?, ?> one, final String name) {
        return one.get(name) instanceof Number value ? value.intValue() : 0;
    }

    private static Offer.Origin origin(final Map<?, ?> one) {
        return Offer.Origin.valueOf(text(one, "origin"));
    }

    private static String text(final Map<?, ?> one, final String name) {
        return one.get(name) instanceof String value ? value : "";
    }

    private Map<?, ?> read() {
        final Object parsed;
        try {
            parsed = Json.parse(Files.readString(answers, StandardCharsets.UTF_8));
        } catch (IOException | JsonException ex) {
            throw unreadable("the stub has no answers at " + answers);
        }
        if (!(parsed instanceof Map<?, ?> read)) {
            throw unreadable(answers + " is not a JSON object");
        }
        if (read.get("end") instanceof Map<?, ?> end) {
            System.out.println(text(end, "says"));
            System.out.flush();
            // Halted, as a crash leaves it: no handler, no hook and no answer.
            Runtime.getRuntime().halt(number(end, "code"));
        }
        if (read.get("refuse") instanceof Map<?, ?> refuse) {
            throw new EcosystemRefused(
                    EcosystemRefused.Reason.valueOf(String.valueOf(refuse.get("reason"))),
                    refuse.get("detail") == null ? "" : String.valueOf(refuse.get("detail")));
        }
        return read;
    }

    private EcosystemRefused unreadable(final @Nullable String detail) {
        return new EcosystemRefused(EcosystemRefused.Reason.UNREADABLE, answers + ": " + detail);
    }
}
