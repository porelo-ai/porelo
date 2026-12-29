package org.fuin.porelo.app;

import static org.assertj.core.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.identity.Probe;
import org.fuin.porelo.app.kernel.PoreloPaths;
import org.fuin.porelo.core.process.CommandResult;
import org.junit.jupiter.api.Test;

/** A readiness answer must use the same findings it returns. */
class MachineReadinessTest {
    @Test
    void readinessAndFindingsComeFromOneImmutableReading() {
        final AtomicInteger calls = new AtomicInteger();
        final List<Probe> findings =
                new ArrayList<>(List.of(Probe.missing("git", "absent", "install git")));
        final var result =
                MachineReadiness.assess(
                        () -> {
                            calls.incrementAndGet();
                            return findings;
                        });
        findings.clear();
        assertThat(result.ready()).as("missing dependencies refuse readiness").isFalse();
        assertThat(result.probes())
                .as("the returned findings cannot drift after assessment")
                .hasSize(1);
        assertThat(calls.get()).as("one observation supplies both fields").isEqualTo(1);
    }

    @Test
    void degradedAndUnknownFindingsDoNotPreventWork() {
        final var result =
                MachineReadiness.assess(
                        () ->
                                List.of(
                                        Probe.degraded("one", "degraded", "inspect"),
                                        Probe.unknown("two", "unknown", "inspect")));
        assertThat(result.ready())
                .as("the readiness rule preserves usable degraded machines")
                .isTrue();
    }

    @org.junit.jupiter.api.io.TempDir java.nio.file.Path dir;

    private Probe pasta(final String help) {
        final var context =
                new PoreloContext(
                        command -> new CommandResult(command, 0, "", help),
                        new PoreloPaths(
                                org.fuin.porelo.core.config.XdgPaths.of(name -> null, dir),
                                dir.resolve("bin")),
                        arguments -> 0);
        return new MachineReadiness(context).pasta(() -> java.nio.file.Path.of("/usr/bin/pasta"));
    }

