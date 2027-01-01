package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.certify.AgentCertifier;
import org.fuin.porelo.app.certify.HostCertifying;
import org.fuin.porelo.app.certify.KeyRelease;
import org.fuin.porelo.app.certify.OrganizationHostPin;
import org.fuin.porelo.app.certify.RemoteStart;
import org.fuin.porelo.app.certify.StdinCertifier;
import org.fuin.porelo.app.certify.TaskCertification;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.messaging.TaskCertificateRecords;
import org.fuin.porelo.app.model.GateSupport;
import org.fuin.porelo.app.model.TaskSecrets;
import org.fuin.porelo.app.model.TaskState;
import org.fuin.porelo.app.model.TaskTarget;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.app.taskstate.TaskReservations;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.SigningKey;
import org.fuin.porelo.vault.SshCertificate;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Parameters;
import picocli.CommandLine.Spec;

/**
 * Certifies a task's key anew, before its certificate ends or after.
 *
 * <p>The key stays: only its certificate is new, signed by the person's own agent, here or - with
 * {@code --host} - on their machine, over the same SSH connection a start uses. The task's gate
 * signs with the new one from its next signature on.
 */
@CommandLine.Command(
        name = "certify",
        mixinStandardHelpOptions = true,
        description = "Certifies a task's key anew, for another week or until an end you name.")
