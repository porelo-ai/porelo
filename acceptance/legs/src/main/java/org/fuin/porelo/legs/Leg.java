package org.fuin.porelo.legs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.fuin.porelo.machines.AgentLeg;
import org.fuin.porelo.machines.Credential;
import org.fuin.porelo.machines.HostKey;
import org.fuin.porelo.machines.Kind;
import org.fuin.porelo.machines.Lease;
import org.fuin.porelo.machines.Machines;
import org.fuin.porelo.machines.RemoteSession;
import org.fuin.porelo.machines.Spec;
import org.fuin.porelo.machines.Ssh;
import org.fuin.porelo.machines.Stopping;
import org.jspecify.annotations.Nullable;

/**
 * One test leg: rent a machine, build the product on it, and see what it does.
 *
 * <p><strong>The same steps wherever it is driven from.</strong> CI runs this against a rented
 * machine and so can a developer, which is the point - when the build minutes run out, or a failure
 * needs a second look, the leg is not something only a workflow can perform.
 *
 * <p><strong>Nothing here decides what to test.</strong> The build command, the installation and
 * the end-to-end script are the repository's, run as they are; this class rents the machine, puts
 * the tree on it, and reports. A driver that quietly did something different from CI would be worse
 * than no driver.
 */
public final class Leg {

    /** Where the working tree goes on the machine. */
    private static final String REPO = "/home/build/porelo";

    /** The user a leg runs as: unprivileged, because that is the shape a task runs in. */
    private static final String USER = "build";

    /** What the accounts beside the build user are called, numbered from 2. */
    private static final String EXTRA = "accept";

    /**
     * The second pass's reports, beside the first's: the pom's plugins with the JSON report under
     * its own name.
     */
    static final String RESTART_REPORT =
            "pretty, html:target/acceptance-restart.html, json:target/acceptance-restart.json";

    /** The tag of a scenario that touches the whole machine - a restart - and so runs alone. */
    private static final String MACHINE_WIDE = "@restart";

    /**
     * The tag of a scenario that needs Porelo's package installed for everyone, which a leg never
     * does: it installs this tree's build into its account.
     */
    private static final String PACKAGE_ONLY = "@machine-package";

    private static final String MACHINE_WIDE_EXCLUDED =
            "not " + MACHINE_WIDE + " and not @upgrade and not " + PACKAGE_ONLY;

    /**
     * The scenarios a run under gVisor takes: all but those that hold for the standard runtime
     * alone.
     */
    private static final String UNDER_GVISOR_TAGS = "not @standard-runtime";

    /**
     * How the product is built, named once and identical to what CI runs.
     *
     * <p><strong>The run number has to travel with it.</strong> These binaries are compiled here
     * and packaged on the runner, and the version is decided in both places: the packaging passes
     * {@code -Dporelo.snapshot.run=<run number>}, and the root pom marks a build '+local.<stamp>'
     * when GITHUB_RUN_ID is absent. On a rented machine it is absent, so a CI run produced a
     * package called 0.1.0~snapshot.129 holding a binary that called itself
     * 0.1.0~snapshot.0+local.20260911T121128 - a local build, shipped as a CI one. Caught by the
     * package check comparing the two for the first time, on the first run after it learned to.
     *
     * <p>Outside CI neither is set, nothing is passed, and the remote build marks itself local -
     * which is what it is.
     *
     * <p><strong>Which modules is the tree's own {@code ci/leg-build.sh}</strong>, the same script
     * the machine images' build proves an image with. This leg lives in the tree it builds, so the
     * script is always there.
     *
     * @param runId GITHUB_RUN_ID, or {@code null} outside CI.
     * @param runNumber GITHUB_RUN_NUMBER, or {@code null} outside CI.
     * @return The command to run on the machine.
     */
    static String build(
            @org.jspecify.annotations.Nullable String runId,
            @org.jspecify.annotations.Nullable String runNumber) {
        return "cd "
                + REPO
                + " && JAVA_HOME=/opt/graalvm GRAALVM_HOME=/opt/graalvm "
                // Exported rather than only passed as a property: what the profile switches on is
                // the variable, and a -D would leave it active while the version said otherwise.
                + (runId == null ? "" : "GITHUB_RUN_ID=" + runId + " ")
                + "PATH=/opt/graalvm/bin:$PATH sh "
                + BUILD_SCRIPT
                + (runNumber == null ? "" : " " + runNumber);
    }

    /** The root runtime entry taken from the tree under test. */
    static final String GVISOR_SCRIPT = "dist/dist-setup/porelo-gvisor.sh";

    /** The tree's own build for a rented machine, from its root. */
    static final String BUILD_SCRIPT = "ci/leg-build.sh";

    /**
     * Installs the stub build reader for the account, under the forge name the suite's projects
     * give it, when the tree built one. Shell, run from anywhere.
     *
     * @param binary Where the build put it.
     * @return The command; true when there is nothing to install.
     */
    static String installBuildStub(final String binary) {
        // Whether it is there, not whether it is executable: an upload over SCP drops the execute
        // bit, and install sets it.
        return "if [ -f "
                + binary
                + " ]; then install -D -m 0755 "
                + binary
                + " \"$HOME/.local/share/porelo/adapters/stub-forge/adapter\""
                + " && chmod go-w \"$HOME/.local/share/porelo/adapters/stub-forge\"; fi";
    }

