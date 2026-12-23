package org.fuin.porelo.wire.adapter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.contracts.adapter.adapter.ApiAlias;
import org.fuin.porelo.contracts.adapter.adapter.DescribeAnswer;
import org.fuin.porelo.contracts.adapter.adapter.KnownHost;
import org.fuin.porelo.contracts.adapter.adapter.RevocationHints;
import org.fuin.porelo.contracts.adapter.common.Git;
import org.fuin.porelo.contracts.adapter.common.Service;
import org.fuin.porelo.contracts.base.Fault;
import org.fuin.porelo.contracts.base.Reading;
import org.jspecify.annotations.Nullable;

/**
 * Turns Porelo's checked describe into the contract's record and back, for the {@code describe}
 * mode and the call alike.
 *
 * <p>A describe is an adapter's own word, so a member that is missing or of the wrong form is
 * refused by its name and never by its value.
 */
public final class AdapterRecords {

    /** A version as a describe gives it: the major and the minor. */
    private static final Pattern VERSION =
            Pattern.compile("(0|[1-9][0-9]{0,8})\\.(0|[1-9][0-9]{0,8})");

    /** The place of a fault in one of the services. */
    private static final Pattern SERVICE = Pattern.compile("services\\[(\\d+)](?:\\.(\\w+).*)?");

    /** The most characters of a git address an adapter names. */
    private static final int MOST_ADDRESS = 256;

    /** A git address holds no whitespace and no control character. */
    private static final Pattern ADDRESS = Pattern.compile("[^\\s\\p{Cntrl}]+");

    /** The facts that are one text each. */
    private static final Set<String> TEXTS =
            Set.of(
                    "keySettingsPage",
                    "accountKeysPage",
                    "deployKeysPage",
                    "pullRequestRef",
                    "gitUserName",
                    "displayName");

    private AdapterRecords() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Returns a description as the contract's answer.
     *
     * @param description The description.
     * @return The answer, only the members declared in it.
     */
    public static DescribeAnswer answer(final AdapterDescription description) {
        final ForgeFacts facts = description.facts();
        final ForgeFacts.RevocationHints hints = facts.revocationHints();
        final List<String> addresses = description.gitAddresses();
        return new DescribeAnswer(
                description.adapter(),
                description.services().stream().map(AdapterRecords::service).toList(),
                addresses.isEmpty() ? null : new Git(addresses),
                orNull(facts.ciPaths()),
                orNull(
                        facts.apiAliases().stream()
                                .map(each -> new ApiAlias(each.web(), each.api()))
                                .toList()),
                hints == null
                        ? null
                        : new RevocationHints(
                                hints.byClientPrefix().isEmpty() ? null : hints.byClientPrefix(),
                                hints.fallback()),
                facts.keySettingsPage(),
                facts.accountKeysPage(),
                facts.deployKeysPage(),
                facts.pullRequestRef(),
                facts.gitUserName(),
                facts.displayName(),
                orNull(
                        facts.knownHosts().stream()
                                .map(each -> new KnownHost(each.host(), each.label()))
                                .toList()));
    }

    /**
     * Returns the contract's answer as a description.
     *
     * @param answer The answer.
     * @param executable What answered, for the message when it names no adapter.
     * @return The description, not yet {@link AdapterDescription#checked(List)}.
     * @throws AdapterRefused {@link AdapterRefused.Reason#DESCRIBE_MALFORMED}.
     */
    public static AdapterDescription description(
            final DescribeAnswer answer, final String executable) {
        return description(answer, executable, Map.of());
    }

    /** The describe's document, every member that is declared. */
    static Map<String, Object> document(final AdapterDescription description) {
        final Map<String, Object> document = new LinkedHashMap<>();
        for (final Map.Entry<String, @Nullable Object> each :
                answer(description).toDocument().entrySet()) {
            final Object value = each.getValue();
            if (value != null) {
                document.put(each.getKey(), value);
            }
        }
        return document;
    }

    /** Reads a describe's document; see {@link AdapterDescription#parse(Map, String)}. */
    static AdapterDescription parse(final Map<?, ?> document, final String executable) {
        final String adapter = adapter(document.get("adapter"), executable);
        final Map<Object, @Nullable Object> given = new LinkedHashMap<>(document);
        if (!(given.get("git") instanceof Map<?, ?>)) {
            given.remove("git");
        }
        final Map<Integer, Older> older = new LinkedHashMap<>();
        if (given.get("services") instanceof List<?> services) {
            given.put("services", withTextVersions(services, older, adapter));
        }
        final Reading<DescribeAnswer> read = DescribeAnswer.read(given);
        if (!read.faults().isEmpty()) {
            throw refused(read.faults().getFirst(), given, adapter);
        }
        return description(read.orThrow(), executable, older);
    }

