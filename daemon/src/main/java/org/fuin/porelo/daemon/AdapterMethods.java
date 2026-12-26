package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import org.fuin.porelo.app.account.ForgeAdapters;
import org.fuin.porelo.app.account.ForgeFactsView;
import org.fuin.porelo.app.account.OrganizationForge;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.ProjectInventory;
import org.fuin.porelo.app.model.ProjectSummary;
import org.fuin.porelo.contracts.daemon.gate.AdapterInfo;
import org.fuin.porelo.contracts.daemon.gate.AdapterInstance;
import org.fuin.porelo.contracts.daemon.gate.AdapterService;
import org.fuin.porelo.contracts.daemon.gate.AdaptersAnswer;
import org.fuin.porelo.core.project.AddressInstance;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.Repository;
import org.fuin.porelo.core.project.ServiceInstance;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.jspecify.annotations.Nullable;

/**
 * The daemon's {@code Adapters}: every adapter with its describe, and the instances the readable
 * project files name per service, so an interface can offer them when a credential is stored. It
 * reads no vault and asks no forge.
 */
final class AdapterMethods {

    /** How long one adapter may take to describe itself. */
    static final Duration DESCRIBE_WAIT = Duration.ofSeconds(10);

    private AdapterMethods() {}

    private record Instance(String address, String comments) implements Comparable<Instance> {
        @Override
        public int compareTo(final Instance other) {
            final int byAddress = address.compareTo(other.address);
            return byAddress == 0 ? comments.compareTo(other.comments) : byAddress;
        }
    }

    /** One project as the listing reads it: its name and its file's project. */
    record Named(String name, Project project) {}

    /**
     * Answers {@code Adapters}.
     *
     * @param context The machine.
     * @return Every adapter.
     */
    static AdaptersAnswer adapters(final PoreloContext context) {
        return AdaptersAnswer.builder()
                .adapters(
                        answer(
                                ForgeAdapters.of(context)
                                        .described(context.limits().machines(DESCRIBE_WAIT)),
                                projects(context),
                                organization(context)))
                .build();
    }

    /** The organization; settings that do not read name no adapter for its forge here. */
    private static @Nullable OrganizationForge organization(final PoreloContext context) {
        try {
            return OrganizationForge.stated(context).orElse(null);
        } catch (java.io.IOException | RuntimeException ex) {
            return null;
        }
    }

    /**
     * Reads every project file this machine knows that reads; one that does not read names no
     * instance and is left out, as Projects says why.
     */
    static List<Named> projects(final PoreloContext context) {
        final List<Named> read = new ArrayList<>();
        for (final ProjectSummary summary :
                new ProjectInventory(ProjectInventory.Parts.of(context)).projects()) {
            final String file = summary.file();
            if (file == null || summary.fileError() != null) {
                continue;
            }
            try {
                read.add(new Named(summary.name(), context.projectReader().read(Path.of(file))));
            } catch (RuntimeException ex) {
                // Projects already names a file that does not read; it names no instance here.
            }
        }
        return read;
    }

    /**
     * Builds the answer: each adapter as it describes itself, with the instances the projects name
     * for each of its services.
     *
     * @param adapters Every adapter, the built-in git first.
     * @param projects The readable projects.
     * @param organization The organization, whose forge its named adapter serves, or {@code null}.
     * @return The {@code adapters} member.
     */
    static List<AdapterInfo> answer(
            final List<ForgeAdapters.Described> adapters,
            final List<Named> projects,
            final @Nullable OrganizationForge organization) {
        final List<AdapterDescription> described = new ArrayList<>();
        for (final ForgeAdapters.Described adapter : adapters) {
            if (adapter.description() != null) {
                described.add(Objects.requireNonNull(adapter.description()));
            }
        }
        final ForgeFactsView facts = ForgeFactsView.of(described);
        // adapter -> service -> address -> projects
        final Map<String, Map<String, Map<Instance, TreeSet<String>>>> named = new TreeMap<>();
        for (final Named project : projects) {
            instance(named, described, project, "git", project.project().git(), organization);
            instance(
                    named, described, project, "review", project.project().reviews(), organization);
        }
        final List<AdapterInfo> answer = new ArrayList<>();
        for (final ForgeAdapters.Described adapter : adapters) {
            final AdapterDescription description = adapter.description();
            final List<AdapterInstance> instances = new ArrayList<>();
            named.getOrDefault(adapter.name(), Map.of())
                    .forEach(
                            (service, addresses) ->
                                    addresses.forEach(
                                            (instance, names) ->
                                                    instances.add(
                                                            row(facts, service, instance, names))));
            answer.add(
                    AdapterInfo.builder()
                            .adapter(adapter.name())
                            .builtIn(adapter.builtIn())
                            .services(
                                    description == null
                                            ? List.of()
                                            : description.services().stream()
                                                    .map(AdapterMethods::row)
                                                    .toList())
                            .gitAddresses(
                                    description == null ? List.of() : description.gitAddresses())
                            .instances(instances)
                            .refused(adapter.refused())
                            .build());
        }
        return answer;
    }

