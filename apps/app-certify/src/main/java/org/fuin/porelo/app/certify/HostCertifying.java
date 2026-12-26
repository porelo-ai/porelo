package org.fuin.porelo.app.certify;

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.fuin.porelo.app.account.AccountContext;
import org.fuin.porelo.core.project.ContainerName;
import org.jspecify.annotations.Nullable;

/** Certifies the key of a task that runs on a host, with the person's own agent here. */
public final class HostCertifying {

    private HostCertifying() {}

    /** Says why a certificate cannot be asked for on a host as given, or {@code null}. */
    private static @Nullable String refusal(
            final String host, final @Nullable String project, final String task) {
        if (!host.matches(RemoteStart.HOST)) {
            return "--host takes <login>@<host>";
        }
        if (project == null || project.isBlank()) {
            return "--host needs --project: the certificate names the task's project";
        }
        if (!project.matches(RemoteStart.PROJECT)) {
            return "--host needs a project's name, " + RemoteStart.PROJECT;
        }
        if (ContainerName.isPorelo(task)) {
            return "--host needs the task's own name, not its container's";
        }
        final Optional<String> misnamed = ContainerName.refusal(project, task);
        if (misnamed.isPresent()) {
            return misnamed.get();
        }
        return null;
    }

    /**
     * Certifies the task's key.
     *
     * @param context The account.
     * @param host The host, {@code <login>@<host>}.
     * @param project The task's project, or {@code null} when none was named.
     * @param task The task's own name.
     * @param out Where the host's output goes.
     * @param err Where its errors and refusals go.
     * @return The exit code.
     */
    public static int run(
            final AccountContext context,
            final String host,
            final @Nullable String project,
            final String task,
            final PrintWriter out,
            final PrintWriter err) {
        final String refused = refusal(host, project, task);
        if (refused != null) {
            err.println("porelo: " + refused);
            err.flush();
            return 64;
        }
        final @Nullable Path agent = RemoteStart.agent(context);
        if (agent == null) {
            err.println("porelo: --host certifies with your agent, and none is running");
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
        } catch (IOException ex) {
            err.println(
                    "porelo: your organization could not be read; check it with porelo org --json");
            err.flush();
            return 69;
        }
        try (RemoteStart.Connection connection = RemoteStart.connection(context, host, pin)) {
            return new RemoteStart(
                            connection.command(),
                            agent,
                            pin,
                            TaskCertification.validity(context),
                            context.limits())
                    .run(
                            List.of(
                                    "task",
                                    "certify",
                                    "--certify-stdin",
                                    "--project=" + project,
                                    "--",
                                    task),
                            Objects.requireNonNull(project),
                            // The task's own name: the certificate the host asks for names it.
                            task,
                            out,
                            err);
        } catch (IOException ex) {
            err.println("porelo: could not reach " + host + ": " + ex.getMessage());
            err.flush();
            return 69;
        }
    }
}
