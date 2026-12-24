package org.fuin.porelo.app;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tngtech.archunit.base.DescribedPredicate;
import com.tngtech.archunit.core.domain.JavaAccess;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaCodeUnitAccess;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchRule;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.function.Function;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.agent.api.InstalledAgent;
import org.fuin.porelo.agent.api.InstalledAgents;
import org.fuin.porelo.app.egress.ShieldReadCommand;
import org.fuin.porelo.build.api.InstalledBuildReader;
import org.fuin.porelo.contracts.http.ClientTracer;
import org.fuin.porelo.contracts.http.HttpClient;
import org.fuin.porelo.core.process.SocketClients;
import org.fuin.porelo.ecosystem.api.InstalledEcosystem;
import org.fuin.porelo.wire.LimitFactors;
import org.fuin.porelo.wire.adapter.AdapterHttp;
import org.junit.jupiter.api.Test;

/**
 * Keeps every call Porelo makes to porelod and to an adapter in the trace of what caused it: a
 * client made without a tracer starts a second trace, and nobody sees that one is missing.
 */
class TracedClientsTest {

    /** The packages that hold the classes which start an adapter. */
    private static final Set<String> ADAPTER_APIS =
            Set.of(
                    "org.fuin.porelo.agent.api",
                    "org.fuin.porelo.build.api",
                    "org.fuin.porelo.ecosystem.api",
                    "org.fuin.porelo.organization.forge");

    private static final DescribedPredicate<JavaClass> STARTS_ADAPTERS =
            DescribedPredicate.describe(
                    "a class that starts an adapter",
                    type ->
                            ADAPTER_APIS.contains(type.getPackageName())
                                    && type.getSimpleName().startsWith("Installed"));

    private static final DescribedPredicate<JavaAccess<?>> UNTRACED_ADAPTER =
            DescribedPredicate.describe(
                    "a constructor or factory of an adapter's client without a tracer",
                    access ->
                            STARTS_ADAPTERS.test(access.getTargetOwner())
                                    && access instanceof JavaCodeUnitAccess<?> unit
                                    && makes(unit)
                                    && unit.getTarget().getRawParameterTypes().stream()
                                            .noneMatch(TracedClientsTest::tracer));

    private static final DescribedPredicate<JavaAccess<?>> UNTRACED_CLIENT =
            DescribedPredicate.describe(
                    "HttpClient.of without a tracer",
                    access ->
                            access.getTargetOwner().isEquivalentTo(HttpClient.class)
                                    && access instanceof JavaCodeUnitAccess<?> unit
                                    && "of".equals(unit.getTarget().getName())
                                    && unit.getTarget().getRawParameterTypes().stream()
                                            .noneMatch(TracedClientsTest::tracer));

    /**
     * The one maker of Porelo's own clients, the one of the adapters' clients, and the reader,
     * which runs in a task's network and opens no telemetry.
     */
    private static final DescribedPredicate<JavaClass> MAKES_CLIENTS =
            DescribedPredicate.describe(
                    "a class that may make a client itself",
                    type ->
                            type.isEquivalentTo(SocketClients.class)
                                    || type.isEquivalentTo(AdapterHttp.class)
                                    || type.isEquivalentTo(ShieldReadCommand.class)
                                    || type.getPackageName().equals("org.fuin.porelo.testing"));

    /** The host's own tool records nothing. */
    private static final DescribedPredicate<JavaClass> HOST =
            DescribedPredicate.describe(
                    "the host tool",
                    type -> type.getPackageName().startsWith("org.fuin.porelo.host"));

    private static final JavaClasses PORELO =
            new ClassFileImporter()
                    .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                    .importPackages("org.fuin.porelo");

    @Test
    void everyAdapterIsStartedWithATracer() {
        adapters().check(PORELO);
    }

    @Test
    void everyClientOfPorelosOwnSocketsIsMadeInOnePlace() {
        clients().check(PORELO);
    }

    @Test
    void theScanCoversTheProgramsAndEveryKindOfAdapter() {
        for (final Class<?> each :
                List.of(
                        PoreloCli.class,
                        InstalledAgent.class,
                        InstalledBuildReader.class,
                        InstalledEcosystem.class)) {
            assertThat(PORELO.contain(each)).as(each.getName()).isTrue();
        }
    }

    @Test
    void theRulesFindPlantedClientsAndLetTracedOnesThrough() {
        final JavaClasses planted = new ClassFileImporter().importClasses(Untraced.class);
        assertThatThrownBy(() -> adapters().check(planted))
                .hasMessageContaining("Untraced.agent(")
                .hasMessageContaining("Untraced.agents(")
                .hasMessageContaining("Untraced.ecosystem(")
                .hasMessageContaining("Untraced.builds(");
        assertThatThrownBy(() -> clients().check(planted)).hasMessageContaining("Untraced.client(");

        final JavaClasses traced = new ClassFileImporter().importClasses(Traced.class);
        adapters().check(traced);
        clients().check(traced);
    }

    private static boolean makes(final JavaCodeUnitAccess<?> unit) {
        return JavaConstructor.CONSTRUCTOR_NAME.equals(unit.getTarget().getName())
                || unit.getTarget().getRawReturnType().equals(unit.getTargetOwner());
    }

    /** A tracer, or what gives one for each adapter by its name. */
    private static boolean tracer(final JavaClass parameter) {
        return parameter.isEquivalentTo(ClientTracer.class)
                || parameter.isEquivalentTo(Function.class);
    }

    private static ArchRule adapters() {
        return noClasses()
                .that(DescribedPredicate.not(STARTS_ADAPTERS))
                .and(DescribedPredicate.not(HOST))
                .should()
                .accessTargetWhere(UNTRACED_ADAPTER)
                .because("an adapter's work belongs to the trace of what caused it");
    }

    private static ArchRule clients() {
        return noClasses()
                .that(DescribedPredicate.not(MAKES_CLIENTS))
                .should()
                .accessTargetWhere(UNTRACED_CLIENT)
                .because("SocketClients makes each, with the tracer of the running telemetry");
    }

    /** Starts each kind of adapter and connects to a socket, all without a tracer. */
    static final class Untraced {

        InstalledAgent agent(final Path file) {
            return new InstalledAgent(file, file, LimitFactors.DEFAULT);
        }

        InstalledAgents agents(final AgentDirectory found, final Path file) {
            return new InstalledAgents(found, file);
        }

        InstalledEcosystem ecosystem(final Path file) {
            return InstalledEcosystem.forResolve(file, file, java.util.Map.of());
        }

        InstalledBuildReader builds() {
            return new InstalledBuildReader("any", LimitFactors.DEFAULT);
        }

        HttpClient client(final HttpClient.Settings settings) {
            return HttpClient.of(settings);
        }
    }

    /** The same with one. */
    static final class Traced {

        InstalledAgent agent(final Path file, final ClientTracer tracer) {
            return new InstalledAgent(file, file, LimitFactors.DEFAULT, tracer);
        }

        InstalledAgents agents(
                final AgentDirectory found,
                final Path file,
                final Function<String, ClientTracer> tracers) {
            return InstalledAgents.traced(found, file, LimitFactors.DEFAULT, tracers);
        }

        HttpClient client(final HttpClient.Settings settings, final ClientTracer tracer) {
            return HttpClient.of(settings, tracer);
        }
    }
}
