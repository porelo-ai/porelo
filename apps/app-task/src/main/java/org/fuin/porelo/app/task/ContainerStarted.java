package org.fuin.porelo.app.task;

import org.fuin.porelo.app.certify.TaskCertification;
import org.jspecify.annotations.Nullable;

/**
 * What creating a start's container came to.
 *
 * @param issued The certificate the task was given, or {@code null} when it has none.
 */
record ContainerStarted(TaskCertification.@Nullable Issued issued) {}