    /**
     * Installs the ecosystem stub into the account when it was built or uploaded.
     *
     * @param binary The built executable, quoted for the shell.
     * @return The command, which also succeeds when no binary was built.
     */
    static String installEcosystemStub(final String binary) {
        return "if [ -f "
                + binary
                + " ]; then install -D -m 0755 "
                + binary
                + " \"${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-ecosystem/adapter\""
                + " && chmod go-w \"${XDG_DATA_HOME:-$HOME/.local/share}/porelo/adapters/stub-ecosystem\"; fi";
    }

    /**
     * What a leg sends home, and what the publish job installs: one path from the tree's root per
     * line.
     *
     * <p>The stub agent is packaged so that the package checks still have an agent package to
     * install and can prove {@code Depends: porelo} resolves. It is never published.
     */
    static final String BINARIES = "ci/leg-binaries";

    /**
     * What the suite needs beside {@link #BINARIES} and no package carries: sent home with them,
     * and named in no manifest, so the publish job never takes one.
     */
    static final String TEST_BINARIES = "ci/leg-test-binaries";

    /** Installs the build into the account, as a package would; from the tree's root. */
    static final String INSTALL_SCRIPT = "ci/leg-install.sh";

    /**
     * Installs what the build made, then sets the account up.
     *
     * @return The command to run on the machine.
     */
    static String install() {
        return "cd " + REPO + " && sh " + INSTALL_SCRIPT + " && ~/.local/bin/porelo setup";
    }

    /** Names what came back, so the publish job can refuse a leg that sent nothing. */
    private static final String MANIFEST = "fetched.txt";

    private Leg() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * What a leg is asked to do.
     *
     * @param os Which operating system's snapshot to boot.
     * @param providerOverride Server types to try, in order; empty lets the build kind choose.
     * @param credential The key to connect with.
     * @param archive A tar of the working tree.
     * @param keep Whether to leave the machines running, to look at a failure.
     * @param into Where to put the built binaries, or {@code null} to leave them on the machine.
     * @param built What an earlier leg's {@code into} holds, installed in place of a build, or
     *     {@code null} to build.
     * @param suite The repository to run the acceptance suite from, or {@code null} not to.
     * @param accounts How many accounts run the suite's features beside each other; 1 runs them in
     *     order.
     * @param machines How many machines share the features, with one more for what restarts its
     *     machine; 0 runs everything on one.
     * @param gvisor Whether the suite runs its tasks under gVisor, without the scenarios of the
     *     standard runtime alone.
     */
    record Order(
            String os,
            List<String> providerOverride,
            Credential credential,
            Path archive,
            boolean keep,
            @Nullable Path into,
            @Nullable Path built,
            @Nullable Path suite,
            int accounts,
            int machines,
            boolean gvisor) {}

    /**
     * Runs a leg.
     *
     * @param machines Where the machines come from - rented, or already here.
     * @param order What to do.
     * @throws IOException If any step fails, saying which.
     */
    static void run(final Machines machines, final Order order) throws IOException {
        final Path suite = order.suite();
        final Map<String, Beside.Part> parts = new java.util.LinkedHashMap<>();
        if (order.machines() == 0 || suite == null) {
            parts.put(order.os(), beside -> onOne(machines, order, beside, null, () -> suite));
            new Beside().run(parts);
            return;
        }
        final Path copies = Files.createTempDirectory("porelo-leg-parts");
        // Compiled once, while the machines are rented and prepared: every part's own Maven would
        // otherwise compile the same modules at the same time.
        final java.util.concurrent.CountDownLatch compiled =
                new java.util.concurrent.CountDownLatch(1);
        parts.put(
                "suite",
                beside -> {
                    if (beside.program(new ProcessBuilder(COMPILE_SUITE).directory(suite.toFile()))
                            != 0) {
                        throw new IOException("the acceptance suite does not compile");
                    }
                    compiled.countDown();
                });
        for (final Share share : Share.of(order.machines())) {
            final Path copy = copies.resolve(share.name());
            parts.put(
                    share.name(),
                    beside -> {
                        try {
                            onOne(
                                    machines,
                                    order,
                                    beside,
                                    share,
                                    () -> {
                                        beside.await(compiled);
                                        // Each Maven writes its reports under its own tree.
                                        copied(suite, copy, beside);
                                        return copy;
                                    });
                        } finally {
                            keepTimeline(copy, suite, share);
                        }
                    });
        }
        new Beside().run(parts);
    }

    /** Where a machine's suite runs from, asked for when the machine is ready. */
    @FunctionalInterface
    private interface Tree {
        @Nullable Path get() throws IOException;
    }

    /** What the suite's own command compiles, and no test. */
    private static final List<String> COMPILE_SUITE =
            List.of(
                    "./mvnw",
                    "-B",
                    "-q",
                    "-pl",
                    "acceptance/suite",
                    "-am",
                    "test-compile",
                    "-s",
                    "settings.xml",
                    "-Djapicmp.skip=true");

    /**
     * What one machine of several runs.
     *
     * @param part Which part of the features, from 1; 0 for what restarts the machine.
     * @param of How many parts there are.
     */
    record Share(int part, int of) {

        /**
         * The shares of a leg: every part of the features once, and the restarts.
         *
         * @param machines How many machines share the features.
         * @return The shares.
         */
        static List<Share> of(final int machines) {
            return java.util.stream.IntStream.rangeClosed(0, machines)
                    // The restarts last: they are the shortest, so they may wait for room.
                    .mapToObj(part -> new Share((part + 1) % (machines + 1), machines))
                    .toList();
        }

        String name() {
            return part == 0 ? "restarts" : "features-" + part + "-of-" + of;
        }

