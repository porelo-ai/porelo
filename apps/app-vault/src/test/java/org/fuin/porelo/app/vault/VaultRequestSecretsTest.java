package org.fuin.porelo.app.vault;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.RecordComponent;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * A vault request that carries a secret - a share, an entry's value, a sealed entry, a host's
 * private keys - never prints it: a request record ends up in a log line or an exception's message
 * as its {@code toString}.
 *
 * <p>The records are found in the package's compiled classes, main and test output both, since only
 * the class files say exactly which types are records, which components they have and which records
 * are nested in them; a record found there that the tables below do not judge fails, so a new
 * request is judged when it is added.
 */
class VaultRequestSecretsTest {

    private static final String MARKER = "marker-secret-7f3a";

    private static final String PACKAGE = VaultRequestSecretsTest.class.getPackageName();

    /** The records that carry a secret, each with the components that hold it. */
    private static final Map<Class<?>, Set<String>> CARRY_A_SECRET =
            Map.of(
                    KeepHostVaultShareRequest.class, Set.of("share"),
                    EnrollDeviceRequest.class, Set.of("share"),
                    UnlockWithShareRequest.class, Set.of("share"),
                    CredentialReplaceRequest.class, Set.of("value"),
                    ReceiveCredentialRequest.class, Set.of("sealed"),
                    HostIdentityKeepRequest.class, Set.of("identity"),
                    HostIdentityKeepRequest.Offered.class, Set.of("value"),
                    VaultPutting.Request.class, Set.of("value", "settings"),
                    HostVaultSharing.Request.class, Set.of("share"));

    /** The records that carry none. */
    private static final Set<Class<?>> CARRY_NONE =
            Set.of(
                    AuthorizeRequest.class,
                    CredentialCheckRequest.class,
                    CredentialDeclareRequest.class,
                    CredentialForgetRequest.class,
                    CredentialRemoveRequest.class,
                    DestinationRequest.class,
                    HostIdentityRequest.class,
                    HostVaultRequest.class,
                    ImportCredentialRequest.class,
                    RevokeKeyslotRequest.class,
                    SealCredentialRequest.class,
                    VaultClearRequest.class,
                    WriteDestinationRequest.class,
                    CredentialDeclaring.Request.class);

    @Test
    void everyRequestRecordIsJudgedOnceWhetherItCarriesASecret() throws Exception {
        final Set<String> secret = names(CARRY_A_SECRET.keySet());
        final Set<String> none = names(CARRY_NONE);
        assertThat(secret)
                .as("a record is judged either to carry a secret or to carry none, never both")
                .doesNotContainAnyElementsOf(none);

        final Set<String> judged = new TreeSet<>(secret);
        judged.addAll(none);
        assertThat(names(requestRecords()))
                .as(
                        "every record named ...Request in %s, and every record nested in one, is in"
                                + " one table, and the tables name only records found there",
                        PACKAGE)
                .containsExactlyInAnyOrderElementsOf(judged);
    }

    @Test
    void noRequestPrintsTheSecretItCarries() throws ReflectiveOperationException {
        for (final Map.Entry<Class<?>, Set<String>> carrier : CARRY_A_SECRET.entrySet()) {
            final Class<?> type = carrier.getKey();
            assertThat(componentNames(type))
                    .as("%s has the components the table fills with a marker", type.getName())
                    .containsAll(carrier.getValue());

            assertThat(withMarkerIn(type, carrier.getValue()).toString())
                    .as("%s names what it carries, never the value", type.getName())
                    .doesNotContain(MARKER);
        }
    }

    @Test
    void theSecretIsStillWhatTheHandlerReads() {
        assertThat(CredentialReplaceRequest.from(Map.of("name", "forge", "value", MARKER)).value())
                .as("only the printing leaves it out")
                .isEqualTo(MARKER);
        assertThat(
                        KeepHostVaultShareRequest.from(Map.of("vault", "/v", "share", MARKER))
                                .toString())
                .as("what is not secret is still named")
                .contains("/v");
    }

