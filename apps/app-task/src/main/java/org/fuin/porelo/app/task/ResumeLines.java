package org.fuin.porelo.app.task;

import java.io.PrintWriter;
import org.fuin.porelo.app.cli.Suggests;

/**
 * The words that say what resuming a task did: one place for them, so a command and a start that
 * brings a task back say the same.
 */
final class ResumeLines {

    private ResumeLines() {}

    /**
     * Renders what resuming a task did.
     *
     * @param result What TaskControl decided.
     * @param container Container name.
     * @param out Where the outcome is written.
     * @param err Where a refusal is written.
     * @param suggests Command to offer names from when the name was wrong, or {@code null}.
     * @return Exit code.
     */
    static int render(
            TaskControl.Resumed result,
            String container,
            PrintWriter out,
            PrintWriter err,
            @org.jspecify.annotations.Nullable Suggests suggests) {

        switch (result.outcome()) {
            case NOT_A_TASK -> {
                err.println("porelo: '" + container + "' is not a task Porelo created");
                if (suggests != null) {
                    Suggests.offer(err, suggests);
                }
                err.flush();
                return 64;
            }
            case NO_CONTAINER -> {
                err.println("porelo: there is no container " + container + " to resume");
                if (suggests != null) {
                    Suggests.offer(err, suggests);
                }
                err.flush();
                return 69;
            }
            case RUNTIME_UNREACHABLE -> {
                err.println(
                        "porelo: the runtime could not be asked about "
                                + container
                                + ": "
                                + String.join("; ", result.problems()));
                err.flush();
                return 69;
            }
            case RESTART_UNSUPPORTED -> {
                err.println(
                        "porelo: "
                                + container
                                + " cannot be started again: this machine's container runtime"
                                + " cannot start a stopped container again; the task is as it was");
                err.flush();
                return 69;
            }
            case GUARANTEE_MISSING, LOAN_REFUSED -> {
                err.println(
                        "porelo: "
                                + container
                                + " cannot be started again: "
                                + String.join("; ", result.problems())
                                + "; the task is as it was");
                err.flush();
                return 69;
            }
            case HOST_DIRECTORY_REFUSED -> {
                err.println(
                        "porelo: "
                                + container
                                + " cannot be started again: "
                                + String.join("; ", result.problems())
                                + "; it is stopped, and its workspace and records are kept");
                err.flush();
                return 64;
            }
            case ALREADY_RUNNING -> {
                out.println("running   " + container + " is already up; nothing to resume");
                if (result.state() != null) {
                    out.println("logs      " + result.state());
                }
                out.flush();
                return 0;
            }
            case PREDATES_RESTART -> {
                err.println(
                        "porelo: "
                                + container
                                + " was started before this machine restarted,"
                                + " so it cannot be started again.");
                err.println(
                        "       Its sockets were under $XDG_RUNTIME_DIR, which the system"
                                + " clears on restart, and the");
                err.println(
                        "       container is bound to one of them. The workspace is still"
                                + " inside it:");
                err.println();
                err.println("         podman cp " + container + ":/workspace ./recovered");
                err.println();
                err.println(
                        "       Then discard it with 'porelo task remove "
                                + container
                                + " --force'.");
                err.flush();
                return 69;
            }
            case NO_HELPERS_RECORDED -> {
                out.println("helpers   none recorded, so none were started");
                out.println();
                out.println("This task was started by a Porelo that did not record its helpers,");
                out.println("or recorded them in a format this version no longer reads.");
                out.println("started   " + container + ", with its workspace and nothing else");
                out.flush();
                return 0;
            }
            case NEEDS_VAULT -> {
                if (!result.problems().isEmpty()) {
                    result.problems().forEach(line -> err.println("porelo: " + line));
                    err.println(
                            "       It is put back from the vault, which is locked. Unlock it with");
                    err.println("       'porelo vault unlock', then start the task again.");
                    err.flush();
                    return 69;
                }
                err.println(
                        "porelo: the machine restarted since "
                                + container
                                + " last ran, and bringing it back");
                err.println("       needs its two tokens from the vault, which is locked.");
                err.println(
                        "       Unlock it with 'porelo vault unlock', then start the task again.");
                err.flush();
                return 69;
            }
            case TOKENS_NOT_KEPT -> {
                if (result.problems().isEmpty()) {
                    err.println(
                            "porelo: the machine restarted since "
                                    + container
                                    + " last ran, and its tokens were not");
                } else {
                    result.problems().forEach(line -> err.println("porelo: " + line));
                    err.println("       and " + container + "'s tokens were not");
                }
                err.println(
                        "       kept - the vault was locked or absent when it started - so it cannot come back");
                err.println("       whole. The workspace is still inside it:");
                err.println();
                err.println("         podman cp " + container + ":/workspace ./recovered");
                err.println();
                err.println(
                        "       Then discard it with 'porelo task remove "
                                + container
                                + " --force'.");
                err.flush();
                return 69;
            }
            case HELPERS_INCOMPLETE -> {
                // Taken back whole: a task left up without its gate or its broker answered the next
                // resume that it was running, and nothing ever started what was missing.
                for (final String problem : result.problems()) {
                    err.println("porelo: " + problem);
                }
                err.println(
                        "porelo: "
                                + container
                                + " was not resumed: "
                                + result.started()
                                + " of "
                                + result.recorded()
                                + " helpers came up, so it was stopped again with nothing of it"
                                + " left running");
                if (result.state() != null) {
                    err.println("       logs in " + result.state());
                }
                err.flush();
                return 70;
            }
            case MEMORY_SHORT,
                    FILTER_BEING_TAKEN_OUT,
                    FORGE_BEING_TAKEN_OUT,
                    GVISOR_BEING_TAKEN_OUT,
                    LAST_RUN_NOT_KEPT,
                    LAST_RUN_JUST_ENDED,
                    FEATURES_UNCHECKED -> {
                for (final String problem : result.problems()) {
                    err.println("porelo: " + problem);
                }
                err.println("porelo: " + container + " was not resumed; it is as it was");
                err.flush();
                return java.util.Objects.requireNonNull(
                                TaskBringBack.resumeRefusal(result.outcome()))
                        .exitCode();
            }
            case NOT_TAKEN_BACK -> {
                // Not "nothing left running": a rollback whose stop podman refused said so while
                // the container ran.
                for (final String problem : result.problems()) {
                    err.println("porelo: " + problem);
                }
                err.println(
                        "porelo: "
                                + container
                                + " was not resumed: "
                                + result.started()
                                + " of "
                                + result.recorded()
                                + " helpers came up, and what was said above may still run;"
                                + " stop it with 'porelo task stop "
                                + container
                                + "'");
                if (result.state() != null) {
                    err.println("       logs in " + result.state());
                }
                err.flush();
                return 70;
            }
            case BLOCK_UNREADABLE_KEPT -> {
                for (final String problem : result.problems()) {
                    err.println("porelo: " + problem);
                }
                err.println(
                        "porelo: "
                                + container
                                + " keeps running with its helpers; no new session was started"
                                + " in it");
                err.flush();
                return StartRefusal.NETWORK_BLOCK_UNREADABLE.exitCode();
            }
            case BLOCK_OPEN, BLOCK_UNREADABLE -> {
                for (final String problem : result.problems()) {
                    err.println("porelo: " + problem);
                }
                err.println(
                        "porelo: "
                                + container
                                + " was stopped with its helpers and no session was started in it;"
                                + " its workspace and records are kept");
                if (result.state() != null) {
                    err.println("       logs in " + result.state());
                }
                err.flush();
                return StartRefusal.NETWORK_BLOCK_OPEN.exitCode();
            }
            case EGRESS_RULES_DIFFER -> {
                for (final String problem : result.problems()) {
                    err.println("porelo: " + problem);
                }
                err.println(
                        "porelo: "
                                + container
                                + " was stopped with its helpers and no session was started in it;"
                                + " its workspace and records are kept");
                err.flush();
                return StartRefusal.EGRESS_RULES_DIFFER.exitCode();
            }
            default -> {
                // Resumed.
            }
        }

        if (result.imageDrift() != null) {
            out.println(
                    "image     "
                            + result.imageDrift()
                            + " has been rebuilt since this task"
                            + " started;");
            out.println("          the task keeps the one it has. Start a new task to use");
            out.println("          the new image.");
        }
        if (result.restored()) {
            // Said, because it is the one case where more came back than the container.
            out.println(
                    "restored  what the machine's restart took: its records, its egress and its tokens");
        }
        out.println("started   " + container);
        out.println("helpers   " + result.started() + " of " + result.recorded() + " started");
        out.println("workspace kept, with everything the agent had done in it");
        if (!result.refreshed().isEmpty()) {
            // What the source gained while the task was down, said as 'task refresh' says it.
            out.println("source    " + result.refreshed());
        }
        if (result.state() != null) {
            out.println("logs      " + result.state());
        }
        // Resume brings the task back up; it does not put anybody inside it, and a person who was
        // told to "go back in" and got their own prompt back reasonably reads that as broken.
        // Saying the next command is cheaper than making this command block.
        out.println("attach    porelo task attach " + container);
        for (final String problem : result.problems()) {
            err.println("porelo: " + problem);
        }
        out.flush();
        err.flush();
        return result.outcome() == TaskControl.Outcome.RESUMED ? 0 : 70;
    }
}