        /** Its one pass of {@link #suitePasses} or {@link #gvisorPasses}. */
        List<String> pass(final List<List<String>> passes) {
            final List<String> options =
                    new java.util.ArrayList<>(part == 0 ? passes.getLast() : passes.getFirst());
            if (part > 0) {
                options.add("-Dporelo.acceptance.part=" + part + "/" + of);
            }
            options.add(COMPILED);
            return List.copyOf(options);
        }
    }

    /**
     * Has the compiler go by the files' times alone: it otherwise compares their absolute paths,
     * and a copied tree would be compiled again whole.
     */
    private static final String COMPILED = "-Dmaven.compiler.useIncrementalCompilation=false";

    private static void copied(final Path tree, final Path copy, final Beside beside)
            throws IOException {
        final int status =
                beside.program(
                        new ProcessBuilder(
                                "cp", "-a", tree.toAbsolutePath().toString(), copy.toString()));
        if (status != 0) {
            throw new IOException("could not copy the tree the suite runs from to " + copy);
        }
    }

    /** Puts a part's timeline where the workflow keeps it; a part that ran nothing has none. */
    private static void keepTimeline(final Path copy, final Path suite, final Share share)
            throws IOException {
        final Path made = copy.resolve(TIMELINE);
        if (!Files.isDirectory(made)) {
            return;
        }
        final Path kept = suite.resolve(TIMELINE).resolve(share.name());
        Files.createDirectories(kept);
        try (var files = Files.list(made)) {
            for (final Path file : files.filter(Files::isRegularFile).toList()) {
                Files.copy(
                        file,
                        kept.resolve(file.getFileName()),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        }
    }

    private static final String TIMELINE = "acceptance/suite/target/acceptance-timeline";

    /** Everything one machine does, from renting it to giving it back. */
    private static void onOne(
            final Machines machines,
            final Order order,
            final Beside beside,
            final @Nullable Share share,
            final Tree tree)
            throws IOException {
        final String os = order.os();
        final Credential credential = order.credential();
        final boolean keep = order.keep();
        final Path into = order.into();
        final Path built = order.built();
        final boolean gvisor = order.gvisor();
        // What restarts its machine runs as the build user alone.
        final int accounts = share != null && share.part() == 0 ? 1 : order.accounts();
        final List<String> users = accounts(accounts);
        // root, so this run's key can be given to the build user. The image carries whatever key
        // built it, which is not the key a workflow holds - and a leg that assumed otherwise waited
        // five minutes for an ssh that was never going to be accepted. It passed locally for the
        // worst reason: the same key had built the image.
        final Spec spec =
                new Spec(
                        "porelo-leg-"
                                + os
                                + "-"
                                + machines.runId()
                                + (share == null ? "" : "-" + share.name()),
                        os,
                        Kind.AMD64_BUILD,
                        "root",
                        credential,
                        keep,
                        1,
                        order.providerOverride());
        try (Lease lease = beside.rented(() -> machines.acquire(spec));
                Stopping stopping = Stopping.on(lease, Main.TIME_LIMIT)) {
            beside.goOn();
            lease.awaitSsh();

            step("giving this run's key access to the build user");
            run(
                    lease.ssh(),
                    "install -d -m 0700 -o "
                            + USER
                            + " -g "
                            + USER
                            + " /home/"
                            + USER
                            + "/.ssh && install -m 0600 -o "
                            + USER
                            + " -g "
                            + USER
                            + " /root/.ssh/authorized_keys /home/"
                            + USER
                            + "/.ssh/authorized_keys");

            // Restarting is part of what the suite tests, and without this it cannot: the
            // acceptance user is created with 'useradd' and nothing else, so it had no sudo at all.
            // 'sudo systemd-run --on-active=1s /sbin/reboot' answered "I'm sorry build. I'm afraid
            // I can't do that", the restart step swallowed that, and sixty seconds later the run
            // failed with "The machine never went down" - on both legs, taking 24 unrelated
            // scenarios with it because the connection was already closed.
            //
            // Measured on a rented ubuntu machine: with this file in place the command returns 0,
            // the machine is unreachable within six seconds and answers again after about forty.
            //
            // Two commands, each with its arguments, and nothing else. This is a machine that
            // exists for one run and is deleted after it, but the grant is still written narrowly:
            // a suite that can reboot its machine is not a suite that can do anything else as root.
            // Three programs with any arguments were, since 'systemd-run' and 'systemctl' run
            // whatever they are given.
            step("letting the acceptance user restart the machine");
            run(lease.ssh(), grantRestart(users));

            try (Ssh build = Ssh.to(lease.address(), USER, credential, lease.hostKey())) {
                step("sending the working tree");
                build.upload(order.archive(), "/tmp/tree.tar");
                run(
                        build,
                        "rm -rf "
                                + REPO
                                + " && mkdir -p "
                                + REPO
                                + " && tar -x -C "
                                + REPO
                                + " -f /tmp/tree.tar && rm -f /tmp/tree.tar");

                step("installing this tree's pinned gVisor runtime");
                run(
                        lease.ssh(),
                        "cd "
                                + REPO
                                + " && sh "
                                + GVISOR_SCRIPT
                                + " install"
                                + " && sh "
                                + GVISOR_SCRIPT
                                + " status");

                // The image carries the module of the tree it was built from, so a leg would test
                // that one rather than its own: the fix letting sshd reach the daemon's socket
                // would only have been seen after the next image. Loaded as root from this tree,
                // which is what a person does after installing the package.
                if ("fedora".equals(os)) {
                    step("loading this tree's SELinux policy module");
                    run(
                            lease.ssh(),
                            "cd "
                                    + REPO
                                    + " && bash selinux/install-selinux-policy.sh"
                                    + " && semodule -l | grep -qx porelo_socket");
                }

                // Before anything here runs podman, because that is the only moment the fault
                // shows. With NoNewPrivileges=yes the unit could not set up rootless podman's user
                // namespace after a boot, and every daemon started any other way - by hand here, by
                // a scenario, or after somebody had run podman at a terminal - sailed past it. The
                // unit's own [Service] properties are applied to one podman call that has to make
                // that namespace, and a pause process that already exists would prove nothing, so
                // it is refused.
                step("rootless podman under the daemon unit's own properties, first after boot");
                refuseAnExistingPauseProcess(build);
                final Ssh.Output unit = build.run("cat " + REPO + "/systemd/porelod.service");
                if (unit.status() != 0) {
                    throw new IOException(
                            "the leg failed reading the daemon's unit: " + unit.all().strip());
                }
                final List<String> properties = UnitProperties.service(unit.out());
                System.out.println(
                        "unit properties: "
                                + (properties.isEmpty() ? "none" : String.join(" ", properties)));
                run(
                        build,
                        underTheUnit(properties)
                                + " && echo 'rootless podman set up its namespace under the unit'");

                beside.goOn();
                if (built == null) {
                    buildThere(build);
                } else {
                    step("sending the binaries an earlier job built");
                    send(build, built);
                }

                // Entirely in the user's own directories, with no sudo. Porelo scans
                // ~/.local/share/porelo/providers before /usr/share and resolves hooks from
                // ~/.local/bin before /usr/libexec, so an unprivileged install is a supported shape
                // rather than a shortcut - and it is the shape a task actually runs in: rootless.
                //
                // Every copy matters. An earlier version of this driver left out the providers and
                // the binary, and the leg failed with "No provider 'provider-a' is declared" -
                // which
                // reads like a broken machine and was a broken transcription. The agent is the one
                // this build made, found rather than named; the daemon is started by the scenarios
                // that ask it.
                step("installing as a package would");
                // Where the build put each binary is the tree's to say: ci/leg-install.sh and
                // ci/leg-binaries, which the tree's own build checks against its modules.
                streamed(build, install(), "installing");

                // Where the package would load them, as root, after the binaries are in place and
                // before anything starts the daemon: from then on a task runs in porelo-task, and
                // every scenario whose agent reaches its credential broker says the profile lets
                // it through.
                // The account install lives outside /usr, so porelo and porelod enter porelo
                // themselves. Copied under /etc/apparmor.d, so a restart scenario's boot loads
                // them again.
                if ("ubuntu".equals(os)) {
                    step("loading this tree's AppArmor profiles");
                    run(
                            lease.ssh(),
                            "cd "
                                    + REPO
                                    + " && bash apparmor/install-apparmor-profile.sh"
                                    + " && ls /sys/kernel/security/apparmor/policy/profiles"
                                    + " | grep -q '^porelo-task\\.'");
                }

                step("what porelo thinks of this machine");
                // The podman version too: it decides whether this leg is really covering podman 4
                // or has quietly become a second Fedora. Not fatal - doctor reports, and stopping
                // here would hide the run below.
                System.out.println(
                        build.run(
                                        "podman --version; cd "
                                                + REPO
                                                + " && PATH=$HOME/.local/bin:$PATH porelo doctor 2>&1 "
                                                + "|| echo '(porelo doctor failed)'")
                                .all()
                                .strip());

                beside.goOn();
                if (users.size() > 1) {
                    step(
                            "preparing "
                                    + (users.size() - 1)
                                    + " more accounts, to run features beside each other");
                    for (final String extra : users.subList(1, users.size())) {
                        run(lease.ssh(), prepare(extra));
                        try (Ssh as = Ssh.to(lease.address(), extra, credential, lease.hostKey())) {
                            run(as, "~/.local/bin/porelo setup");
                        }
                    }
                }

                if (into != null) {
                    step("fetching the binaries");
                    fetch(build, into);
                }

                final Path suite = tree.get();
                if (suite != null) {
                    if (gvisor) {
                        step("a container under gVisor in each account");
                        for (final String user : users) {
                            try (Ssh as =
                                    Ssh.to(lease.address(), user, credential, lease.hostKey())) {
                                run(as, UNDER_GVISOR_STARTS);
                            }
                        }
                    }
                    step("what a person does at a terminal");
                    HostServices.around(
                            command -> {
                                final RemoteSession root = lease.ssh();
                                root.reconnect();
                                run(root, command);
                            },
                            environment ->
                                    acceptance(
                                            beside,
                                            share,
                                            suite,
                                            lease.address(),
                                            lease.hostKey(),
                                            credential,
                                            users,
                                            gvisor,
                                            environment));
                    // Said after the scenarios, from the cache's own log: what every account's
                    // pulls were answered with. Without it a log cannot show that the images came
                    // from the machine and not from Docker Hub.
                    step("what the image cache served");
                    System.out.print(
                            reported(
                                    () -> {
                                        // The scenarios that restart the machine took the session
                                        // with them.
                                        final RemoteSession root = lease.ssh();
                                        root.reconnect();
                                        return root.run(CACHE_SERVED).all();
                                    }));
                }
            }
            System.out.println("\n-- the leg passed on " + os + " at " + lease.address());
            if (keep) {
                System.out.println("-- kept, so it can be looked at; it is billing until swept");
            }
        }
    }

    private static void buildThere(final Ssh build) throws IOException {
        step("building");
        // How much of the CPU the host gave to others during the build: a build that took
        // five times its usual time with its threads busy could not be told from a slow
        // host without it.
        final CpuSteal beforeBuild = CpuSteal.parse(build.run(CpuSteal.READ).out());
        streamed(
                build,
                build(System.getenv("GITHUB_RUN_ID"), System.getenv("GITHUB_RUN_NUMBER")),
                "building");
        System.out.println(
                "cpu during the build: "
                        + CpuSteal.between(
                                beforeBuild, CpuSteal.parse(build.run(CpuSteal.READ).out())));
    }

    /** Where the restart grant goes. */
    static final String RESTART_GRANT = "/etc/sudoers.d/90-porelo-acceptance-reboot";

    /**
     * The sudoers lines that let the acceptance accounts restart the machine, one per account.
     *
     * @param users The accounts.
     * @return The lines.
     */
    static List<String> restartGrant(List<String> users) {
        // What the suite asks and nothing more: 'systemd-run' or 'systemctl' with any arguments
        // runs anything as root.
        return users.stream()
                .map(
                        user ->
                                user
                                        + " ALL=(root) NOPASSWD: /usr/bin/systemd-run --on-active\\=1s"
                                        + " /sbin/reboot, /sbin/reboot")
                .toList();
    }

    /**
     * Writes {@link #restartGrant} as root and has {@code visudo} check it.
     *
     * @param users The accounts.
     * @return The command.
     */
    static String grantRestart(List<String> users) {
        return "printf '%s\\n' "
                + String.join(" ", restartGrant(users).stream().map(AgentLeg::quote).toList())
                + " > "
                + RESTART_GRANT
                + " && chmod 0440 "
                + RESTART_GRANT
                + " && visudo -c -f "
                + RESTART_GRANT;
    }

    /**
     * Runs the Cucumber suite from here against the machine.
     *
     * <p>From here rather than on the server because what is being simulated is somebody sitting
     * here: the suite drives a terminal over ssh. A second machine would double what a merge costs
     * to prove the same binary.
     *
     * <p>The key is handed over as material rather than as a path, for the reason {@link
     * Credential} records: writing it to a file made its exact bytes matter, and a stray carriage
     * return failed as "error in libcrypto" naming neither the file nor the reason.
     *
     * @param beside What ends it when another part of the leg fails.
     * @param share What this machine runs, or {@code null} for everything.
     * @param repository Where to run Maven.
     * @param address The machine.
     * @param hostKey The host key the machine was made with, which the suite's kit accepts alone.
     * @param credential The key the suite connects with.
     * @param users The prepared accounts.
     * @param gvisor Whether the tasks run under gVisor.
     * @param environment Capabilities prepared for the ordinary features.
     * @throws IOException If the suite fails, or proves nothing.
     */
    private static void acceptance(
            Beside beside,
            @Nullable Share share,
            Path repository,
            String address,
            HostKey hostKey,
            Credential credential,
            List<String> users,
            boolean gvisor,
            Map<String, String> environment)
            throws IOException {
        if (share != null) {
            step(share.name() + (gvisor ? ", " + UNDER_GVISOR_TAGS + ", under gVisor" : ""));
            suite(
                    beside,
                    repository,
                    address,
                    hostKey,
                    credential,
                    share.part() == 0 ? Map.of() : environment,
                    share.pass(gvisor ? gvisorPasses(users) : suitePasses(users)));
            return;
        }
        if (gvisor) {
            final List<List<String>> passes = gvisorPasses(users);
            step("those " + UNDER_GVISOR_TAGS + ", the tasks under gVisor");
            suite(beside, repository, address, hostKey, credential, environment, passes.getFirst());
            step("those that restart the machine, alone");
            suite(beside, repository, address, hostKey, credential, Map.of(), passes.getLast());
            return;
        }
        // Features beside each other, one account each, and then what touches the whole machine,
        // alone and afterwards: a restart takes every account's daemon and connection with it, so
        // it can neither run beside a feature nor between two scenarios of one. Which scenarios
        // those are is their tag, in the feature, and not a list kept here.
        final List<List<String>> passes = suitePasses(users);
        step(
                "left out: @upgrade, which needs a published predecessor that speaks HTTP, and "
                        + PACKAGE_ONLY
                        + ", which needs the machine-wide package");
        suite(beside, repository, address, hostKey, credential, environment, passes.getFirst());
        step("what touches the whole machine, alone");
        suite(beside, repository, address, hostKey, credential, Map.of(), passes.getLast());
    }

    /**
     * Ends a pass at its first failed scenario, so the leg's job turns red minutes after the fault
     * rather than at the suite's end: a running job's log is not served, only its end is seen.
     */
    static final String FAIL_FAST = "-Dporelo.acceptance.failFast=true";

    /** Keeps transient host services ahead of any scenario that reboots the machine. */
    static List<List<String>> suitePasses(List<String> users) {
        return List.of(
                List.of(
                        "-Dporelo.acceptance.users=" + String.join(",", users),
                        "-Dporelo.acceptance.parallel=true",
                        "-Dporelo.acceptance.parallelism=" + users.size(),
                        "-Dcucumber.filter.tags=" + MACHINE_WIDE_EXCLUDED,
                        FAIL_FAST),
                List.of(
                        "-Dcucumber.filter.tags=" + MACHINE_WIDE + " and not " + PACKAGE_ONLY,
                        "-Dporelo.acceptance.report=" + RESTART_REPORT,
                        FAIL_FAST));
    }

    /**
     * The passes under gVisor: the same two, without the scenarios of the standard runtime alone,
     * and with the kit's property that puts the tasks under gVisor. A pass goes on after a failed
     * scenario: it takes over an hour, and one run is to name each scenario that fails.
     */
    static List<List<String>> gvisorPasses(List<String> users) {
        return List.of(
                List.of(
                        "-Dporelo.acceptance.users=" + String.join(",", users),
                        "-Dporelo.acceptance.parallel=true",
                        "-Dporelo.acceptance.parallelism=" + users.size(),
                        "-Dcucumber.filter.tags="
                                + UNDER_GVISOR_TAGS
                                + " and "
                                + MACHINE_WIDE_EXCLUDED,
                        UNDER_GVISOR),
                List.of(
                        "-Dcucumber.filter.tags="
                                + UNDER_GVISOR_TAGS
                                + " and "
                                + MACHINE_WIDE
                                + " and not "
                                + PACKAGE_ONLY,
                        "-Dporelo.acceptance.report=" + RESTART_REPORT,
                        UNDER_GVISOR));
    }

    private static final String UNDER_GVISOR = "-Dporelo.acceptance.runtime=gvisor";

    /**
     * Starts a container as Porelo does under gVisor and reads from inside which kernel it has: an
     * account that cannot would fail each of its scenarios, one after another.
     */
    static final String UNDER_GVISOR_STARTS =
            "podman --runtime /usr/lib/porelo-gvisor/current/runsc --runtime-flag ignore-cgroups"
                    + " --runtime-flag overlay2=none"
                    + " run --rm --network none --security-opt label=disable ubuntu:24.04 dmesg"
                    + " | grep -qi gvisor && echo \"$(id -un): a container under gVisor starts\"";

    /** Gives readiness only to the process that runs the prepared scenarios. */
    static ProcessBuilder suiteRunner(
            Path repository, List<String> command, Map<String, String> environment) {
        final ProcessBuilder runner = new ProcessBuilder(command).directory(repository.toFile());
        runner.environment().remove("PORELO_ACCEPTANCE_HOST_SERVICES");
        runner.environment().putAll(environment);
        return runner;
    }

    /**
     * A name no test class has. Surefire is asked for it alone, so the modules built on the way to
     * the suite run no unit test: the Build's own job runs them on the same commit, and here they
     * never reached the rented machine. Failsafe reads another property and runs its scenarios.
     */
    static final String NO_UNIT_TEST = "NoUnitTestOnALeg";

    /**
     * The suite's command line for one pass.
     *
     * @param address The machine.
     * @param hostKey The host key it was made with; the kit accepts that one alone when it is
     *     named.
     * @param options What this pass adds.
     * @return The command.
     */
    static List<String> suiteCommand(String address, HostKey hostKey, List<String> options) {
        final List<String> command =
                new java.util.ArrayList<>(
                        List.of(
                                "./mvnw",
                                "-B",
                                "-pl",
                                "acceptance/suite",
                                "-am",
                                "verify",
                                "-s",
                                "settings.xml",
                                // The Build job compares the contracts with their last release.
                                "-Djapicmp.skip=true",
                                "-Dtest=" + NO_UNIT_TEST,
                                "-Dsurefire.failIfNoSpecifiedTests=false",
                                "-Dporelo.acceptance.host=" + address,
                                "-Dporelo.acceptance.user=" + USER,
                                // The suite would otherwise look for a key file that CI
                                // deliberately does not have.
                                "-Dporelo.acceptance.key=unused-the-material-is-in-the-environment"));
        if (hostKey instanceof HostKey.Pinned pinned) {
            command.add("-Dporelo.acceptance.hostkey=" + pinned.line());
        }
        command.addAll(options);
        return command;
    }

    /**
     * Runs the Cucumber suite once.
     *
     * @param beside What ends it when another part of the leg fails.
     * @param repository Where to run Maven.
     * @param address The machine.
     * @param hostKey The host key the machine was made with, which the suite's kit accepts alone.
     * @param credential The key the suite connects with.
     * @param environment Capabilities prepared for this pass alone.
     * @param options What this pass adds to the command line.
     * @throws IOException If the suite fails, or proves nothing.
     */
    private static void suite(
            Beside beside,
            Path repository,
            String address,
            HostKey hostKey,
            Credential credential,
            Map<String, String> environment,
            List<String> options)
            throws IOException {
        final List<String> command = suiteCommand(address, hostKey, options);
        // Both passes include @slow: excluding it left the expensive scenarios untested everywhere.
        final ProcessBuilder maven = suiteRunner(repository, command, environment);
        maven.environment().put("PORELO_ACCEPTANCE_KEY", credential.material());
        if (beside.program(maven) != 0) {
            throw new IOException("the acceptance suite failed");
        }
        proved(repository.resolve("acceptance/suite/target/failsafe-reports"));
    }

    /**
     * Names the accounts a leg runs its features under.
     *
     * <p>The first is the build user, which built and installed this run's Porelo and alone runs
     * what touches the whole machine; the others are prepared as it was, and named so that nobody
     * takes them for somebody's.
     *
     * @param count How many.
     * @return The accounts, the build user first.
     */
    static List<String> accounts(int count) {
        if (count < 1) {
            throw new IllegalArgumentException("a leg needs at least one account, not " + count);
        }
        final List<String> users = new java.util.ArrayList<>(List.of(USER));
        for (int at = 2; at <= count; at++) {
            users.add(EXTRA + at);
        }
        return List.copyOf(users);
    }

    /**
     * Prepares one more account exactly as the build user was prepared, as root.
     *
     * <p>Lingering, so its user manager and daemon survive between connections; subordinate ranges
     * for rootless podman, which {@code useradd} assigns on both operating systems; this run's key;
     * and the build user's install, copied rather than built again. Its images come from the
     * machine's cache, so a fourth account costs a fourth copy of a few layers and nothing from the
     * registry.
     *
     * @param user The account.
     * @return The command.
     */
    static String prepare(String user) {
        final String home = "/home/" + user;
        final String from = "/home/" + USER;
        return "id -u "
                + user
                + " >/dev/null 2>&1 || useradd -m -s /bin/bash "
                + user
                + " && grep -q '^"
                + user
                + ":' /etc/subuid && grep -q '^"
                + user
                + ":' /etc/subgid"
                + " && loginctl enable-linger "
                + user
                + " && install -d -m 0700 -o "
                + user
                + " -g "
                + user
                + " "
                + home
                + "/.ssh"
                + " && install -m 0600 -o "
                + user
                + " -g "
                + user
                + " /root/.ssh/authorized_keys "
                + home
                + "/.ssh/authorized_keys"
                + " && mkdir -p "
                + home
                + "/.local/share/porelo"
                + " && cp -r "
                + from
                + "/.local/bin "
                + home
                + "/.local/"
                + " && cp -r "
                + from
                + "/.local/share/porelo/adapters "
                + from
                + "/.local/share/porelo/providers "
                + from
                + "/.local/share/porelo/egress "
                + home
                + "/.local/share/porelo/"
                + " && chown -R "
                + user
                + ":"
                + user
                + " "
                + home
                + "/.local";
    }

    /**
     * Brings the built binaries back, keeping their paths.
     *
     * <p>One archive over the connection that is already open, rather than six transfers or a
     * second way of presenting the key. Every name is checked on arrival: a publish job that
     * installed five of six binaries and said nothing would be worse than one that failed.
     *
     * @param ssh The connection to the machine.
     * @param into Local directory to extract under.
     * @throws IOException If anything did not come back.
     */
    private static void fetch(Ssh ssh, Path into) throws IOException {
        Files.createDirectories(into);
        final Ssh.Output listed = ssh.run("cat " + REPO + "/" + BINARIES);
        final List<String> binaries =
                listed.out().lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        if (listed.status() != 0 || binaries.isEmpty()) {
            throw new IOException(
                    "the tree names no binaries in " + BINARIES + ": " + listed.all());
        }
        final Ssh.Output made =
                ssh.run(
                        "cd "
                                + REPO
                                + " && tar -czf /tmp/binaries.tar.gz "
                                + String.join(" ", binaries.stream().map(AgentLeg::quote).toList())
                                + " $(cat "
                                + TEST_BINARIES
                                + ")");
        if (made.status() != 0) {
            throw new IOException("could not pack the binaries: " + made.all());
        }
        final Path archive = into.resolve("binaries.tar.gz");
        ssh.download("/tmp/binaries.tar.gz", archive);
        final Process tar =
                new ProcessBuilder("tar", "-xzf", archive.toString(), "-C", into.toString())
                        .inheritIO()
                        .start();
        try {
            if (tar.waitFor() != 0) {
                throw new IOException("could not unpack " + archive);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted unpacking the binaries", ex);
        }
        Files.delete(archive);
        final StringBuilder manifest = new StringBuilder();
        for (final String name : binaries) {
            final Path came = into.resolve(name);
            if (!Files.isRegularFile(came)) {
                throw new IOException(name + " did not come back from the server");
            }
            came.toFile().setExecutable(true, false);
            System.out.println("  " + name + "  " + Files.size(came) / 1024 + " KiB");
            manifest.append(name).append('\n');
        }
        Files.writeString(into.resolve(MANIFEST), manifest.toString());
    }

    /**
     * Puts what an earlier leg sent home where a build of this tree would have left it.
     *
     * @param ssh The connection to the machine.
     * @param built The folder {@link #fetch} filled.
     * @throws IOException If a binary the tree names is missing here or did not arrive.
     */
    private static void send(final Ssh ssh, final Path built) throws IOException {
        final Path archive = Files.createTempFile("porelo-built", ".tar.gz");
        try {
            final Process tar =
                    new ProcessBuilder(
                                    "tar", "-czf", archive.toString(), "-C", built.toString(), ".")
                            .inheritIO()
                            .start();
            if (tar.waitFor() != 0) {
                throw new IOException("could not pack " + built);
            }
            ssh.upload(archive, "/tmp/built.tar.gz");
        } catch (final InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted packing " + built, ex);
        } finally {
            Files.deleteIfExists(archive);
        }
        run(ssh, unpackBuilt());
    }

    /**
     * Unpacks what was built elsewhere and refuses a list with a file missing. The execute bit is
     * set here, since an artifact between two jobs carries none.
     *
     * @return The command.
     */
    static String unpackBuilt() {
        return "cd "
                + REPO
                + " && tar -xzf /tmp/built.tar.gz && rm -f /tmp/built.tar.gz"
                + " && cat "
                + BINARIES
                + " "
                + TEST_BINARIES
                + " | while read -r f; do [ -n \"$f\" ] || continue;"
                + " [ -s \"$f\" ] || { echo \"$f is not among the built binaries\"; exit 1; };"
                + " case \"$f\" in *.cdx.json|*/THIRD-PARTY-NOTICES) ;; *) chmod 0755 \"$f\" ;; esac;"
                + " done";
    }

    /**
     * Fails when the suite produced no results at all.
     *
     * <p>A suite that selects nothing passes, and a page with no acceptance section looks exactly
     * like one where the step was never added. This repository sat in that state for several merges
     * after a module split left the suite out of the reactor, and nothing said so.
     *
     * @param reports Where failsafe writes its XML.
     * @throws IOException If nothing ran.
     */
    static void proved(Path reports) throws IOException {
        int total = 0;
        if (Files.isDirectory(reports)) {
            try (var found = Files.list(reports)) {
                for (final Path report :
                        found.filter(
                                        each ->
                                                each.getFileName().toString().startsWith("TEST-")
                                                        && each.getFileName()
                                                                .toString()
                                                                .endsWith(".xml"))
                                .toList()) {
                    total += tests(report);
                }
            }
        }
        if (total == 0) {
            throw new IOException(
                    "the acceptance suite ran no scenarios - nothing in "
                            + reports
                            + ". Check that the suite is in the reactor and that the tag filter selects"
                            + " something.");
        }
    }

    private static int tests(Path report) throws IOException {
        try {
            final var document =
                    DocumentBuilderFactory.newInstance()
                            .newDocumentBuilder()
                            .parse(report.toFile());
            final String said = document.getDocumentElement().getAttribute("tests");
            return said.isBlank() ? 0 : Integer.parseInt(said);
        } catch (Exception ex) {
            throw new IOException("could not read " + report, ex);
        }
    }

    private static void step(String what) {
        System.out.println("\n-- " + what + " --");
    }

    /**
     * Stops the leg when rootless podman's pause process already exists.
     *
     * <p>Then the namespace is already made, and a podman call under the unit would pass whatever
     * the unit forbids - proving nothing.
     *
     * @param build The connection as the build user.
     * @throws IOException If a pause process runs, or its pid file holds something else.
     */
    private static void refuseAnExistingPauseProcess(Ssh build) throws IOException {
        final String pid =
                build.run("cat \"$XDG_RUNTIME_DIR/libpod/tmp/pause.pid\" 2>/dev/null")
                        .out()
                        .strip();
        if (pid.isEmpty()) {
            return;
        }
        if (!pid.matches("\\d+")) {
            throw new IOException(
                    "the pause pid file holds '" + pid + "', which is not a process id");
        }
        if (build.run("kill -0 " + pid).status() == 0) {
            throw new IOException(
                    "a pause process already exists (pid "
                            + pid
                            + "), so this would prove nothing");
        }
    }

    /**
     * Builds the one podman call that has to make rootless podman's namespace under the unit's
     * properties.
     *
     * @param properties The unit's {@code [Service]} properties, each {@code Name=value}.
     * @return The command, each property quoted whole.
     */
    static String underTheUnit(List<String> properties) {
        final StringBuilder command =
                new StringBuilder("systemd-run --user --wait --pipe --collect --quiet");
        for (final String property : properties) {
            command.append(" -p ").append(AgentLeg.quote(property));
        }
        return command.append(" podman unshare true").toString();
    }

    /**
     * Counts what the machine's image cache answered, from its unit's journal; never fails the leg.
     *
     * <p>Each request it served is a line in its log. Manifests are what a pull asks first and
     * blobs what it fetches, so non-zero counts after the scenarios are pulls answered here; a
     * machine without the cache says so.
     */
    static final String CACHE_SERVED =
            """
            if ! systemctl cat porelo-mirror.service >/dev/null 2>&1; then
                echo "  no image cache on this machine: every pull went to its registry"
            else
                journalctl -u porelo-mirror.service --no-pager -o cat 2>/dev/null \
                    | grep -E '"(GET|HEAD) /v2/[^ ]+/(manifests|blobs)/' > /tmp/porelo-cache-served || true
                echo "  manifests answered by the cache: $(grep -c /manifests/ /tmp/porelo-cache-served)"
                echo "  blobs answered by the cache:     $(grep -c /blobs/ /tmp/porelo-cache-served)"
                grep -oE '/v2/[^ ]+/manifests/' /tmp/porelo-cache-served | sort | uniq -c | sed 's/^/   /'
            fi
            """;

    /**
     * Returns what a report says, or that it could not be read - never a failure of the leg.
     *
     * <p>A report is read after the scenarios have passed; a machine that cannot answer it then is
     * not a reason to call the run red. Measured: the first one ran after the scenarios that
     * restart the machine, on a closed session, and failed both legs with every scenario green.
     *
     * @param report What reads the report.
     * @return Its text, or one line saying why there is none.
     */
    static String reported(final java.util.concurrent.Callable<String> report) {
        try {
            return report.call();
        } catch (final Exception ex) {
            return "  could not be read: " + ex.getMessage() + System.lineSeparator();
        }
    }

    /**
     * Runs a long phase with its output reaching the job's log as it is written.
     *
     * @param ssh The machine.
     * @param command What to run.
     * @param phase What the phase is called when it is quiet.
     * @throws IOException If it cannot be run, or does not exit zero.
     */
    private static void streamed(Ssh ssh, String command, String phase) throws IOException {
        if (Streamed.run(ssh, command, phase) != 0) {
            throw new IOException("the leg failed at: " + command);
        }
    }

    /**
     * Runs one step, and stops the leg where it failed rather than carrying on.
     *
     * @param ssh The connection to run it on.
     * @param command What to run.
     * @throws IOException If it failed.
     */
    private static void run(RemoteSession ssh, String command) throws IOException {
        final Ssh.Output out = ssh.run(command);
        System.out.print(out.all());
        if (out.status() != 0) {
            throw new IOException("the leg failed at: " + command);
        }
    }
}
