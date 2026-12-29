package org.fuin.porelo.legs;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.fuin.porelo.machines.Credential;
import org.fuin.porelo.machines.HostKey;
import org.fuin.porelo.machines.Machines;
import org.fuin.porelo.machines.Ssh;
import org.jspecify.annotations.Nullable;

/**
 * The command line for what only this repository does with a machine: {@code leg}, which builds
 * this tree on a rented machine and runs its acceptance suite there, and {@code deploy}, which
 * installs a handover on a machine somebody keeps. Everything else - the sweep, renting, the pinned
 * JDK - is {@code org.fuin.porelo.machines.Main}.
 */
public final class Main {

    /** Where the Hetzner API token is read from. */
    static final String API_TOKEN = "HETZNER_API";

    /** Where the private key is read from, as material rather than a path. */
    static final String SSH_KEY = "HETZNER_SSH";

    /**
     * How long a leg may take from the moment its machine is there, after which it ends itself. The
     * machine's expiry label rests on it too, so the hourly sweep of everyone's servers does not
     * delete a machine whose suite still runs. The workflow's step is longer by the wait for one.
     */
    static final Duration TIME_LIMIT = Duration.ofMinutes(100);

    private Main() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Runs a command.
     *
     * @param args {@code leg ...} or {@code deploy ...}.
     */
    public static void main(String[] args) {
        try {
            System.exit(
                    run(
                            args,
                            COMPLAIN,
                            () ->
                                    Machines.setup(
                                                    token(System.getenv(API_TOKEN)),
                                                    runId(
                                                            System.getenv("GITHUB_RUN_ID"),
                                                            System.getenv("PORELO_CI_LEG")))
                                            .forJobsOf(TIME_LIMIT)));
        } catch (IOException | IllegalStateException | IllegalArgumentException ex) {
            // The refusals made on purpose; anything else keeps its stack trace.
            COMPLAIN.accept(ex.getMessage());
            System.exit(1);
        }
    }

    static int run(String[] args, Consumer<String> complain, Supplier<Machines> open)
            throws IOException {
        if (args.length > 0 && "leg".equals(args[0])) {
            return leg(args, complain, open);
        }
        if (args.length > 0 && "deploy".equals(args[0])) {
            return deploy(args, complain);
        }
        complain.accept(args.length == 0 ? "no command" : "unknown command '" + args[0] + "'");
        System.err.println(
                """
            Usage: leg      --os <ubuntu|fedora> --repo <dir> [--key <file>] [--keep]
                            [--fetch <dir>] [--acceptance] [--type <t,t...>] [--accounts <n>]
                            [--built <dir>] - installs what an earlier leg's --fetch sent
                            home instead of building; with it
                            [--machines <n>] shares the features over n machines and runs what
                            restarts a machine on one more
                            [--runtime gvisor] - with it the suite runs only the scenarios with
                            a task in an offline project, and each such task under gVisor
                   deploy   --vm <user@host> --key <file> [--repo <dir>] [--skip-build]
                            [--run <n>] [--account] - builds here and installs on a machine
                            somebody keeps, with lingering on and the daemon restarted. --vm
                            and --key default to PORELO_VM and PORELO_VM_KEY. --account installs
                            into that user's own directories only, changing nothing any other
                            account runs.""");
        return 2;
    }