public class TaskCertifyCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Parameters(
            index = "0",
            arity = "0..1",
            paramLabel = "TASK",
            description =
                    "The task, by either of its names; with --host by its own name. Not with"
                            + " --stock.")
    private @Nullable String taskOption;

    @Option(
            names = "--stock",
            paramLabel = "PROJECT",
            description =
                    "Certifies task keys ahead for one purpose of this project, started by nobody:"
                            + " with --for, --count and --until, or --end.")
    private @Nullable String stock;

    @Option(
            names = "--for",
            paramLabel = "PURPOSE",
            description = "The stock's purpose: 1 to 200 characters of text, no control character.")
    private @Nullable String purpose;

    @Option(
            names = "--count",
            paramLabel = "N",
            description = "How many keys the stock holds, certified or not.")
    private @Nullable Integer count;

    @Option(
            names = "--until",
            paramLabel = "TIME",
            description =
                    "The end of the new certificates, UTC like 2030-01-01T00:00:00Z, at most"
                            + " task.certificate_days away. For a task, the new certificate keeps"
                            + " the release of the old one; without it, it ends in"
                            + " task.certificate_days. Not for a task with --host.")
    private @Nullable String until;

    @Option(names = "--end", description = "Drops the keys the stock still holds.")
    private boolean end;

    @Option(
            names = "--repository",
            paramLabel = "REPOSITORY",
            description =
                    "A repository the stock's keys may start tasks in, by its key in the project"
                            + " file; repeatable. Needed unless --whole-project or --end is given.")
    private @Nullable List<String> repositories;

    @Option(
            names = "--whole-project",
            description = "Lets the stock's tasks also read every repository of the project.")
    private boolean wholeProject;

    @Option(
            names = "--host",
            paramLabel = "<login>@<host>",
            description = "The host the task runs on; certified here by your own agent.")
    private @Nullable String host;

    @Option(
            names = {"-p", "--project"},
            paramLabel = "PROJECT",
            description =
                    "The task's project, which the certificate names; needed with --host. Here it"
                            + " picks the task of that project.")
    private @Nullable String projectOption;

    @Option(names = "--certify-stdin", hidden = true, description = "Asks over standard output.")
    private boolean certifyStdin;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    @Override
    public Integer call() {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();
        if (stock != null) {
            return keyStock(java.util.Objects.requireNonNull(stock), out, err);
        }
        final @Nullable String named = taskOption;
        if (named == null) {
            err.println("porelo: name a task, or a project's stock with --stock");
            err.flush();
            return 64;
        }
        if (purpose != null || count != null || end || repositories != null || wholeProject) {
            err.println(
                    "porelo: --for, --count, --end, --repository and --whole-project go with"
                            + " --stock");
            err.flush();
            return 64;
        }
        return certifyTask(named, out, err);
    }

    /** Says why a task cannot be certified until the end given, or {@code null}. */
    private @Nullable String untilRefusal(final Instant now) {
        if (until == null) {
            return null;
        }
        if (host != null || certifyStdin) {
            return "--until does not go with --host for a task";
        }
        try {
            KeyStock.checkUntil(KeyStock.until(until), now, TaskCertification.validity(context));
            return null;
        } catch (KeyStock.BadParameter ex) {
            return "--" + ex.getMessage();
        }
    }

    private Integer certifyTask(String task, PrintWriter out, PrintWriter err) {
        final Instant now = Instant.now();
        final @Nullable String refusedEnd = untilRefusal(now);
        if (refusedEnd != null) {
            err.println("porelo: " + refusedEnd);
            err.flush();
            return 64;
        }
        if (host != null) {
            return HostCertifying.run(context, host, projectOption, task, out, err);
        }
        // Named, the project picks its own task: a task of the same name in another project is
        // never the one certified.
        final TaskIdentities.Result identified =
                new TaskIdentities(context)
                        .lookup(
                                projectOption == null ? TaskTarget.spelled(context, task) : task,
                                projectOption);
        final TaskIdentity identity =
                identified instanceof TaskIdentities.Found found ? found.identity() : null;
        final String container = identity == null ? task : identity.container();
        final String projectName = identity == null ? null : identity.project();
        if (projectOption != null && !projectOption.equals(projectName)) {
            err.println(
                    "porelo: "
                            + task
                            + " is no task of project "
                            + (projectOption.matches(RemoteStart.PROJECT) ? projectOption : "given")
                            + " here");
            err.flush();
            return 66;
        }
        final TaskSecrets secrets = new TaskSecrets(context);
        final Optional<TaskSecrets.Signing> held =
                identity == null ? Optional.empty() : secrets.signing(identity);
        if (projectName == null || held.isEmpty()) {
            // The task found, as every task command names it, by whichever name it was given.
            err.println(
                    "porelo: "
                            + container
                            + " has no key of its own here to certify; it was started uncertified,"
                            + " or the vault is locked");
            err.flush();
            return 66;
        }
        final @Nullable KeyRelease release;
        try {
            release =
                    until == null
                            ? null
                            : KeyRelease.of(SshCertificate.read(held.get().certificate()))
                                    .orElse(null);
        } catch (CardException | IllegalArgumentException ex) {
            err.println(
                    "porelo: what "
                            + container
                            + "'s key was released for does not read, so it is not certified anew: "
                            + ex.getMessage());
            err.flush();
            return 65;
        }
        final Project project = GateSupport.byName(context, projectName);
        final TaskIdentity owner =
                java.util.Objects.requireNonNull(
                        identity, "a task's key requires a verified identity");
        final String name = owner.task();
        final ProjectCertifiers.Answer certifying =
                ProjectCertifiers.of(context).certifying(project.name());
        final List<String> certifiers =
                TaskCertifying.renewing(projectName, held.get().certificate(), certifying);
        if (certifiers.isEmpty()) {
            err.println(
                    "porelo: "
                            + switch (certifying) {
                                case ProjectCertifiers.Answer.Listed listed ->
                                        "no key of project "
                                                + projectName
                                                + "'s access file may certify "
                                                + name;
                                case ProjectCertifiers.Answer.Own own ->
                                        name
                                                + " was certified by another key than your card's,"
                                                + " and its gate trusts that one alone: start the"
                                                + " task anew";
                                case ProjectCertifiers.Answer.Nobody nobody ->
                                        "nobody may certify " + name + ": " + nobody.why();
                            });
            err.flush();
            return 65;
        }
        final TaskCertification.Certifier certifier;
        if (certifyStdin) {
            certifier =
                    new StdinCertifier(
                            new java.io.BufferedReader(
                                    new java.io.InputStreamReader(
                                            System.in, java.nio.charset.StandardCharsets.UTF_8)),
                            out,
                            certifiers);
        } else {
            final @Nullable Path agent = RemoteStart.agent(context);
            final String key =
                    agent == null ? null : AgentCertifier.held(agent, certifiers, context.limits());
            if (key == null) {
                err.println(
                        "porelo: your agent holds no key that may certify "
                                + name
                                + " (ssh-add it)");
                err.flush();
                return 65;
            }
            certifier =
                    new AgentCertifier(
                            key,
                            java.util.Objects.requireNonNull(agent),
                            context.limits(),
                            release);
        }
        final String login = System.getProperty("user.name", "");
        try {
            final TaskCertification.Issued issued =
                    TaskCertification.certify(
                            projectName,
                            name,
                            login,
                            new SigningKey(
                                    Base64.getDecoder().decode(held.get().seed()),
                                    "porelo task " + name),
                            certifier,
                            certifiers,
                            until == null
                                    ? TaskCertification.validity(context)
                                    : Duration.between(now, KeyStock.until(until)),
                            until == null
                                    ? Clock.systemUTC()
                                    : Clock.fixed(now, java.time.ZoneOffset.UTC));
            final TaskState state = new TaskState(context);
            // Before one of the usual time is stored, so that one is never said to be meant to end.
            try {
                new TaskReservations(context)
                        .locked(
                                () -> {
                                    if (!new TaskIdentities(context).matches(owner))
                                        throw new java.io.IOException(
                                                "the task's identity changed");
                                    if (until == null) {
                                        state.notMeantToEnd(owner.container());
                                    }
                                    return Boolean.TRUE;
                                });
            } catch (java.io.IOException ex) {
                err.println("porelo: nothing was changed: " + ex.getMessage());
                err.flush();
                return 70;
            }
            final String unkept =
                    secrets.keepSigning(
                            owner,
                            new TaskSecrets.Signing(
                                    held.get().seed(), issued.certificate().line()));
            if (!unkept.isEmpty()) {
                err.println("porelo: " + unkept);
                err.flush();
                return 70;
            }
            // Before the record, which may fail, so no list goes on naming the end before.
            try {
                new TaskReservations(context)
                        .locked(
                                () -> {
                                    if (!new TaskIdentities(context).matches(owner))
                                        throw new java.io.IOException(
                                                "the task's identity changed");
                                    // Kept for an end the person named, never for the usual
                                    // one; read only now, so a failure before loses nothing.
                                    final boolean meantToEnd =
                                            until != null && state.meantToEnd(owner.container());
                                    state.certified(
                                            owner.container(), issued.certificate().validBefore());
                                    if (meantToEnd) {
                                        state.meantToEnd(
                                                owner.container(),
                                                issued.certificate().validBefore());
                                    }
                                    return Boolean.TRUE;
                                });
            } catch (java.io.IOException ex) {
                err.println("porelo: a list will not say the new end: " + ex.getMessage());
                err.flush();
            }
            new TaskCertificateRecords(context).keep(name, login, issued.certificate());
            out.println(
                    "certified "
                            + name
                            + " until "
                            + issued.certificate().validBefore()
                            + ", by "
                            + issued.certificate().signer().split(" ")[0]
                            + " "
                            + org.fuin.porelo.vault.PersonCard.fingerprint(
                                    issued.certificate().signer()));
            out.flush();
            return 0;
        } catch (TaskCertification.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 65;
        } catch (java.io.IOException ex) {
            err.println("porelo: the certificate is kept, but not its record: " + ex.getMessage());
            err.flush();
            return 0;
        }
    }

    /** Says why the options of a stock cannot be run as given, or {@code null}. */
    private @Nullable String stockRefusal(String project) {
        if (!project.matches(RemoteStart.PROJECT)) {
            return "--stock needs a project's name, " + RemoteStart.PROJECT;
        }
        if (taskOption != null) {
            return "--stock takes no task";
        }
        if (projectOption != null) {
            return "--stock names its project itself and takes no --project";
        }
        if (purpose == null) {
            return "--stock needs --for: the purpose of the keys";
        }
        final @Nullable String refused = KeyStock.purposeRefusal(purpose);
        if (refused != null) {
            return "the purpose " + refused;
        }
        if (end) {
            return count != null || until != null || repositories != null || wholeProject
                    ? "--end drops what is left and takes neither --count, --until, --repository"
                            + " nor --whole-project"
                    : null;
        }
        if ((repositories == null || repositories.isEmpty()) && !wholeProject) {
            return "--stock needs --repository, a repository its tasks may start in, or"
                    + " --whole-project";
        }
        if (count == null || count < 1 || count > KeyStock.COUNT_MOST) {
            return "--stock needs --count, a number from 1 to " + KeyStock.COUNT_MOST;
        }
        if (until == null) {
            return "--stock needs --until, the end of the certificates";
        }
        try {
            KeyStock.until(until);
        } catch (KeyStock.BadParameter ex) {
            return "--until takes a time like 2030-01-01T00:00:00Z";
        }
        return null;
    }

    private Integer keyStock(String project, PrintWriter out, PrintWriter err) {
        final @Nullable String refused = stockRefusal(project);
        if (refused != null) {
            err.println("porelo: " + refused);
            err.flush();
            return 64;
        }
        final String purposeText = java.util.Objects.requireNonNull(purpose);
        // Built here from what was typed, on the person's own computer with --host too: a host
        // gets the options only to count.
        final @Nullable KeyRelease release;
        try {
            release =
                    end
                            ? null
                            : new KeyRelease(
                                    purposeText,
                                    "",
                                    repositories == null ? List.of() : repositories,
                                    wholeProject);
        } catch (IllegalArgumentException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 64;
        }
        if (host != null) {
            return stockOnHost(host, project, purposeText, release, out, err);
        }
        final KeyStock keys = KeyStock.of(context);
        try {
            if (end || release == null) {
                keys.end(project, purposeText);
                out.println("ended the stock of " + project + " for that purpose");
                out.flush();
                return 0;
            }
            final @Nullable String unknown = unknownRepository(project, release);
            if (unknown != null) {
                err.println("porelo: " + unknown);
                err.flush();
                return 64;
            }
            final List<String> certifiers = keys.certifiersOf(project);
            if (certifiers.isEmpty()) {
                // Asked again only for the words: the keys above decided.
                err.println(
                        "porelo: "
                                + (ProjectCertifiers.of(context).certifying(project)
                                                instanceof ProjectCertifiers.Answer.Nobody nobody
                                        ? "nobody may certify the tasks of "
                                                + project
                                                + ": "
                                                + nobody.why()
                                        : "no key of project "
                                                + project
                                                + "'s access file may certify its tasks"));
                err.flush();
                return 65;
            }
            final TaskCertification.Certifier certifier;
            if (certifyStdin) {
                certifier =
                        new StdinCertifier(
                                new java.io.BufferedReader(
                                        new java.io.InputStreamReader(
                                                System.in,
                                                java.nio.charset.StandardCharsets.UTF_8)),
                                out,
                                certifiers);
            } else {
                final @Nullable Path agent = RemoteStart.agent(context);
                final String key =
                        agent == null
                                ? null
                                : AgentCertifier.held(agent, certifiers, context.limits());
                if (key == null) {
                    err.println(
                            "porelo: your agent holds no key that may certify a task of "
                                    + project
                                    + " (ssh-add it)");
                    err.flush();
                    return 65;
                }
                certifier =
                        new AgentCertifier(
                                key,
                                java.util.Objects.requireNonNull(agent),
                                context.limits(),
                                release);
            }
            final Instant ending = KeyStock.until(java.util.Objects.requireNonNull(until));
            keys.fill(
                    project,
                    purposeText,
                    release,
                    java.util.Objects.requireNonNull(count),
                    ending,
                    certifier,
                    signed -> {
                        // Asked over a host's connection, the person's own computer says it.
                        if (!certifyStdin) {
                            out.println(release.signingSentence(signed, ending));
                            out.flush();
                        }
                    });
            final List<KeyStock.Left> left = keys.left(project, purposeText);
            out.println(left.size() + " certified key" + (left.size() == 1 ? "" : "s") + " left");
            for (final KeyStock.Left each : left) {
                out.println(each.name() + " until " + each.until());
            }
            out.flush();
            return 0;
        } catch (KeyStock.NoSuchProject ex) {
            err.println("porelo: there is no project " + project + " here");
            err.flush();
            return 66;
        } catch (KeyStock.VaultLocked ex) {
            err.println("porelo: the vault is shut; run 'porelo vault unlock' first");
            err.flush();
            return 66;
        } catch (KeyStock.BadParameter ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 64;
        } catch (KeyStock.CertificateRefused | TaskCertification.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 65;
        }
    }

    /**
     * Says which repository of a release the project does not have, by its key in the project file,
     * or {@code null} when it has them all.
     *
     * @throws KeyStock.NoSuchProject If this machine has no such project.
     */
    private @Nullable String unknownRepository(final String project, final KeyRelease release) {
        final Project known;
        try {
            known = GateSupport.byName(context, project);
        } catch (RuntimeException ex) {
            throw new KeyStock.NoSuchProject(project);
        }
        for (final String each : release.repositories()) {
            if (known.repository(each) == null) {
                return "project "
                        + project
                        + " has no repository "
                        + each
                        + "; it has "
                        + String.join(", ", known.repositoryNames());
            }
        }
        return null;
    }

    private Integer stockOnHost(
            String host,
            String project,
            String purposeText,
            @Nullable KeyRelease release,
            PrintWriter out,
            PrintWriter err) {
        if (!host.matches(RemoteStart.HOST)) {
            err.println("porelo: --host takes <login>@<host>");
            err.flush();
            return 64;
        }
        final @Nullable Path agent = RemoteStart.agent(context);
        if (agent == null && !end) {
            err.println("porelo: --host certifies with your agent, and none is running");
            err.flush();
            return 64;
        }
        if (TaskCertification.NO_PROJECT.equals(project)) {
            err.println("porelo: a stock needs a project that names the keys that may certify it");
            err.flush();
            return 64;
        }
        final OrganizationHostPin.@Nullable Pin pin;
        try {
            pin = OrganizationHostPin.choose(host, OrganizationHostPin.ORGANIZATION.read(context));
        } catch (OrganizationHostPin.Refused ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return ex.code();
        } catch (java.io.IOException ex) {
            err.println(
                    "porelo: your organization could not be read; check it with porelo org --json");
            err.flush();
            return 69;
        }
        final List<String> arguments = new java.util.ArrayList<>();
        arguments.addAll(List.of("task", "certify", "--stock=" + project, "--for=" + purposeText));
        if (end) {
            arguments.add("--end");
        } else {
            arguments.addAll(List.of("--certify-stdin", "--count=" + count, "--until=" + until));
            // For the host to count by: what is signed is built here.
            if (repositories != null) {
                repositories.forEach(each -> arguments.add("--repository=" + each));
            }
            if (wholeProject) {
                arguments.add("--whole-project");
            }
        }
        try (RemoteStart.Connection connection = RemoteStart.connection(context, host, pin)) {
            return new RemoteStart(
                            connection.command(),
                            agent == null ? Path.of("/nonexistent") : agent,
                            pin,
                            TaskCertification.validity(context),
                            context.limits())
                    .runStock(
                            arguments,
                            project,
                            release,
                            end ? 0 : java.util.Objects.requireNonNull(count),
                            end
                                    ? Instant.now()
                                    : KeyStock.until(java.util.Objects.requireNonNull(until)),
                            out,
                            err);
        } catch (java.io.IOException ex) {
            err.println("porelo: could not reach " + host + ": " + ex.getMessage());
            err.flush();
            return 69;
        }
    }
}