    /** The major and minor of a service described in the older form. */
    private record Older(int major, int minor) {}

    /**
     * The services with each version that is a whole number, the older form, written as the text it
     * stands for, so that the rest of such a describe is read as any other.
     */
    private static List<@Nullable Object> withTextVersions(
            final List<?> services, final Map<Integer, Older> older, final String adapter) {
        final List<@Nullable Object> texts = new ArrayList<>();
        for (int index = 0; index < services.size(); index++) {
            final Object each = services.get(index);
            if (each instanceof Map<?, ?> service) {
                final OptionalInt major = whole(service.get("version"));
                if (major.isPresent()) {
                    final Older form = new Older(major.getAsInt(), olderMinor(service, adapter));
                    older.put(index, form);
                    final Map<Object, @Nullable Object> text = new LinkedHashMap<>(service);
                    text.put("version", form.major() + "." + form.minor());
                    texts.add(text);
                    continue;
                }
            }
            texts.add(each);
        }
        return texts;
    }

    private static int olderMinor(final Map<?, ?> service, final String adapter) {
        if (service.get("minor") == null) {
            return 0;
        }
        return whole(service.get("minor"))
                .orElseThrow(
                        () ->
                                AdapterDescription.malformed(
                                        adapter,
                                        "names the service "
                                                + shown(service.get("name"))
                                                + " with a minor that is no whole number of 0 or"
                                                + " more"));
    }

    /** A whole number of 0 or more within an int, or empty for anything else. */
    private static OptionalInt whole(final @Nullable Object value) {
        // A parser gives a number as a double where it is not asked for exact ones.
        if (value instanceof Long || value instanceof Integer || value instanceof Double) {
            final double number = ((Number) value).doubleValue();
            if (number >= 0 && number <= Integer.MAX_VALUE && number == Math.rint(number)) {
                return OptionalInt.of((int) number);
            }
        }
        return OptionalInt.empty();
    }

    private static AdapterDescription description(
            final DescribeAnswer answer, final String executable, final Map<Integer, Older> older) {
        final String adapter = adapter(answer.adapter(), executable);
        final List<AdapterDescription.Service> services = new ArrayList<>();
        for (int index = 0; index < answer.services().size(); index++) {
            services.add(service(answer.services().get(index), older.get(index), adapter));
        }
        final Git git = answer.git();
        final List<String> addresses = git == null ? List.of() : git.addresses();
        for (final String address : addresses) {
            if (address.isBlank()) {
                throw AdapterDescription.malformed(
                        adapter, "gives a list of git addresses holding a non-text");
            }
            if (address.length() > MOST_ADDRESS || !ADDRESS.matcher(address).matches()) {
                throw AdapterDescription.malformed(adapter, "names a git address that is not one");
            }
        }
        return new AdapterDescription(adapter, services, addresses, facts(answer).checked(adapter));
    }

    private static ForgeFacts facts(final DescribeAnswer answer) {
        final RevocationHints hints = answer.revocationHints();
        return new ForgeFacts(
                orEmpty(answer.ciPaths()),
                orEmpty(answer.apiAliases()).stream()
                        .map(each -> new ForgeFacts.ApiAlias(each.web(), each.api()))
                        .toList(),
                hints == null
                        ? null
                        : new ForgeFacts.RevocationHints(
                                Objects.requireNonNullElse(hints.byClientPrefix(), Map.of()),
                                hints.default_()),
                answer.keySettingsPage(),
                orEmpty(answer.knownHosts()).stream()
                        .map(each -> new ForgeFacts.KnownHost(each.host(), each.label()))
                        .toList(),
                answer.accountKeysPage(),
                answer.deployKeysPage(),
                answer.pullRequestRef(),
                answer.gitUserName(),
                answer.displayName());
    }

    private static Service service(final AdapterDescription.Service service) {
        return new Service(
                service.name(),
                service.contract(),
                service.version() + "." + service.minor(),
                service.functions(),
                service.credentialKinds());
    }

    private static AdapterDescription.Service service(
            final Service service, final @Nullable Older older, final String adapter) {
        if (service.name().isEmpty()) {
            throw AdapterDescription.malformed(adapter, "names a service without a name");
        }
        if (service.contract().isEmpty()) {
            throw withoutContract(service.name(), adapter);
        }
        if (!isName(service.name()) || !isName(service.contract())) {
            throw AdapterDescription.malformed(
                    adapter, "names a service or contract that is no name");
        }
        final int major;
        final int minor;
        if (older == null) {
            final Matcher version = VERSION.matcher(service.version());
            if (!version.matches()) {
                throw withoutVersion(service.name(), adapter);
            }
            major = Integer.parseInt(version.group(1));
            minor = Integer.parseInt(version.group(2));
        } else {
            major = older.major();
            minor = older.minor();
        }
        return new AdapterDescription.Service(
                service.name(),
                service.contract(),
                major,
                minor,
                names(service.functions(), "functions", adapter),
                names(service.credentialKinds(), "credentialKinds", adapter),
                older != null);
    }

