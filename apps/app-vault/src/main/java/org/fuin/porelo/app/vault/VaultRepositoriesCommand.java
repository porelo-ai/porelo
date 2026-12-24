package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.app.base.PoreloFactory;
import org.fuin.porelo.app.base.Teardown;
import org.fuin.porelo.app.model.NeedCredentials;
import org.fuin.porelo.app.model.PackagesNeed;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.fuin.porelo.supervisor.RepositoryProxy;
import org.fuin.porelo.vault.VaultException;
import org.jspecify.annotations.Nullable;
import picocli.CommandLine.Command;
import picocli.CommandLine.Model.CommandSpec;
import picocli.CommandLine.Option;
import picocli.CommandLine.Spec;

/**
 * Serves one task's repository broker: the package repositories a credential reads, read with GET
 * and HEAD under each one's prefix, the credential added on the host.
 *
 * <p>Each repository is given with the id of the credential that reads it, which the start found by
 * the repository's address and path. The record is read from the credentials file and must answer
 * the repository's need, so a credential is never sent beyond the address and path it was recorded
 * for; its secret is read by that id from where the record says it lies. The credentials are read
 * once, as the broker starts, and held by this process alone; none is on its command line, in its
 * output or in its log, which names each request by its method, its path and the status.
 */
@Command(
        name = "repositories",
        mixinStandardHelpOptions = true,
        description = "Serves the package repository broker for one task on a unix socket.")
public class VaultRepositoriesCommand implements Callable<Integer>, PoreloFactory.ContextAware {

    @Option(
            names = "--socket",
            paramLabel = "<file>",
            required = true,
            description = "Unix socket to bind, in an owner-only directory.")
    private Path socket;

    @Option(
            names = "--repository",
            paramLabel = "<name>=<credential id>|<prefix>",
            required = true,
            description =
                    "A repository the task reads: its name, the id of the credential that reads it"
                            + " - the one recorded at the prefix's address and path - and the https"
                            + " prefix every request goes under. Repeatable.")
    private Map<String, String> repositories = new java.util.LinkedHashMap<>();

    @Option(
            names = "--pid-file",
            paramLabel = "<file>",
            required = true,
            description = "Where to write this process's id, so it is reaped with the task.")
    private Path pidFile;

    @Option(
            names = "--seconds",
            paramLabel = "<n>",
            hidden = true,
            description = "Serve this long and return; for tests.")
    private long seconds;

    @Spec private CommandSpec spec;

    private PoreloContext context = PoreloContext.UNSET;

    @Override
    public void setContext(PoreloContext context) {
        this.context = context;
    }

    /**
     * How a credential goes on a request, or why it cannot.
     *
     * @param header The header it goes in, or {@code null} when refused.
     * @param value The header's value.
     * @param secrets What an answer must never carry.
     * @param refusal Why it cannot, or {@code null}.
     */
    record Presented(
            @Nullable String header, String value, List<String> secrets, @Nullable String refusal) {

        static Presented refused(String why) {
            return new Presented(null, "", List.of(), why);
        }

        @Override
        public String toString() {
            // Never the value.
            return refusal != null ? "Presented[refused]" : "Presented[" + header + "]";
        }
    }

    /**
     * Reads how a credential goes on a request to a repository.
     *
     * <p>{@code basic}: the record's login and the secret, the password alone, sent Base64-encoded
     * behind {@code Basic}. {@code bearer}: sent behind {@code Bearer}. {@code header}: sent as it
     * is, in the header the record's parameter {@code header} names, such as {@code
     * X-JFrog-Art-Api}. Each in the forms an answer must not carry: as stored, Base64-encoded, and
     * a basic's password alone, which is therefore at least {@link PackagesNeed#PASSWORD_LENGTH}
     * characters long.
     *
     * @param record The credential's record.
     * @param value Its secret.
     * @return How, or why not.
     */
    static Presented presented(
            final org.fuin.porelo.core.credential.Credential record, final String value) {
        final String unfit = PackagesNeed.unfit(record);
        if (unfit != null) {
            return Presented.refused(unfit);
        }
        final String unfitSecret = PackagesNeed.unfitSecret(record, value);
        if (unfitSecret != null) {
            return Presented.refused(unfitSecret);
        }
        return switch (record.kind()) {
            case "basic" -> {
                final String login = record.login();
                final String pair = login + ":" + value;
                final String encoded =
                        Base64.getEncoder().encodeToString(pair.getBytes(StandardCharsets.UTF_8));
                yield new Presented(
                        "Authorization", "Basic " + encoded, List.of(pair, encoded, value), null);
            }
            case "bearer" ->
                    new Presented(
                            "Authorization",
                            "Bearer " + value,
                            List.of(value, encoded(value)),
                            null);
            case "header" -> {
                final String header = record.parameters().get("header");
                yield new Presented(
                        java.util.Objects.requireNonNull(header),
                        value,
                        List.of(value, encoded(value)),
                        null);
            }
            default -> Presented.refused("is no repository credential");
        };
    }

