package org.fuin.porelo.testing;

import java.util.Map;

/**
 * Each method class of the daemon, by its simple name, with the function of the contract it serves:
 * the one map that the daemon's own tests and the architecture tests both read.
 *
 * <p>A class that registers a function's methods serves that function, and so does a class another
 * registers through; {@code McpTaskSockets} serves the task socket's own.
 */
public final class DaemonFunctions {

    /** The function of the task core. */
    public static final String CORE = "TaskControl";

    /** Each method class of the daemon by its simple name, with the function it serves. */
    public static final Map<String, String> BY_CLASS =
            Map.ofEntries(
                    Map.entry("TaskControlMethods", CORE),
                    Map.entry("TaskLifecycleMethods", CORE),
                    Map.entry("TaskStartMethods", CORE),
                    Map.entry("TaskLogMethods", CORE),
                    Map.entry("CheckoutReviewMethods", CORE),
                    Map.entry("TaskFilesMethods", "TaskFiles"),
                    Map.entry("TaskReportsMethods", "TaskReports"),
                    Map.entry("TaskHistoryMethods", "TaskHistory"),
                    Map.entry("TaskCertificatesMethods", "TaskCertificates"),
                    Map.entry("TaskCareMethods", "TaskCare"),
                    Map.entry("McpTaskSockets", "TaskSocket"),
                    Map.entry("ProjectMethods", "Projects"),
                    Map.entry("SourceListMethods", "Projects"),
                    Map.entry("SubtreeMethods", "Projects"),
                    Map.entry("EgressMethods", "Egress"),
                    Map.entry("VaultMethods", "Vault"),
                    Map.entry("GateMethods", "Gate"),
                    Map.entry("AdapterMethods", "Gate"),
                    Map.entry("CommitSignatureMethods", "Gate"),
                    Map.entry("SignedMergeMethods", "Gate"),
                    Map.entry("AgentMethods", "Agents"),
                    Map.entry("MessagingMethods", "Messaging"),
                    Map.entry("MachineMethods", "Machine"),
                    Map.entry("McpMethods", "Machine"),
                    Map.entry("EventMethods", "Events"));

    private DaemonFunctions() {
        throw new UnsupportedOperationException("Utility class");
    }
}