    private static int deploy(String[] args, Consumer<String> complain) throws IOException {
        String vm = System.getenv("PORELO_VM");
        String key = System.getenv("PORELO_VM_KEY");
        String repo = ".";
        String run = System.getenv("PORELO_SNAPSHOT_RUN");
        boolean skipBuild = false;
        Deploy.Scope scope = Deploy.Scope.MACHINE;
        for (int at = 1; at < args.length; at++) {
            switch (args[at]) {
                case "--account" -> scope = Deploy.Scope.ACCOUNT;
                case "--vm" -> vm = value(args, ++at);
                case "--key" -> key = value(args, ++at);
                case "--repo" -> repo = value(args, ++at);
                case "--run" -> run = value(args, ++at);
                case "--skip-build" -> skipBuild = true;
                default -> {
                    complain.accept("unknown option: " + args[at]);
                    return 2;
                }
            }
        }
        if (vm == null || !vm.contains("@") || key == null) {
            complain.accept(
                    "deploy needs --vm <user@host> and --key <file>, or PORELO_VM and PORELO_VM_KEY");
            return 2;
        }
        final Path root = Path.of(repo).toAbsolutePath().normalize();
        final String user = vm.substring(0, vm.indexOf('@'));
        final String host = vm.substring(vm.indexOf('@') + 1);
        // A machine of the operator's own, not one rented for the run: no key was made for it, and
        // accepting the one it shows is the risk written in porelo-buildtools' decisions.
        final HostKey anyKey =
                HostKey.any("deploy to the operator's own machine, the risk accepted in decisions");
        try (Ssh ssh = Ssh.to(host, user, new Credential.InFile(Path.of(key)), anyKey)) {
            final Deploy.Remote remote =
                    new Deploy.Remote() {
                        @Override
                        public Ssh.Output run(String command) throws IOException {
                            return ssh.run(command);
                        }

                        @Override
                        public void upload(Path local, String target) throws IOException {
                            ssh.upload(local, target);
                        }
                    };
            return Deploy.deploy(
                    vm,
                    root,
                    run == null || run.isBlank() ? null : run,
                    skipBuild,
                    scope,
                    remote,
                    number -> build(root, number),
                    System.out);
        }
    }

    /**
     * Builds the packages CI would publish, with the profiles CI uses and a run number of our own.
     *
     * @param root The repository.
     * @param run The run number.
     * @return The build's exit code.
     * @throws IOException If it could not be started.
     */
    private static int build(Path root, String run) throws IOException {
        // -s settings.xml as in CI: the build tooling's snapshots come from there, not from a
        // person's own settings.
        final Process maven =
                new ProcessBuilder(
                                root.resolve("mvnw").toString(),
                                "-B",
                                "-s",
                                "settings.xml",
                                "-Pnative,dist",
                                "verify",
                                "-DskipTests",
                                "-Dporelo.snapshot.run=" + run)
                        .directory(root.toFile())
                        .inheritIO()
                        .start();
        try {
            return maven.waitFor();
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            maven.destroy();
            throw new IOException("interrupted while building", ex);
        }
    }

    /**
     * Runs one test leg against a rented machine.
     *
     * @param args The command line.
     * @param complain Where a refusal is said.
     * @param open Where to rent it.
     * @return An exit code.
     * @throws IOException If the leg fails.
     */
    private static int leg(String[] args, Consumer<String> complain, Supplier<Machines> open)
            throws IOException {
        String os = null;
        String key = null;
        String repo = null;
        String into = null;
        boolean keep = false;
        boolean acceptance = false;
        String types = null;
        int accounts = 1;
        String built = null;
        int parts = 0;
        boolean gvisor = false;
        for (int at = 1; at < args.length; at++) {
            switch (args[at]) {
                case "--os" -> os = value(args, ++at);
                case "--key" -> key = value(args, ++at);
                case "--repo" -> repo = value(args, ++at);
                case "--keep" -> keep = true;
                case "--fetch" -> into = value(args, ++at);
                // Features beside each other, one account each; 1 runs them in order, as always.
                case "--accounts" -> {
                    final String count = value(args, ++at);
                    if (!count.matches("[1-9]\\d?")) {
                        complain.accept("--accounts needs a number from 1 to 99, not " + count);
                        return 2;
                    }
                    accounts = Integer.parseInt(count);
                }
                case "--built" -> built = value(args, ++at);
                case "--machines" -> {
                    final String count = value(args, ++at);
                    if (!count.matches("[1-9]")) {
                        complain.accept("--machines needs a number from 1 to 9, not " + count);
                        return 2;
                    }
                    parts = Integer.parseInt(count);
                }
                case "--acceptance" -> acceptance = true;
                case "--runtime" -> {
                    final String runtime = value(args, ++at);
                    if (!"gvisor".equals(runtime)) {
                        complain.accept("--runtime takes gvisor, not " + runtime);
                        return 2;
                    }
                    gvisor = true;
                }
                // Which types to rent, in the order to try them.
                case "--type" -> types = value(args, ++at);
                default -> {
                    complain.accept("unknown option: " + args[at]);
                    return 2;
                }
            }
        }
        if (os == null || repo == null) {
            complain.accept("leg needs --os and --repo");
            return 2;
        }
        // Several machines would each build the same tree, and only the suite can be shared out.
        if (parts > 0 && (built == null || !acceptance)) {
            complain.accept("--machines needs --built and --acceptance");
            return 2;
        }
        if (built != null && into != null) {
            complain.accept("--fetch sends home what this leg builds, and --built builds nothing");
            return 2;
        }
        System.setOut(PartLines.over(System.out));
        try (Machines machines = open.get()) {
            Leg.run(
                    machines,
                    new Leg.Order(
                            os,
                            providerOverride(types),
                            Credential.of(
                                    System.getenv(SSH_KEY), key == null ? null : Path.of(key)),
                            archiveOf(Path.of(repo)),
                            keep,
                            into == null ? null : Path.of(into),
                            built == null ? null : Path.of(built),
                            acceptance ? Path.of(repo) : null,
                            accounts,
                            parts,
                            gvisor));
        }
        return 0;
    }

