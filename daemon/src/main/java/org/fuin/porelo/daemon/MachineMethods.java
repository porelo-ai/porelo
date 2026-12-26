package org.fuin.porelo.daemon;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.format.DateTimeFormatter;
import java.util.function.Supplier;
import org.fuin.porelo.app.FolderAsk;
import org.fuin.porelo.app.MachineFolders;
import org.fuin.porelo.app.MachineReadiness;
import org.fuin.porelo.app.NodeIdentity;
import org.fuin.porelo.app.PersonsClientPort;
import org.fuin.porelo.app.Tightening;
import org.fuin.porelo.app.account.AccountConfig;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.model.MachineInstallation;
import org.fuin.porelo.app.model.MadeCheckouts;
import org.fuin.porelo.contracts.base.Given;
import org.fuin.porelo.contracts.daemon.common.Failed;
import org.fuin.porelo.contracts.daemon.machine.AccountSettingsAnswer;
import org.fuin.porelo.contracts.daemon.machine.AccountSettingsRequest;
import org.fuin.porelo.contracts.daemon.machine.CheckoutAnswer;
import org.fuin.porelo.contracts.daemon.machine.CheckoutRequest;
import org.fuin.porelo.contracts.daemon.machine.DoctorAnswer;
import org.fuin.porelo.contracts.daemon.machine.DoctorRequest;
import org.fuin.porelo.contracts.daemon.machine.FeatureHolder;
import org.fuin.porelo.contracts.daemon.machine.FolderAnswer;
import org.fuin.porelo.contracts.daemon.machine.FolderRefused;
import org.fuin.porelo.contracts.daemon.machine.FolderRequest;
import org.fuin.porelo.contracts.daemon.machine.InstallationAnswer;
import org.fuin.porelo.contracts.daemon.machine.InstallationRequest;
import org.fuin.porelo.contracts.daemon.machine.InstallationUnread;
import org.fuin.porelo.contracts.daemon.machine.InstalledFeature;
import org.fuin.porelo.contracts.daemon.machine.LeftLoose;
import org.fuin.porelo.contracts.daemon.machine.LimitsAnswer;
import org.fuin.porelo.contracts.daemon.machine.LimitsRequest;
import org.fuin.porelo.contracts.daemon.machine.MachineRoutes;
import org.fuin.porelo.contracts.daemon.machine.MachineServer;
import org.fuin.porelo.contracts.daemon.machine.McpMethodsAnswer;
import org.fuin.porelo.contracts.daemon.machine.McpMethodsRequest;
import org.fuin.porelo.contracts.daemon.machine.NodeAnswer;
import org.fuin.porelo.contracts.daemon.machine.NodeRequest;
import org.fuin.porelo.contracts.daemon.machine.Operation;
import org.fuin.porelo.contracts.daemon.machine.Probe;
import org.fuin.porelo.contracts.daemon.machine.ProcessAnswer;
import org.fuin.porelo.contracts.daemon.machine.ProcessRequest;
import org.fuin.porelo.contracts.daemon.machine.TightenAnswer;
import org.fuin.porelo.contracts.daemon.machine.TightenRequest;
import org.fuin.porelo.contracts.daemon.machine.TightenedPath;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Call;
import org.fuin.porelo.core.feature.FeatureRecord;
import org.fuin.porelo.wire.LimitFactors;

/** Serves the contract of this machine itself. */
final class MachineMethods implements MachineServer {

    private final PoreloContext context;

    private final Supplier<PersonsClientPort> port;

    private MachineMethods(final PoreloContext context, final Supplier<PersonsClientPort> port) {
        this.context = context;
        this.port = port;
    }

    /**
     * Adds the contract.
     *
     * @param contracts What the socket serves.
     * @param context The machine.
     */
    static void add(final DaemonContracts contracts, final PoreloContext context) {
        add(contracts, context, () -> PersonsClientPort.of(context.paths()));
    }

    /**
     * Adds the contract.
     *
     * @param contracts What the socket serves.
     * @param context The machine.
     * @param port The person's client port, read anew for each call, so a record written or removed
     *     while the daemon runs is seen.
     */
    static void add(
            final DaemonContracts contracts,
            final PoreloContext context,
            final Supplier<PersonsClientPort> port) {
        final MachineMethods methods = new MachineMethods(context, port);
        contracts.<Operation>add(
                guard ->
                        MachineRoutes.of(
                                methods,
                                operation ->
                                        switch (operation) {
                                            case ACCOUNT_SETTINGS, LIMITS, MCP_METHODS ->
                                                    Allowed.OWNER_OR_TASK;
                                            case CHECKOUT,
                                                    DOCTOR,
                                                    FOLDER,
                                                    INSTALLATION,
                                                    NODE,
                                                    PROCESS,
                                                    TIGHTEN ->
                                                    Allowed.OWNER;
                                        },
                                guard));
    }

    @Override
    public DoctorAnswer doctor(final Call<DoctorRequest> call) {
        // The same probes the CLI prints, through the same object, so a machine cannot
        // be called ready here and unready there.
        final var result = new MachineReadiness(context).assess();
        return DoctorAnswer.builder()
                .probes(result.probes().stream().map(MachineMethods::probe).toList())
                .ready(result.ready())
                .build();
    }

    private static Probe probe(final org.fuin.porelo.app.identity.Probe probe) {
        return Probe.builder()
                .name(probe.name())
                .state(probe.state().name())
                .detail(probe.detail())
                .action(probe.action() == null ? "" : probe.action())
                .build();
    }