    @Test
    void pastaIsReportedImmediatelyAfterTheRootlessNetwork() {
        final var context =
                new PoreloContext(
                                command -> new CommandResult(command, 0, "", ""),
                                new PoreloPaths(
                                        org.fuin.porelo.core.config.XdgPaths.of(name -> null, dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);

        assertThat(new MachineReadiness(context).probes())
                .extracting(Probe::name)
                .containsSequence("rootless network", "pasta");
    }

    // Harm: every start is refused over an image's rights, and nothing names the list that made
    // them.
    @Test
    void aListThatLetsOthersWriteInTheImagesStorageIsNamedWithItsRemedy() throws Exception {
        final java.nio.file.Path layers =
                java.nio.file.Files.createDirectories(dir.resolve("storage/overlay"));
        AccessLists.openToAll(layers);

        assertThat(imageStorage(layers))
                .satisfies(
                        probe -> {
                            assertThat(probe.state()).isEqualTo(Probe.State.MISSING);
                            assertThat(probe.detail())
                                    .contains("default access list", layers.toString());
                            assertThat(probe.action())
                                    .contains(
                                            "podman unshare setfacl -R -k " + layers,
                                            "--rebuild EVERYTHING");
                        });
    }

    @Test
    void aLayerUnpackedUnderSuchAListIsNamedThoughTheListAboveIsGone() throws Exception {
        final java.nio.file.Path layers = dir.resolve("storage/overlay");
        final java.nio.file.Path files =
                java.nio.file.Files.createDirectories(layers.resolve("0a1b/diff"));
        AccessLists.openToAll(files);

        final Probe probe = imageStorage(layers);

        assertThat(probe.state())
                .as("only an image made of it is refused")
                .isEqualTo(Probe.State.DEGRADED);
        assertThat(probe.detail()).contains(files.toString());
    }

    @Test
    void aStorageWithoutSuchAListIsHealthy() throws Exception {
        final java.nio.file.Path layers = dir.resolve("storage/overlay");
        java.nio.file.Files.createDirectories(layers.resolve("0a1b/diff"));

        assertThat(imageStorage(layers).state()).isEqualTo(Probe.State.OK);
    }

    // Harm: every newly set up machine is warned of a storage that has nothing wrong.
    @Test
    void aFilePodmanItselfPutsBesideTheLayersIsNoLayer() throws Exception {
        final java.nio.file.Path layers =
                java.nio.file.Files.createDirectories(dir.resolve("storage/overlay"));
        final java.nio.file.Path note =
                java.nio.file.Files.writeString(layers.resolve(".has-mount-program"), "true");
        // Stands for the device podman may put there, which no test can make.
        java.nio.file.Files.createSymbolicLink(layers.resolve("backingFsBlockDev"), note);

        final Probe alone = imageStorage(layers);
        assertThat(alone.state()).as(alone.detail()).isEqualTo(Probe.State.OK);

        final java.nio.file.Path files =
                java.nio.file.Files.createDirectories(layers.resolve("0a1b/diff"));
        AccessLists.openToAll(files);
        final Probe beside = imageStorage(layers);
        assertThat(beside.state())
                .as("a layer beside it is still looked at")
                .isEqualTo(Probe.State.DEGRADED);
        assertThat(beside.detail()).contains(files.toString());
    }

    @Test
    void aStorageThatHoldsNoLayerYetOrIsNotMadeYetIsHealthy() throws Exception {
        final java.nio.file.Path layers = dir.resolve("storage/overlay");

        assertThat(imageStorage(layers).state()).as("not made").isEqualTo(Probe.State.OK);
        java.nio.file.Files.createDirectories(layers);
        assertThat(imageStorage(layers).state()).as("empty").isEqualTo(Probe.State.OK);
    }

    // Harm: podman's mapped copies of an image belong to another uid, so every machine that has one
    // is told to change rights nobody has to change.
    @Test
    void aLayerThisAccountCannotEnterIsLeftOutAndCounted() throws Exception {
        final java.nio.file.Path layers = dir.resolve("storage/overlay");
        final java.nio.file.Path layer = layers.resolve("0a1b");
        java.nio.file.Files.createDirectories(layer.resolve("diff"));

        final Probe probe = closed(layer, () -> imageStorage(layers));

        assertThat(probe.state()).as(probe.detail()).isEqualTo(Probe.State.OK);
        assertThat(probe.detail()).contains("1 layer left out");
        assertThat(probe.action()).as("nothing to do").isNull();
    }

    // Harm: one layer nobody can enter hides the list in another, which opens a task's image.
    @Test
    void aListIsNamedWhateverLayersCannotBeEnteredBesideIt() throws Exception {
        final java.nio.file.Path layers = dir.resolve("storage/overlay");
        final java.nio.file.Path files =
                java.nio.file.Files.createDirectories(layers.resolve("5e5e/diff"));
        AccessLists.openToAll(files);
        final List<java.nio.file.Path> shut = new java.util.ArrayList<>();
        // The order a folder is listed in is the file system's: with many, some come first.
        for (int each = 0; each < 40; each++) {
            shut.add(layers.resolve("%02x".formatted(each * 6)));
            java.nio.file.Files.createDirectories(shut.getLast().resolve("diff"));
        }

        final Probe probe = closed(shut, () -> imageStorage(layers));

        assertThat(probe.state()).as(probe.detail()).isEqualTo(Probe.State.DEGRADED);
        assertThat(probe.detail()).contains(files.toString(), "40 layers left out");
        assertThat(probe.action()).contains("podman unshare setfacl -R -k " + layers);
    }

    @Test
    void aStorageThatCannotBeListedIsStillAWarning() throws Exception {
        final java.nio.file.Path layers = dir.resolve("storage/overlay");
        java.nio.file.Files.createDirectories(layers.resolve("0a1b/diff"));

        final Probe probe = closed(layers, () -> imageStorage(layers));

        assertThat(probe.state()).isEqualTo(Probe.State.UNKNOWN);
        assertThat(probe.detail()).contains("cannot be looked through", layers.toString());
    }

    private static Probe closed(
            final java.nio.file.Path folder, final java.util.function.Supplier<Probe> look)
            throws java.io.IOException {
        return closed(List.of(folder), look);
    }

    /** Looks while nobody may enter the folders, and opens them again for the clean-up. */
    private static Probe closed(
            final List<java.nio.file.Path> folders, final java.util.function.Supplier<Probe> look)
            throws java.io.IOException {
        final var none = java.nio.file.attribute.PosixFilePermissions.fromString("---------");
        final var own = java.nio.file.attribute.PosixFilePermissions.fromString("rwx------");
        try {
            for (final java.nio.file.Path folder : folders) {
                java.nio.file.Files.setPosixFilePermissions(folder, none);
            }
            return look.get();
        } finally {
            for (final java.nio.file.Path folder : folders) {
                java.nio.file.Files.setPosixFilePermissions(folder, own);
            }
        }
    }

    // Harm: after every upgrade the machine is called not ready, though the next start renews the
    // files by itself.
    @Test
    void hookFilesOfAnotherVersionAreSaidToBeRenewedByTheNextStart() throws Exception {
        final PoreloContext context = hooksInstalled();
        final java.nio.file.Path file =
                context.paths().hooksDirectory().resolve("porelo-hook-nft-poststop.json");
        java.nio.file.Files.writeString(file, "{}\n");

        final Probe probe = hooks(context);

        assertThat(probe.state()).as(probe.detail()).isEqualTo(Probe.State.DEGRADED);
        assertThat(probe.detail())
                .contains("another version", file.toString(), "next start of a task renews them");
        assertThat(probe.action()).contains("porelo setup");
        assertThat(MachineReadiness.ready(List.of(probe))).as("tasks start here").isTrue();
    }

    @Test
    void hooksThatDoNotRunStayMissing() throws Exception {
        final PoreloContext gone = hooksInstalled();
        java.nio.file.Files.delete(gone.paths().binaryDirectory().resolve("porelo-hook-nft"));
        assertThat(hooks(gone).state()).as("a program is gone").isEqualTo(Probe.State.MISSING);

        final PoreloContext shadowed = hooksInstalled();
        java.nio.file.Files.writeString(
                shadowed.hooks().dropInFile().resolveSibling("99-other.conf"),
                "[engine]\nhooks_dir = [\"/elsewhere\"]\n");
        assertThat(hooks(shadowed).state()).as("shadowed").isEqualTo(Probe.State.MISSING);
    }

    /** A machine whose hooks are registered as this version does it, with programs that exist. */
    private PoreloContext hooksInstalled() throws java.io.IOException {
        final var context =
                new PoreloContext(
                        command -> new CommandResult(command, 0, "", ""),
                        new PoreloPaths(
                                org.fuin.porelo.core.config.XdgPaths.of(name -> null, dir),
                                dir.resolve("bin")),
                        arguments -> 0);
        context.hooks().install();
        java.nio.file.Files.createDirectories(context.paths().binaryDirectory());
        for (final String name :
                List.of("porelo-hook-nft", "porelo-hook-supervisor", "porelo-hook-reader")) {
            final java.nio.file.Path program = context.paths().binaryDirectory().resolve(name);
            java.nio.file.Files.writeString(program, "");
            program.toFile().setExecutable(true);
        }
        assertThat(hooks(context).state()).as("before").isEqualTo(Probe.State.OK);
        return context;
    }

    private static Probe hooks(final PoreloContext context) {
        return new MachineReadiness(context).read(MachineReadiness.Footing.HOOKS).getFirst();
    }

    /** What doctor says of the storage on a machine whose podman keeps its layers there. */
    private Probe imageStorage(final java.nio.file.Path layers) {
        final var context =
                new PoreloContext(
                                command ->
                                        new CommandResult(
                                                command,
                                                0,
                                                command.describe().contains("GraphRoot")
                                                        ? layers + "\n"
                                                        : "",
                                                ""),
                                new PoreloPaths(
                                        org.fuin.porelo.core.config.XdgPaths.of(name -> null, dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        return new MachineReadiness(context)
                .probes().stream()
                        .filter(probe -> "image storage".equals(probe.name()))
                        .findFirst()
                        .orElseThrow(() -> new AssertionError("no line on the image storage"));
    }

    @Test
    void aRuntimeWithoutAHostLeavesTheNetworkAndTheStaleProcessOutAndSaysSo() {
        final org.fuin.porelo.runtime.recording.BareRuntime bare =
                new org.fuin.porelo.runtime.recording.BareRuntime();
        final var context =
                new PoreloContext(
                                command -> new CommandResult(command, 0, "", ""),
                                new PoreloPaths(
                                        org.fuin.porelo.core.config.XdgPaths.of(name -> null, dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> bare);

        final List<Probe> probes = new MachineReadiness(context).probes();

        assertThat(probes)
                .filteredOn(probe -> "rootless network".equals(probe.name()))
                .singleElement()
                .satisfies(
                        probe -> {
                            assertThat(probe.state())
                                    .as("not asked, so not known")
                                    .isEqualTo(Probe.State.UNKNOWN);
                            assertThat(probe.detail())
                                    .isEqualTo("left out: " + MachineReadiness.NO_HOST);
                        });
        assertThat(probes)
                .filteredOn(probe -> "podman".equals(probe.name()))
                .singleElement()
                .satisfies(
                        probe ->
                                assertThat(probe.detail())
                                        .as("the version is the runtime's own fact")
                                        .isEqualTo(
                                                bare.state().version
                                                        + "; whether a process it needs is gone"
                                                        + " was left out: "
                                                        + MachineReadiness.NO_HOST));
    }

    @Test
    void pastaWithTheOptionSaysItKnowsTheOption() {
        final Probe probe =
                pasta("Usage: pasta [OPTION]... [COMMAND] [ARG]...\n  --map-host-loopback ADDR\n");

        assertThat(probe.name()).isEqualTo("pasta");
        assertThat(probe.state()).isEqualTo(Probe.State.OK);
        assertThat(probe.detail()).isEqualTo("pasta knows --map-host-loopback");
    }

    @Test
    void pastaWithoutTheOptionIsMissingWithThePackageToInstall() {
        final Probe probe =
                pasta(
                        "pasta: unrecognized option '--map-host-loopback'\n"
                                + "Usage: pasta [OPTION]... [COMMAND] [ARG]...\n"
                                + "  --config-net  Configure networking in namespace\n");

        assertThat(probe.name()).isEqualTo("pasta");
        assertThat(probe.state()).isEqualTo(Probe.State.MISSING);
        assertThat(probe.detail())
                .isEqualTo(
                        "pasta lacks --map-host-loopback; install the distribution's current passt"
                                + " package");
        assertThat(probe.action()).isEqualTo("install the distribution's current passt package");
    }

    @Test
    void aPodmanThatDoesNotSayItsNetworkIsMissingInTheWordsAStartIsRefusedWith() {
        // Harm: a machine whose every start is refused is said to run tasks.
        final var recording = new org.fuin.porelo.runtime.recording.RecordingRuntime();
        recording.state().rootlessNetwork = null;
        final var context =
                new PoreloContext(
                                command -> new CommandResult(command, 0, "", ""),
                                new PoreloPaths(
                                        org.fuin.porelo.core.config.XdgPaths.of(name -> null, dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(settings -> recording);

        final Probe probe =
                new MachineReadiness(context)
                        .read(MachineReadiness.Footing.ROOTLESS_NETWORK)
                        .getFirst();

        assertThat(probe.state()).isEqualTo(Probe.State.MISSING);
        assertThat(probe.detail() + "; " + probe.action())
                .as("one sentence and one remedy, doctor's and the start's")
                .isEqualTo(
                        org.fuin.porelo.app.task.HostNetwork.refusal(
                                        recording.host().orElseThrow(), "ubuntu:24.04")
                                .orElseThrow());
    }

    @Test
    void anAbsentPastaIsMissingWithThePackageToInstall() {
        final var context =
                new PoreloContext(
                        command -> {
                            throw new AssertionError("nothing to run");
                        },
                        new PoreloPaths(
                                org.fuin.porelo.core.config.XdgPaths.of(name -> null, dir),
                                dir.resolve("bin")),
                        arguments -> 0);

        final Probe probe =
                new MachineReadiness(context)
                        .pasta(
                                () -> {
                                    throw new java.io.UncheckedIOException(
                                            new java.io.IOException("missing"));
                                });

        assertThat(probe.state())
                .as("what the package brings is not there")
                .isEqualTo(Probe.State.MISSING);
        assertThat(probe.detail())
                .as("podman may find one elsewhere, and a start goes by what podman says")
                .isEqualTo(
                        "pasta was not found among the distribution's programs; a start is refused"
                                + " only where podman does not find one either");
        assertThat(probe.action()).contains("passt package");
    }

    @Test
    void unreadablePastaHelpIsUnknownAndSaysAStartIsNotRefused() {
        final Probe probe = pasta("");

        assertThat(probe.name()).isEqualTo("pasta");
        assertThat(probe.state()).isEqualTo(Probe.State.UNKNOWN);
        assertThat(probe.detail()).contains("could not read", "not refused");
        assertThat(probe.action()).contains("pasta --help");
    }

    @Test
    void aProjectWhoseFileDoesNotReadIsNamedWithItsErrorAndIsNoLeftover() throws Exception {
        final var xdg =
                org.fuin.porelo.core.config.XdgPaths.of(
                        name ->
                                switch (name) {
                                    case "XDG_CONFIG_HOME" -> dir.resolve("config").toString();
                                    case "XDG_DATA_HOME" -> dir.resolve("data").toString();
                                    case "XDG_STATE_HOME" -> dir.resolve("state").toString();
                                    case "XDG_RUNTIME_DIR" -> dir.resolve("run").toString();
                                    default -> null;
                                },
                        dir);
        final var context =
                new PoreloContext(
                                new org.fuin.porelo.testing.FakeCommandRunner(),
                                new PoreloPaths(xdg, dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final var file =
                java.nio.file.Files.createDirectories(dir.resolve("hand")).resolve("project.yml");
        java.nio.file.Files.writeString(file, "image:\n  from: \"ubuntu:24.04\"\n");
        java.nio.file.Files.writeString(
                java.nio.file.Files.createDirectories(context.paths().projects().projectRegistry())
                        .resolve("handmade"),
                file + "\n");
        final var readiness = new MachineReadiness(context);

        final Probe projects = readiness.projects();
        final Probe leftovers = readiness.leftovers();

        assertThat(projects.state()).isEqualTo(Probe.State.DEGRADED);
        assertThat(projects.detail())
                .contains("handmade does not read: ", "'project' is required")
                .doesNotContain("unreadable");
        assertThat(projects.action()).isEqualTo("correct " + file);
        assertThat(projects.detail()).as("one line").doesNotContain("\n");
        assertThat(leftovers.state()).isEqualTo(Probe.State.OK);
        assertThat(leftovers.detail()).doesNotContain("handmade", "left over");
    }

    /** Harm: the password stays unencrypted on disk, or reaches a terminal through the report. */
    @Test
    void storedAddressesThatHoldUserInformationAreNamedByNameAndFileAlone()
            throws java.io.IOException {
        final var context =
                new PoreloContext(
                                command -> new CommandResult(command, 0, "", ""),
                                new PoreloPaths(
                                        org.fuin.porelo.core.config.XdgPaths.of(name -> null, dir),
                                        dir.resolve("bin")),
                                arguments -> 0)
                        .withRuntimes(org.fuin.porelo.runtime.TestRuntimes.PODMAN);
        final var data = context.paths().xdg().data();
        try (var packages =
                org.fuin.porelo.app.testsupport.PackagedFiles.under(dir.resolve("packages"))) {
            assertThat(new MachineReadiness(context).probes())
                    .as("shown only when there is one")
                    .noneMatch(probe -> "stored addresses".equals(probe.name()));

            final var search = data.resolve("destinations/mine.yaml");
            final var models = data.resolve("providers/models.yaml");
            java.nio.file.Files.createDirectories(search.getParent());
            java.nio.file.Files.createDirectories(models.getParent());
            java.nio.file.Files.writeString(
                    search, "name: search\nupstream: https://walnut:plumtree@host.example\n");
            java.nio.file.Files.writeString(
                    models, "name: models\nupstream: https://walnut@host.example\n");
            final var maps =
                    packages.install(
                            "usr/share/porelo/destinations/maps.yaml",
                            "name: maps\nupstream: https://walnut:plumtree@maps.example\n");

            final var probes = new MachineReadiness(context).probes();

            assertThat(probes)
                    .filteredOn(probe -> "stored addresses".equals(probe.name()))
                    .singleElement()
                    .satisfies(
                            probe -> {
                                assertThat(probe.state()).isEqualTo(Probe.State.DEGRADED);
                                assertThat(probe.detail())
                                        .contains("destination 'search' in " + search)
                                        .contains("provider 'models' in " + models)
                                        .contains("destination 'maps' in " + maps);
                                assertThat(probe.action())
                                        .contains("remove the user name and password")
                                        .contains("change the password at the service")
                                        .contains("declare one of the same name");
                                assertThat(probe.detail() + probe.action())
                                        .doesNotContain("walnut", "plumtree");
                            });

            java.nio.file.Files.delete(models);
            java.nio.file.Files.delete(search);
            java.nio.file.Files.writeString(
                    data.resolve("destinations/maps.yaml"),
                    "name: maps\nupstream: https://maps.example\n");
            assertThat(MachineReadiness.refusedAddresses(context))
                    .as("the person's own file is what was asked for")
                    .isNull();
        }
    }
}