    private static List<String> names(
            final List<String> names, final String what, final String adapter) {
        for (final String each : names) {
            if (each.isBlank()) {
                throw AdapterDescription.malformed(
                        adapter, "gives a list of " + what + " holding a non-text");
            }
            if (!isName(each)) {
                throw AdapterDescription.malformed(
                        adapter, "gives a list of " + what + " holding a non-name");
            }
        }
        return names;
    }

    private static String adapter(final @Nullable Object name, final String executable) {
        if (!(name instanceof String text) || text.isBlank()) {
            throw AdapterDescription.malformed(executable, "describes itself without a name");
        }
        if (!isName(text)) {
            throw AdapterDescription.malformed(
                    executable, "describes itself with a name that is no name");
        }
        return text;
    }

    /** Refuses a member that could not be read, in the words of what it is for. */
    private static AdapterRefused refused(
            final Fault fault, final Map<?, ?> document, final String adapter) {
        final String place = fault.place();
        final Matcher service = SERVICE.matcher(place);
        if (service.matches()) {
            final Object given =
                    document.get("services") instanceof List<?> services
                            ? services.get(Integer.parseInt(service.group(1)))
                            : null;
            return serviceRefused(
                    service.group(2), given instanceof Map<?, ?> map ? map : Map.of(), adapter);
        }
        if (place.equals("services")) {
            return AdapterDescription.malformed(adapter, "gives no list of services");
        }
        if (place.equals("git") || place.startsWith("git.")) {
            return AdapterDescription.malformed(
                    adapter,
                    place.endsWith("]")
                            ? "gives a list of git addresses holding a non-text"
                            : "gives no list of git addresses");
        }
        return factRefused(place, document, adapter);
    }

    private static AdapterRefused serviceRefused(
            final @Nullable String member, final Map<?, ?> service, final String adapter) {
        if (member == null) {
            return AdapterDescription.malformed(adapter, "names a service that is not one");
        }
        return switch (member) {
            case "name" -> AdapterDescription.malformed(adapter, "names a service without a name");
            case "contract" -> withoutContract(service.get("name"), adapter);
            case "version" -> withoutVersion(service.get("name"), adapter);
            default ->
                    AdapterDescription.malformed(
                            adapter,
                            service.get(member) instanceof List<?>
                                    ? "gives a list of " + member + " holding a non-text"
                                    : "gives no list of " + member);
        };
    }

    private static AdapterRefused factRefused(
            final String place, final Map<?, ?> document, final String adapter) {
        final String member = place.split("[.\\[]", 2)[0];
        final String what;
        if (member.equals("revocationHints")) {
            // The place of anything below the prefixes is the prefixes themselves.
            what =
                    document.get(member) instanceof Map<?, ?> hints
                                    && (place.endsWith(".default")
                                            || hints.get("byClientPrefix") instanceof Map<?, ?>)
                            ? "holds a value that is no text"
                            : "holds an entry that is no object";
        } else if (place.equals(member)) {
            what = TEXTS.contains(member) ? "holds a value that is no text" : "is no list";
        } else {
            what =
                    place.endsWith("]") && !member.equals("ciPaths")
                            ? "holds an entry that is no object"
                            : "holds a value that is no text";
        }
        return ForgeFacts.malformed(adapter, member, what);
    }

    private static AdapterRefused withoutContract(
            final @Nullable Object name, final String adapter) {
        return AdapterDescription.malformed(
                adapter, "names the service " + shown(name) + " without a contract");
    }

    private static AdapterRefused withoutVersion(
            final @Nullable Object name, final String adapter) {
        return AdapterDescription.malformed(
                adapter,
                "names the service "
                        + shown(name)
                        + " without a version that is a major and a minor, such as 1.0");
    }

    /** A name a message may carry, since it was checked as one. */
    private static String shown(final @Nullable Object name) {
        return name instanceof String text && isName(text) ? text : "(unnamed)";
    }

    private static boolean isName(final String text) {
        return AdapterDescription.NAME.matcher(text).matches();
    }

    private static <T> @Nullable List<T> orNull(final List<T> list) {
        return list.isEmpty() ? null : list;
    }

    private static <T> List<T> orEmpty(final @Nullable List<T> list) {
        return list == null ? List.of() : list;
    }
}