    @Override
    public NodeAnswer node(final Call<NodeRequest> call) {
        // Minted on first ask and kept. A client cannot work this out: a hostname has
        // many spellings and a forwarded socket looks nothing like your own tunnel to
        // the same place, so the same node can sit twice in a list of machines and
        // deliver every clearance question twice.
        final String id = NodeIdentity.of(context.paths().nodeIdFile(), context.limits());
        final PersonsClientPort read = port.get();
        final Integer at = read.port();
        return NodeAnswer.builder()
                .id(id)
                .matrixPort(at == null ? null : at.longValue())
                .matrixPortRefused(read.refused())
                .build();
    }

    @Override
    public ProcessAnswer process(final Call<ProcessRequest> call) {
        // Asked of the daemon: it is not dumpable, so /proc/<pid>/exe is root's to
        // read, while a process always reads its own.
        return ProcessAnswer.builder()
                .pid(ProcessHandle.current().pid())
                .executable(executable())
                .build();
    }

    @Override
    public LimitsAnswer limits(final Call<LimitsRequest> call) {
        final LimitFactors limits = context.limits();
        return LimitsAnswer.builder()
                .line(limits.line())
                .services(limits.services().doubleValue())
                .machines(limits.machines().doubleValue())
                .polling(limits.polling().doubleValue())
                .retries(limits.retries().doubleValue())
                .build();
    }

    @Override
    public AccountSettingsAnswer accountSettings(final Call<AccountSettingsRequest> call) {
        final AccountConfig account = context.account();
        return AccountSettingsAnswer.builder()
                .certificateDays(account.certificateDays())
                .cardDays(account.cardDays())
                .renewNoticeDays(account.renewNoticeDays())
                .askedAboutDays(account.askedAboutDays())
                .keptDays(account.keptDays())
                .checkouts(MadeCheckouts.folder(context).toString())
                .build();
    }

    @Override
    public McpMethodsAnswer mcpMethods(final Call<McpMethodsRequest> call) {
        return McpMethods.answer();
    }

    @Override
    public InstallationAnswer installation(final Call<InstallationRequest> call) {
        // The same reader the CLI prints, so the two cannot answer one machine apart.
        final MachineInstallation.Answer answer;
        try {
            answer = MachineInstallation.of(context).read();
        } catch (final MachineInstallation.Unread ex) {
            throw new InstallationUnread(ex.getMessage());
        }
        return InstallationAnswer.builder()
                .kind(answer.kind())
                .features(answer.features().stream().map(MachineMethods::feature).toList())
                .build();
    }

    private static InstalledFeature feature(final MachineInstallation.Feature feature) {
        return InstalledFeature.builder()
                .name(feature.name())
                .state(feature.state())
                .stopped(feature.stopped())
                .reason(feature.reason())
                .before(feature.before())
                .missing(feature.missing())
                .holders(feature.holders().stream().map(MachineMethods::holder).toList())
                .build();
    }

    /**
     * A holder as {@code porelo feature holders --json} prints it: a live record's fields, or its
     * program's name where it gave no reason.
     */
    private static FeatureHolder holder(final org.fuin.porelo.core.feature.FeatureHolder holder) {
        final FeatureRecord known = holder.record();
        if (known == null) {
            return FeatureHolder.builder()
                    .user(holder.user())
                    .pid(holder.pid())
                    .start(holder.start())
                    .comm(new Given<>(holder.comm()))
                    .build();
        }
        return FeatureHolder.builder()
                .holder(known.holder())
                .user(known.user())
                .pid(holder.pid())
                .start(known.start())
                .since(DateTimeFormatter.ISO_INSTANT.format(known.since()))
                .why(known.why())
                .build();
    }

    @Override
    public FolderAnswer folder(final Call<FolderRequest> call) {
        final FolderAsk ask = FolderAsk.of(call.request());
        return read(() -> MachineFolders.list(context.paths().xdg().home(), ask));
    }

    @Override
    public CheckoutAnswer checkout(final Call<CheckoutRequest> call) {
        final Path path = FolderAsk.checkout(call.request());
        return read(() -> MachineFolders.checkout(context.runner(), path));
    }

    /** One reading of a folder, which may be refused. */
    @FunctionalInterface
    private interface FolderReading<A> {
        A read() throws MachineFolders.Refused, IOException;
    }

    private static <A> A read(final FolderReading<A> reading) {
        try {
            return reading.read();
        } catch (final MachineFolders.Refused ex) {
            throw new FolderRefused(ex.path(), ex.reason().name());
        } catch (final IOException ex) {
            throw new Failed(FileFailure.said("the folder cannot be read", ex));
        }
    }

    /** Runs what {@code porelo tighten} runs. */
    @Override
    public TightenAnswer tighten(final Call<TightenRequest> call) {
        final Tightening.Outcome outcome;
        try {
            outcome = Tightening.of(context.paths().xdg(), call.request().dryRun());
        } catch (final IOException ex) {
            throw new Failed(FileFailure.said("cannot look through it", ex));
        }
        return TightenAnswer.builder()
                .found(outcome.found())
                .changes(
                        outcome.changes().stream()
                                .map(
                                        change ->
                                                TightenedPath.builder()
                                                        .path(change.path().toString())
                                                        .from(change.from())
                                                        .to(change.to())
                                                        .build())
                                .toList())
                .left(
                        outcome.left().stream()
                                .map(
                                        left ->
                                                LeftLoose.builder()
                                                        .path(left.path().toString())
                                                        .reason(left.reason().name())
                                                        .build())
                                .toList())
                .build();
    }

    private static String executable() {
        try {
            return Files.readSymbolicLink(Path.of("/proc/self/exe")).toString();
        } catch (final IOException ex) {
            throw new Failed(FileFailure.said("this daemon's own executable cannot be read", ex));
        }
    }
}