    private static Set<Class<?>> requestRecords() throws IOException, URISyntaxException {
        final Set<Class<?>> records = new LinkedHashSet<>();
        for (final Path output :
                List.of(
                        outputOf(CredentialReplaceRequest.class),
                        outputOf(VaultRequestSecretsTest.class))) {
            try (Stream<Path> files = Files.list(output.resolve(PACKAGE.replace('.', '/')))) {
                for (final Path file : files.toList()) {
                    final String name = file.getFileName().toString();
                    if (name.endsWith(".class")) {
                        final Class<?> type =
                                load(name.substring(0, name.length() - ".class".length()));
                        if (type.isRecord() && type.getSimpleName().endsWith("Request")) {
                            addWithNested(type, records);
                        }
                    }
                }
            }
        }
        return records;
    }

    private static void addWithNested(final Class<?> type, final Set<Class<?>> records) {
        records.add(type);
        for (final Class<?> nested : type.getDeclaredClasses()) {
            if (nested.isRecord()) {
                addWithNested(nested, records);
            }
        }
    }

    private static Path outputOf(final Class<?> type) throws URISyntaxException {
        final Path output =
                Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI());
        assertThat(output)
                .as("%s is loaded from a folder of class files, which the scan lists", type)
                .isDirectory();
        return output;
    }

    private static Class<?> load(final String binaryName) {
        try {
            return Class.forName(
                    PACKAGE + "." + binaryName,
                    false,
                    VaultRequestSecretsTest.class.getClassLoader());
        } catch (ClassNotFoundException ex) {
            throw new IllegalStateException("A class file without its class: " + binaryName, ex);
        }
    }

    private static Set<String> names(final Set<Class<?>> types) {
        return types.stream().map(Class::getName).collect(Collectors.toCollection(TreeSet::new));
    }

    private static Set<String> componentNames(final Class<?> type) {
        return Arrays.stream(type.getRecordComponents())
                .map(RecordComponent::getName)
                .collect(Collectors.toSet());
    }

    private static Object withMarkerIn(final Class<?> type, final Set<String> secret)
            throws ReflectiveOperationException {
        final RecordComponent[] components = type.getRecordComponents();
        final Object[] values = new Object[components.length];
        for (int i = 0; i < components.length; i++) {
            final Class<?> componentType = components[i].getType();
            values[i] =
                    secret.contains(components[i].getName())
                            ? marked(componentType)
                            : plain(componentType);
        }
        final Constructor<?> canonical =
                type.getDeclaredConstructor(
                        Arrays.stream(components)
                                .map(RecordComponent::getType)
                                .toArray(Class<?>[]::new));
        canonical.setAccessible(true);
        try {
            return canonical.newInstance(values);
        } catch (InvocationTargetException ex) {
            throw new IllegalStateException(type.getName() + " refused the test's values", ex);
        }
    }

    private static Object marked(final Class<?> type) throws ReflectiveOperationException {
        if (type.isRecord()) {
            return withMarkerIn(type, componentNames(type));
        }
        if (type == String.class || type == Object.class) {
            return MARKER;
        }
        if (type == Map.class) {
            return Map.of(MARKER, MARKER);
        }
        if (type == Path.class) {
            return Path.of(MARKER);
        }
        throw new IllegalStateException("No marked value for a component of type " + type);
    }

    private static Object plain(final Class<?> type) throws ReflectiveOperationException {
        if (type.isRecord()) {
            return withMarkerIn(type, Set.of());
        }
        if (type == String.class || type == Object.class) {
            return "plain";
        }
        if (type == boolean.class || type == Boolean.class) {
            return false;
        }
        if (type == int.class || type == Integer.class) {
            return 1;
        }
        if (type == Map.class) {
            return Map.of();
        }
        if (type == Path.class) {
            return Path.of("plain");
        }
        throw new IllegalStateException("No plain value for a component of type " + type);
    }
}