    private static String encoded(final String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public Integer call() throws Exception {
        final PrintWriter out = spec.commandLine().getOut();
        final PrintWriter err = spec.commandLine().getErr();

        // Before the first credential is read: a core dump of this process is a copy of each.
        org.fuin.porelo.core.hardening.ProcessHardening.disableDumping();
        final List<RepositoryProxy.Repository> served = new ArrayList<>();
        try {
            final NeedCredentials needs = new NeedCredentials(context);
            for (final Map.Entry<String, String> each : repositories.entrySet()) {
                final String name = each.getKey();
                final int bar = each.getValue().indexOf('|');
                if (bar <= 0) {
                    err.println("porelo: --repository " + name + " names no credential and prefix");
                    err.flush();
                    return 2;
                }
                final String id = each.getValue().substring(0, bar);
                final String prefix = each.getValue().substring(bar + 1);
                if (!name.matches(org.fuin.porelo.core.project.ToolRepository.NAME_PATTERN)
                        || !id.matches(
                                org.fuin.porelo.core.project.ToolRepository.CREDENTIAL_PATTERN)
                        || !org.fuin.porelo.core.project.ToolRepository.isPrefix(prefix)) {
                    err.println(
                            "porelo: --repository "
                                    + name
                                    + " is no repository name with a credential id and an https"
                                    + " prefix");
                    err.flush();
                    return 2;
                }
                final org.fuin.porelo.core.credential.Credential record;
                try {
                    record = PackagesNeed.named(needs, id, prefix);
                } catch (CredentialRefusal ex) {
                    err.println(
                            "porelo: the credential '"
                                    + id
                                    + "' does not read the repository "
                                    + name
                                    + ": "
                                    + ex.getMessage());
                    err.flush();
                    return 2;
                }
                final String secret = needs.value(record, null);
                if (secret == null) {
                    err.println(
                            "porelo: the secret of the credential '"
                                    + id
                                    + "' for the repository "
                                    + name
                                    + " cannot be read: the vault is shut or holds none that fits"
                                    + " the record");
                    err.flush();
                    return 2;
                }
                final Presented how = presented(record, secret);
                if (how.refusal() != null || how.header() == null) {
                    err.println(
                            "porelo: the credential '"
                                    + id
                                    + "' for the repository "
                                    + name
                                    + " "
                                    + how.refusal());
                    err.flush();
                    return 2;
                }
                served.add(
                        new RepositoryProxy.Repository(
                                name, prefix, how.header(), how.value(), how.secrets()));
            }
        } catch (CredentialException | VaultException ex) {
            err.println("porelo: " + ex.getMessage());
            err.flush();
            return 70;
        }
        // What opening the vault used is garbage now; collected once, before the broker serves.
        System.gc();
        try (RepositoryProxy proxy =
                        new RepositoryProxy(
                                socket,
                                served,
                                line -> {
                                    out.println("request   " + line);
                                    out.flush();
                                },
                                org.fuin.porelo.core.net.TrustedCertificates.file(
                                        context.paths().xdg()),
                                context.limits(),
                                org.fuin.porelo.core.process.ServedTask.observer());
                // Closed by a signal too: a socket left behind reads as a live broker.
                Teardown closing =
                        Teardown.arm(
                                org.fuin.porelo.core.process.ServedTask.ending(proxy::close))) {
            org.fuin.porelo.wire.HelperPid.record(pidFile);
            out.println("socket    " + socket);
            served.forEach(
                    repository ->
                            out.println(
                                    "repository "
                                            + repository.name()
                                            + " -> "
                                            + repository.prefix()));
            out.flush();
            final Thread serving = Thread.ofPlatform().start(proxy);
            if (seconds > 0) {
                serving.join(java.time.Duration.ofSeconds(seconds));
            } else {
                serving.join();
            }
        }
        return 0;
    }
}
