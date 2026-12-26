package org.fuin.porelo.app.task;

import org.fuin.porelo.app.certify.TaskCertification;

/**
 * What keeping a host's task key and forge token reads.
 *
 * @param issued The certificate the task was issued, or {@code null} for an uncertified task.
 * @param hasWorkspace Whether the task has a workspace behind a gate.
 * @param noAgent Whether the task's parts name no agent.
 */
record HostTokensToKeep(
        TaskCertification.@org.jspecify.annotations.Nullable Issued issued,
        boolean hasWorkspace,
        boolean noAgent) {}
