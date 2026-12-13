package org.fuin.porelo.daemon;

import static org.fuin.porelo.daemon.PoreloDaemon.INTERFACE;

import java.util.Map;
import org.fuin.porelo.app.task.ChildStartRefusal;
import org.fuin.porelo.app.task.TaskCallRefusal;
import org.fuin.porelo.wire.varlink.VarlinkException;
import org.jspecify.annotations.Nullable;

/**
 * The errors a task's socket answers a start and a call naming a task with, each spelled in one
 * place from what the task's area refused.
 */
final class TaskRefusals {

    private TaskRefusals() {}

    /**
     * Returns the contract's error for a child's start that was refused.
     *
     * @param refusal Why.
     * @return The error, with the fields the contract names.
     */
    static VarlinkException of(final ChildStartRefusal refusal) {
        return switch (refusal) {
            case ChildStartRefusal.NotItsOwn own -> notItsOwn(own.task(), own.parent());
            case ChildStartRefusal.ParameterNotAllowed named ->
                    error("ParameterNotAllowed", Map.of("parameter", named.parameter()));
            case ChildStartRefusal.NoRightToStart _ ->
                    new VarlinkException(
                            "org.varlink.service.MethodNotFound",
                            Map.of("method", INTERFACE + ".Start"));
            case ChildStartRefusal.RuleBroken broken ->
                    error(
                            "StartRuleBroken",
                            Map.of("rule", broken.rule(), "detail", broken.detail()));
            case ChildStartRefusal.ProjectNotItsOwn other ->
                    error(
                            "ProjectNotItsOwn",
                            Map.of("project", other.project(), "own", other.own()));
            case ChildStartRefusal.UnattendedOnly mode ->
                    error("UnattendedOnly", Map.of("mode", mode.mode()));
            case ChildStartRefusal.PromptRequired _ -> error("PromptRequired", Map.of());
            case ChildStartRefusal.RunTooShort shorter ->
                    error("RunTooShort", Map.of("minutes", shorter.minutes()));
            case ChildStartRefusal.RunTooLong longer ->
                    error(
                            "RunTooLong",
                            Map.of("minutes", longer.minutes(), "limit", longer.limit()));
            case ChildStartRefusal.AlreadyStarting starting ->
                    error("AlreadyStarting", Map.of("task", starting.task()));
            case ChildStartRefusal.MadeWithAnother made ->
                    error(
                            "MadeWithAnother",
                            Map.of(
                                    "task", made.task(),
                                    "agent", made.agent(),
                                    "model", made.model()));
            case ChildStartRefusal.AgentNotAllowed agent ->
                    error(
                            "AgentNotAllowed",
                            Map.of(
                                    "agent", agent.agent(),
                                    "model", agent.model(),
                                    "allowed", agent.allowed()));
            case ChildStartRefusal.RightsChanged _ -> error("RightsChanged", Map.of());
            case ChildStartRefusal.ChildLimitReached full ->
                    error(
                            "ChildLimitReached",
                            Map.of(
                                    "parent", full.parent(),
                                    "running", full.running(),
                                    "limit", full.limit()));
        };
    }

    /**
     * Answers a refusal of a call on a task's socket.
     *
     * @param refusal Why it is refused.
     * @return Its error.
     */
    static VarlinkException of(final TaskCallRefusal refusal) {
        return switch (refusal) {
            case TaskCallRefusal.NotItsOwn own -> notItsOwn(own.task(), own.parent());
            case TaskCallRefusal.ProjectNotItsOwn other ->
                    error(
                            "ProjectNotItsOwn",
                            Map.of("project", other.project(), "own", other.own()));
            case TaskCallRefusal.NoSuchPush _ -> noSuchPush();
            case TaskCallRefusal.AgainstRefused _ -> againstRefused();
        };
    }

    /**
     * A push no caller may read under the name, naming no push that does wait.
     *
     * @return Its error.
     */
    static VarlinkException noSuchPush() {
        return error("NoSuchPush", Map.of());
    }

    /**
     * A base outside the caller's own push's history.
     *
     * @return Its error.
     */
    static VarlinkException againstRefused() {
        return new VarlinkException(
                "org.varlink.service.InvalidParameter", Map.of("parameter", "against"));
    }

    /**
     * Returns the contract's NotItsOwn, the one spelling of it on a task's socket.
     *
     * @param task The task named.
     * @param parent Its recorded parent, or {@code null} when none.
     * @return The error.
     */
    static VarlinkException notItsOwn(final String task, final @Nullable String parent) {
        return error("NotItsOwn", Map.of("task", task, "parent", parent == null ? "" : parent));
    }

    private static VarlinkException error(final String name, final Map<String, Object> fields) {
        return new VarlinkException(INTERFACE + "." + name, fields);
    }
}