    /**
     * Returns the server types {@code --type} names, in its order: comma-separated, blanks dropped;
     * none when it is absent, so the build kind chooses.
     *
     * @param types The option's value, or {@code null}.
     * @return The types, possibly none.
     */
    static List<String> providerOverride(final @Nullable String types) {
        if (types == null) {
            return List.of();
        }
        return Arrays.stream(types.split(","))
                .map(String::strip)
                .filter(each -> !each.isEmpty())
                .toList();
    }

    /**
     * Returns an option's value, which is the next word; refused rather than read as {@code null}.
     *
     * @param args The command line.
     * @param at Where the value should be.
     * @return The value.
     * @throws IllegalArgumentException If there is none.
     */
    static String value(String[] args, int at) {
        if (at >= args.length) {
            throw new IllegalArgumentException("option " + args[at - 1] + " needs a value");
        }
        return args[at];
    }

    /**
     * Returns a tar of what is checked out: {@code git archive} of HEAD, exactly what is here.
     *
     * @param root The repository.
     * @return A temporary tar.
     * @throws IOException If it cannot be made.
     */
    private static Path archiveOf(Path root) throws IOException {
        final Path archive = Files.createTempFile("porelo-tree", ".tar");
        final Process tar =
                new ProcessBuilder("git", "archive", "--format=tar", "HEAD")
                        .directory(root.toFile())
                        .redirectOutput(archive.toFile())
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
        try {
            if (tar.waitFor() != 0) {
                throw new IOException("could not archive the working tree at " + root);
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted archiving the working tree", ex);
        }
        return archive;
    }

    /**
     * A {@code ::error::} line in a workflow, a plain one elsewhere; a test passes its own sink.
     */
    private static final Consumer<String> COMPLAIN =
            message ->
                    System.err.println(
                            System.getenv("GITHUB_ACTIONS") == null
                                    ? "porelo: " + message
                                    : "::error::" + message);

    /**
     * Returns the API token, or refuses when there is none. Taken as a parameter, never read here,
     * so a test can say what happens when it is absent.
     *
     * @param fromEnvironment What the environment holds, or {@code null}.
     * @return The token.
     */
    static String token(String fromEnvironment) {
        if (fromEnvironment == null || fromEnvironment.isBlank()) {
            throw new IllegalStateException(
                    "No API token: set " + API_TOKEN + " in the environment.");
        }
        return fromEnvironment;
    }

    /**
     * Returns what identifies this run: the workflow run in CI, a timestamp locally, with the leg
     * in both, so a machine on the shared account can be told apart and attributed.
     *
     * @param run The workflow run, or {@code null} outside CI.
     * @param leg Which leg of the matrix, or {@code null}.
     * @return The run id.
     */
    static String runId(String run, String leg) {
        final String named = leg == null || leg.isBlank() ? "" : "-" + leg;
        if (run != null && !run.isBlank()) {
            return run + named;
        }
        return "local-" + System.currentTimeMillis() + named;
    }
}
