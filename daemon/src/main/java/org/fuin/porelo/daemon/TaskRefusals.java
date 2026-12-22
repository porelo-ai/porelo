package org.fuin.porelo.daemon;

import org.fuin.porelo.app.task.ChildStartRefusal;
import org.fuin.porelo.app.task.TaskCallRefusal;
import org.fuin.porelo.contracts.daemon.common.NotItsOwn;
import org.fuin.porelo.contracts.daemon.common.ProjectNotItsOwn;
import org.fuin.porelo.contracts.daemon.gate.NoSuchPush;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentNotAllowed;
import org.fuin.porelo.contracts.daemon.taskcontrol.AlreadyStarting;
import org.fuin.porelo.contracts.daemon.taskcontrol.ChildLimitReached;
import org.fuin.porelo.contracts.daemon.taskcontrol.MadeWithAnother;
import org.fuin.porelo.contracts.daemon.taskcontrol.Operation;
import org.fuin.porelo.contracts.daemon.taskcontrol.ParameterNotAllowed;
import org.fuin.porelo.contracts.daemon.taskcontrol.PromptRequired;
import org.fuin.porelo.contracts.daemon.taskcontrol.RightsChanged;
import org.fuin.porelo.contracts.daemon.taskcontrol.RunTooLong;
import org.fuin.porelo.contracts.daemon.taskcontrol.RunTooShort;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRuleBroken;
import org.fuin.porelo.contracts.daemon.taskcontrol.UnattendedOnly;
import org.fuin.porelo.contracts.http.ContractException;
import org.fuin.porelo.contracts.http.InvalidParameter;
import org.fuin.porelo.contracts.http.MethodNotFound;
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
    static ContractException of(final ChildStartRefusal refusal) {
        return switch (refusal) {
            case ChildStartRefusal.NotItsOwn own -> notItsOwn(own.task(), own.parent());
            case ChildStartRefusal.ParameterNotAllowed named ->
                    new ParameterNotAllowed(named.parameter());
            case ChildStartRefusal.NoRightToStart _ -> MethodNotFound.of(Operation.START);
            case ChildStartRefusal.RuleBroken broken ->
                    new StartRuleBroken(broken.rule(), broken.detail());
            case ChildStartRefusal.ProjectNotItsOwn other ->
                    new ProjectNotItsOwn(other.project(), other.own());
            case ChildStartRefusal.UnattendedOnly mode -> new UnattendedOnly(mode.mode());
            case ChildStartRefusal.PromptRequired _ -> new PromptRequired();
            case ChildStartRefusal.RunTooShort shorter -> new RunTooShort(shorter.minutes());
            case ChildStartRefusal.RunTooLong longer ->
                    new RunTooLong(longer.minutes(), longer.limit());
            case ChildStartRefusal.AlreadyStarting starting -> new AlreadyStarting(starting.task());
            case ChildStartRefusal.MadeWithAnother made ->
                    new MadeWithAnother(made.task(), made.agent(), made.model());
            case ChildStartRefusal.AgentNotAllowed agent ->
                    new AgentNotAllowed(agent.agent(), agent.model(), agent.allowed());
            case ChildStartRefusal.RightsChanged _ -> new RightsChanged();
            case ChildStartRefusal.ChildLimitReached full ->
                    new ChildLimitReached(full.parent(), full.running(), full.limit());
        };
    }

    /**
     * Answers a refusal of a call on a task's socket.
     *
     * @param refusal Why it is refused.
     * @return Its error.
     */
    static ContractException of(final TaskCallRefusal refusal) {
        return switch (refusal) {
            case TaskCallRefusal.NotItsOwn own -> notItsOwn(own.task(), own.parent());
            case TaskCallRefusal.ProjectNotItsOwn other ->
                    new ProjectNotItsOwn(other.project(), other.own());
            // Naming no push that does wait.
            case TaskCallRefusal.NoSuchPush _ -> new NoSuchPush();
            // A base outside the caller's own push's history.
            case TaskCallRefusal.AgainstRefused _ -> new InvalidParameter("against");
        };
    }

    /**
     * Returns the contract's NotItsOwn, the one spelling of it on a task's socket.
     *
     * @param task The task named.
     * @param parent Its recorded parent, or {@code null} when none.
     * @return The error.
     */
    static NotItsOwn notItsOwn(final String task, final @Nullable String parent) {
        return new NotItsOwn(task, parent == null ? "" : parent);
    }
}
