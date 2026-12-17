package org.fuin.porelo.wire.adapter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import org.fuin.porelo.wire.varlink.VarlinkNumbers;
import org.jspecify.annotations.Nullable;

/**
 * What an adapter answers {@code org.fuin.porelo.Adapter1.Describe}: its name, the services it
 * offers with the functions it serves and the credential kinds each takes, and the address forms
 * under which its instances host git, and the forge facts it declares.
 *
 * @param adapter The adapter's name.
 * @param services Its services, in the order it names them.
 * @param gitAddresses The address forms under which its instances host git; empty when none do.
 * @param facts What it declares of its forge; {@link ForgeFacts#NONE} for nothing.
 */
public record AdapterDescription(
        String adapter, List<Service> services, List<String> gitAddresses, ForgeFacts facts) {

    /**
     * Copies the lists.
     *
     * @param adapter The name.
     * @param services The services.
     * @param gitAddresses The git address forms.
     * @param facts The forge facts.
     */
    public AdapterDescription {
        Objects.requireNonNull(adapter, "adapter");
        Objects.requireNonNull(facts, "facts");
        services = List.copyOf(services);
        gitAddresses = List.copyOf(gitAddresses);
    }

    /**
     * Describes an adapter declaring no forge facts.
     *
     * @param adapter The adapter's name.
     * @param services Its services.
     * @param gitAddresses The git address forms; empty when none.
     */
    public AdapterDescription(
            final String adapter, final List<Service> services, final List<String> gitAddresses) {
        this(adapter, services, gitAddresses, ForgeFacts.NONE);
    }

    /**
     * Returns this description with other forge facts.
     *
     * @param other The facts.
     * @return The description with them.
     */
    public AdapterDescription withFacts(final ForgeFacts other) {
        return new AdapterDescription(adapter, services, gitAddresses, other);
    }

    /**
     * Describes an adapter serving the given services, whose instances host git at the given
     * address forms.
     *
     * @param adapter The adapter's name.
     * @param gitAddresses The git address forms, each ending in "/"; none for no git.
     * @param services The services.
     * @return The description.
     */
    public static AdapterDescription of(
            final String adapter, final List<String> gitAddresses, final Service... services) {
        return new AdapterDescription(adapter, List.of(services), gitAddresses, ForgeFacts.NONE);
    }

    /**
     * Returns the service of that name.
     *
     * @param name The service's name.
     * @return It, or empty when the adapter does not offer it.
     */
    public Optional<Service> service(final String name) {
        return services.stream().filter(service -> service.name().equals(name)).findFirst();
    }

    /**
     * Tells whether the adapter serves a function of a service.
     *
     * @param service The service's name.
     * @param function The function's name.
     * @return Whether its describe names it.
     */
    public boolean serves(final String service, final String function) {
        return service(service).map(s -> s.functions().contains(function)).orElse(false);
    }

    /**
     * Refuses a function the adapter leaves out, before any call.
     *
     * @param service The service's name.
     * @param function The function's name.
     * @throws FunctionNotSupported When the describe does not name it.
     */
    public void requireServes(final String service, final String function) {
        if (!serves(service, function)) {
            throw new FunctionNotSupported(adapter, service, function);
        }
    }

    /**
     * Tells whether the adapter serves a method of a contract: whether its describe names a
     * function of the contract that covers the method.
     *
     * @param contract The contract.
     * @param method The method's short name.
     * @return Whether a call of it may be sent.
     * @throws IllegalArgumentException When the contract has no such method.
     */
    public boolean serves(final ServiceContract contract, final String method) {
        contract.wireName(method);
        return contract.covering(method).stream()
                .anyMatch(function -> serves(contract.name(), function.name()));
    }

    /**
     * Returns a method's name on the wire for a call, refusing it before the call when the describe
     * names no function of the contract that covers it.
     *
     * @param contract The contract.
     * @param method The method's short name.
     * @return The method's name on the wire.
     * @throws FunctionNotSupported Naming the first function that covers the method.
     * @throws IllegalArgumentException When the contract has no such method.
     */
    public String requireCall(final ServiceContract contract, final String method) {
        if (!serves(contract, method)) {
            throw new FunctionNotSupported(
                    adapter, contract.name(), contract.covering(method).getFirst().name());
        }
        return contract.method(method);
    }

    /**
     * Refuses to lend a service a credential of a kind it does not take, before its secret is read.
     *
     * @param service The service's name.
     * @param kind The credential's kind.
     * @throws AdapterRefused {@link AdapterRefused.Reason#CREDENTIAL_KIND_REFUSED}.
     */
    public void requireTakes(final String service, final String kind) {
        if (!service(service).map(s -> s.credentialKinds().contains(kind)).orElse(false)) {
            throw new AdapterRefused(
                    AdapterRefused.Reason.CREDENTIAL_KIND_REFUSED,
                    "The "
                            + service
                            + " service of the adapter "
                            + adapter
                            + " takes no credential of kind "
                            + kind);
        }
    }

    /**
     * Checks the describe: its shape always, and each service Porelo knows by name against its
     * contract.
     *
     * <p>Shape, for every service: a name and a contract that are names, no service named twice, no
     * function or credential kind named twice in one service, functions and credential kinds that
     * are names, and git addresses that are addresses. A service may name no credential kind:
     * Porelo then lends it none.
     *
     * <p>Contract, only for a service whose name {@code known} holds: the same contract name and
     * major, a minor at most the contract's, every function known to the contract at the described
     * minor, every mandatory function served. A service {@code known} does not hold is checked for
     * its shape alone and passes; a known one at another contract or version is refused.
     *
     * @param known The contracts the caller holds services to: Porelo's own, plus any its caller
     *     adds.
     * @return This description.
     * @throws AdapterRefused {@link AdapterRefused.Reason#DESCRIBE_MALFORMED}, {@link
     *     AdapterRefused.Reason#VERSION_UNKNOWN}, {@link AdapterRefused.Reason#TOO_NEW}, {@link
     *     AdapterRefused.Reason#FUNCTION_UNKNOWN} or {@link AdapterRefused.Reason#LACKS_FUNCTION},
     *     naming the adapter, the service and the point.
     */
    public AdapterDescription checked(final List<ServiceContract> known) {
        return check(known, null);
    }

    /**
     * Checks the describe as {@link #checked(List)} does, but holds only one service to its
     * contract: an adapter offers services other callers ask for, and one of them being wrong for
     * this caller is no fault of the one asked for. Every service's shape is still checked.
     *
     * @param service The service the caller needs.
     * @param known The contracts the caller holds services to.
     * @return This description, which may not offer the service at all.
     * @throws AdapterRefused As {@link #checked(List)}.
     */
    public AdapterDescription checkedFor(final String service, final List<ServiceContract> known) {
        return check(known, service);
    }

    private AdapterDescription check(
            final List<ServiceContract> known, final @Nullable String only) {
        if (services.isEmpty()) {
            throw malformed("names no service");
        }
        final Set<String> seen = new LinkedHashSet<>();
        for (final Service service : services) {
            checkShape(service, seen);
            if (only != null && !only.equals(service.name())) {
                continue;
            }
            final Optional<ServiceContract> held = ServiceContract.named(known, service.name());
            if (held.isPresent()) {
                checkContract(service, held.get());
            }
        }
        for (final String address : gitAddresses) {
            if (!address.endsWith("/") || !address.contains("://")) {
                throw malformed("names the git address " + address + ", which is not one");
            }
        }
        facts.checked(adapter);
        return this;
    }

    private void checkShape(final Service service, final Set<String> seen) {
        if (!NAME.matcher(service.name()).matches()
                || !NAME.matcher(service.contract()).matches()) {
            throw malformed("names a service or contract that is no name");
        }
        if (!seen.add(service.name())) {
            throw malformed("names the service " + service.name() + " twice");
        }
        checkNames(service.name(), "function", service.functions());
        checkNames(service.name(), "credential kind", service.credentialKinds());
    }

    private void checkNames(final String service, final String what, final List<String> names) {
        final Set<String> distinct = new LinkedHashSet<>();
        for (final String each : names) {
            if (!NAME.matcher(each).matches()) {
                throw malformed(
                        "names a " + what + " of its " + service + " service that is no name");
            }
            if (!distinct.add(each)) {
                throw malformed(
                        "names the " + what + " " + each + " of its " + service + " service twice");
            }
        }
    }

    private void checkContract(final Service service, final ServiceContract contract) {
        if (!contract.contract().equals(service.contract())
                || contract.version() != service.version()) {
            throw new AdapterRefused(
                    AdapterRefused.Reason.VERSION_UNKNOWN,
                    "The adapter "
                            + adapter
                            + " describes its "
                            + service.name()
                            + " service as "
                            + service.contract()
                            + " "
                            + service.version()
                            + "."
                            + service.minor()
                            + "; this Porelo serves "
                            + contract.servedText());
        }
        if (service.minor() > contract.minor()) {
            throw new AdapterRefused(
                    AdapterRefused.Reason.TOO_NEW,
                    "The adapter "
                            + adapter
                            + " describes "
                            + service.contract()
                            + " "
                            + service.version()
                            + "."
                            + service.minor()
                            + "; this Porelo serves "
                            + contract.servedText());
        }
        for (final String function : service.functions()) {
            final Optional<ServiceContract.Function> known = contract.function(function);
            if (known.isEmpty()) {
                throw new AdapterRefused(
                        AdapterRefused.Reason.FUNCTION_UNKNOWN,
                        "The adapter "
                                + adapter
                                + " names the function "
                                + function
                                + ", which the "
                                + service.name()
                                + " contract does not know");
            }
            if (known.get().sinceMinor() > service.minor()) {
                throw new AdapterRefused(
                        AdapterRefused.Reason.FUNCTION_UNKNOWN,
                        "The adapter "
                                + adapter
                                + " names the function "
                                + function
                                + ", which "
                                + service.contract()
                                + " has only from minor "
                                + known.get().sinceMinor()
                                + ", above the "
                                + service.version()
                                + "."
                                + service.minor()
                                + " it describes");
            }
        }
        for (final String function : contract.mandatory()) {
            if (!service.functions().contains(function)) {
                throw new AdapterRefused(
                        AdapterRefused.Reason.LACKS_FUNCTION,
                        "The adapter "
                                + adapter
                                + " lacks the function "
                                + function
                                + ", which every "
                                + service.name()
                                + " service serves");
            }
        }
    }

    /**
     * Returns the describe as the contract carries it.
     *
     * @return The answer's members.
     */
    public Map<String, Object> asMap() {
        final Map<String, Object> answer = new LinkedHashMap<>();
        answer.put("adapter", adapter);
        final List<Object> list = new ArrayList<>();
        for (final Service service : services) {
            list.add(service.asMap());
        }
        answer.put("services", list);
        if (!gitAddresses.isEmpty()) {
            answer.put("git", Map.of("addresses", gitAddresses));
        }
        answer.putAll(facts.asMap());
        return answer;
    }

    /**
     * Reads a describe answer; unknown members are ignored, a missing or misshapen one refused.
     *
     * @param answer The answer's members.
     * @param executable What answered, for the message when it names no adapter.
     * @return The description, not yet {@link #checked(List)}.
     * @throws AdapterRefused {@link AdapterRefused.Reason#DESCRIBE_MALFORMED}.
     */
    public static AdapterDescription parse(final Map<?, ?> answer, final String executable) {
        final String adapter = text(answer.get("adapter"));
        if (adapter.isBlank()) {
            throw new AdapterRefused(
                    AdapterRefused.Reason.DESCRIBE_MALFORMED,
                    "The adapter " + executable + " describes itself without a name");
        }
        if (!NAME.matcher(adapter).matches()) {
            throw new AdapterRefused(
                    AdapterRefused.Reason.DESCRIBE_MALFORMED,
                    "The adapter " + executable + " describes itself with a name that is no name");
        }
        final List<Service> services = new ArrayList<>();
        for (final Object each : list(answer.get("services"), adapter, "services")) {
            if (!(each instanceof Map<?, ?> service)) {
                throw malformed(adapter, "names a service that is not one");
            }
            final String name = text(service.get("name"));
            if (name.isEmpty()) {
                throw malformed(adapter, "names a service without a name");
            }
            final String contract = text(service.get("contract"));
            if (contract.isEmpty()) {
                throw malformed(
                        adapter, "names the service " + shown(name) + " without a contract");
            }
            if (!NAME.matcher(name).matches() || !NAME.matcher(contract).matches()) {
                throw malformed(adapter, "names a service or contract that is no name");
            }
            final OptionalInt version = VarlinkNumbers.wholeInt(service.get("version"));
            if (version.isEmpty()) {
                throw malformed(
                        adapter,
                        "names the service " + name + " without a version that is a whole number");
            }
            final int minor;
            if (service.get("minor") == null) {
                minor = 0;
            } else {
                final OptionalInt read = VarlinkNumbers.wholeInt(service.get("minor"));
                if (read.isEmpty() || read.getAsInt() < 0) {
                    throw malformed(
                            adapter,
                            "names the service "
                                    + name
                                    + " with a minor that is no whole number of 0 or more");
                }
                minor = read.getAsInt();
            }
            services.add(
                    new Service(
                            name,
                            contract,
                            version.getAsInt(),
                            minor,
                            names(service.get("functions"), adapter, "functions"),
                            names(service.get("credentialKinds"), adapter, "credentialKinds")));
        }
        final List<String> git = new ArrayList<>();
        if (answer.get("git") instanceof Map<?, ?> gitPart) {
            for (final String address :
                    strings(gitPart.get("addresses"), adapter, "git addresses")) {
                if (address.length() > MOST_ADDRESS || !ADDRESS.matcher(address).matches()) {
                    throw malformed(adapter, "names a git address that is not one");
                }
                git.add(address);
            }
        }
        return new AdapterDescription(adapter, services, git, ForgeFacts.parse(answer, adapter));
    }

    /** A name an adapter gives: 1 to 64 of letters, digits, dot, underscore and hyphen. */
    private static final java.util.regex.Pattern NAME =
            java.util.regex.Pattern.compile("[A-Za-z0-9._-]{1,64}");

    /** The most characters of a git address an adapter names. */
    private static final int MOST_ADDRESS = 256;

    /** A git address holds no whitespace and no control character. */
    private static final java.util.regex.Pattern ADDRESS =
            java.util.regex.Pattern.compile("[^\\s\\p{Cntrl}]+");

    /** Text already checked as a name, so a message may carry it. */
    private static String shown(final String checked) {
        return NAME.matcher(checked).matches() ? checked : "(unnamed)";
    }

    private static List<String> names(
            final @Nullable Object value, final String adapter, final String what) {
        final List<String> out = strings(value, adapter, what);
        for (final String each : out) {
            if (!NAME.matcher(each).matches()) {
                throw malformed(adapter, "gives a list of " + what + " holding a non-name");
            }
        }
        return out;
    }

    private AdapterRefused malformed(final String what) {
        return malformed(adapter, what);
    }

    private static AdapterRefused malformed(final String adapter, final String what) {
        return new AdapterRefused(
                AdapterRefused.Reason.DESCRIBE_MALFORMED, "The adapter " + adapter + " " + what);
    }

    private static List<?> list(
            final @Nullable Object value, final String adapter, final String what) {
        if (!(value instanceof List<?> list)) {
            throw malformed(adapter, "gives no list of " + what);
        }
        return list;
    }

    private static List<String> strings(
            final @Nullable Object value, final String adapter, final String what) {
        final List<String> out = new ArrayList<>();
        for (final Object each : list(value, adapter, what)) {
            if (!(each instanceof String text) || text.isBlank()) {
                throw malformed(adapter, "gives a list of " + what + " holding a non-text");
            }
            out.add(text);
        }
        return out;
    }

    private static String text(final @Nullable Object value) {
        return value instanceof String text ? text : "";
    }

    /**
     * One service an adapter offers.
     *
     * @param name How Porelo and a credential name it.
     * @param contract The contract's name.
     * @param version The contract's major.
     * @param minor The contract's minor the adapter was built for; 0 when its describe names none.
     * @param functions Every function the adapter serves of it.
     * @param credentialKinds Every kind of credential it takes.
     */
    public record Service(
            String name,
            String contract,
            int version,
            int minor,
            List<String> functions,
            List<String> credentialKinds) {

        /**
         * Copies the lists.
         *
         * @param name The name.
         * @param contract The contract.
         * @param version The major.
         * @param minor The minor, 0 or more.
         * @param functions The functions.
         * @param credentialKinds The kinds.
         */
        public Service {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(contract, "contract");
            if (minor < 0) {
                throw new IllegalArgumentException("The service " + name + " has a negative minor");
            }
            functions = List.copyOf(functions);
            credentialKinds = List.copyOf(credentialKinds);
        }

        /**
         * A service at minor 0.
         *
         * @param name The name.
         * @param contract The contract.
         * @param version The major.
         * @param functions The functions.
         * @param credentialKinds The kinds.
         */
        public Service(
                final String name,
                final String contract,
                final int version,
                final List<String> functions,
                final List<String> credentialKinds) {
            this(name, contract, version, 0, functions, credentialKinds);
        }

        /**
         * Describes a service of a contract Porelo speaks, at that contract's major and minor.
         *
         * @param contract The contract.
         * @param credentialKinds The kinds it takes.
         * @param functions The functions served, the mandatory ones among them.
         * @return The service.
         */
        public static Service of(
                final ServiceContract contract,
                final List<String> credentialKinds,
                final String... functions) {
            return new Service(
                    contract.name(),
                    contract.contract(),
                    contract.version(),
                    contract.minor(),
                    List.of(functions),
                    credentialKinds);
        }

        Map<String, Object> asMap() {
            final Map<String, Object> answer = new LinkedHashMap<>();
            answer.put("name", name);
            answer.put("contract", contract);
            answer.put("version", Integer.valueOf(version));
            if (minor > 0) {
                answer.put("minor", Integer.valueOf(minor));
            }
            answer.put("functions", functions);
            answer.put("credentialKinds", credentialKinds);
            return answer;
        }
    }
}