    private static AdapterService row(final AdapterDescription.Service service) {
        return AdapterService.builder()
                .name(service.name())
                .contract(service.contract())
                .version(service.version())
                .minor(service.minor() > 0 ? (Long) (long) service.minor() : null)
                .functions(service.functions())
                .credentialKinds(service.credentialKinds())
                .build();
    }

    private static AdapterInstance row(
            final ForgeFactsView facts,
            final String service,
            final Instance instance,
            final TreeSet<String> projects) {
        return AdapterInstance.builder()
                .service(service)
                .address(instance.address())
                .comments("review".equals(service) ? instance.comments() : null)
                .projects(List.copyOf(projects))
                .forgeName(facts.displayName(instance.address()))
                .build();
    }

    private static void instance(
            final Map<String, Map<String, Map<Instance, TreeSet<String>>>> named,
            final List<AdapterDescription> described,
            final Named project,
            final String service,
            final @Nullable ServiceInstance declared,
            final @Nullable OrganizationForge organization) {
        if (declared != null) {
            add(
                    named,
                    declared.adapter(),
                    service,
                    declared.address(),
                    project.name(),
                    declared.comments().name());
            return;
        }
        // A project naming no instance has the one whose adapter hosts git at each upstream; an
        // upstream no adapter, or two, cover names none here. At the organization's forge it is the
        // adapter its settings name.
        for (final String upstream : upstreams(project.project())) {
            final String central = OrganizationForge.adapterAt(organization, upstream);
            final AddressInstance.Found found =
                    AddressInstance.of(
                            described.stream()
                                    .filter(
                                            each ->
                                                    central == null
                                                            || central.equals(each.adapter()))
                                    .map(
                                            each ->
                                                    new AddressInstance.Hosting(
                                                            each.adapter(), each.gitAddresses()))
                                    .toList(),
                            upstream);
            // Git is fetched and pushed by Porelo's own git at the instance found; any other
            // service only where that instance's adapter describes it.
            if (found.found()
                    && ("git".equals(service)
                            || described.stream()
                                    .anyMatch(
                                            each ->
                                                    each.adapter().equals(found.adapter())
                                                            && each.service(service)
                                                                    .isPresent()))) {
                add(
                        named,
                        Objects.requireNonNull(found.adapter()),
                        service,
                        Objects.requireNonNull(found.address()),
                        project.name(),
                        "EXTENDED");
            }
        }
    }

    private static List<String> upstreams(final Project project) {
        final List<String> all = new ArrayList<>();
        if (project.upstream() != null) {
            all.add(Objects.requireNonNull(project.upstream()));
        }
        for (final Repository repository : project.repositories()) {
            if (repository.upstream() != null) {
                all.add(Objects.requireNonNull(repository.upstream()));
            }
        }
        return all;
    }

    private static void add(
            final Map<String, Map<String, Map<Instance, TreeSet<String>>>> named,
            final String adapter,
            final String service,
            final String address,
            final String project,
            final String comments) {
        named.computeIfAbsent(adapter, key -> new TreeMap<>())
                .computeIfAbsent(service, key -> new TreeMap<>())
                .computeIfAbsent(
                        new Instance(address, "review".equals(service) ? comments : ""),
                        key -> new TreeSet<>())
                .add(project);
    }
}
