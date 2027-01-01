package org.fuin.porelo.daemon;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.contracts.daemon.taskcontrol.Operation;
import org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlRoutes;
import org.fuin.porelo.contracts.daemon.taskcontrol.TaskControlServer;
import org.fuin.porelo.contracts.http.Allowed;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.contracts.http.Guard;
import org.junit.jupiter.api.Test;

/** A task's MCP endpoint cannot offer or invoke a human sign-in wait. */
class McpStartSignInTest {

    @Test
    void aTaskCannotSeeOrPassTheSignInWait() {
        // A task must not hold a start call waiting for a person's sign-in.
        assertThat(document(Callers.PERSON))
                .as("the person's daemon offers the wait")
                .contains("waitForSignIn");
        assertThat(document(Callers.task("porelo-uc-lead")))
                .as("the document a task's tools are listed from omits the sign-in wait")
                .contains("/TaskControl/Start")
                .doesNotContain("waitForSignIn");
        assertThat(org.fuin.porelo.app.task.ChildStartAdmission.PARAMETERS)
                .as("a task cannot smuggle the wait into Start even if it knows its name")
                .doesNotContain("waitForSignIn");
    }

    @Test
    void theDocumentATaskReadsOffersNoStartMemberItsStartRefusesOutright() {
        // Offered there, an agent would be told of a start it is then refused.
        final Set<String> persons = startMembers(Callers.PERSON);
        final Set<String> tasks = startMembers(Callers.task("porelo-uc-lead"));

        persons.removeAll(tasks);
        assertThat(persons)
                .containsExactly(
                        "allRepositories",
                        "certificateMeantToEnd",
                        "conversation",
                        "display",
                        "endWithAgent",
                        "given",
                        "hostDirectory",
                        "hostDirectoryAccepted",
                        "online",
                        "readOnly",
                        "runtimeNoticeShown",
                        "stopOnExit",
                        "waitForSignIn");
        assertThat(tasks)
                .contains("noGate", "result")
                .containsAll(org.fuin.porelo.app.task.ChildStartAdmission.PARAMETERS);
    }

    private static Set<String> startMembers(final Caller caller) {
        Object at = Json.parse(document(caller));
        for (final String step : List.of("components", "schemas", "StartRequest", "properties")) {
            at = ((Map<?, ?>) at).get(step);
        }
        final Set<String> names = new TreeSet<>();
        ((Map<?, ?>) at).keySet().forEach(name -> names.add(String.valueOf(name)));
        return names;
    }

    private static String document(final Caller caller) {
        // The handlers are never called: only which calls there are is read.
        final TaskControlServer none =
                (TaskControlServer)
                        java.lang.reflect.Proxy.newProxyInstance(
                                TaskControlServer.class.getClassLoader(),
                                new Class<?>[] {TaskControlServer.class},
                                (proxy, method, arguments) -> null);
        return new String(
                DaemonDocument.of(
                        List.of(
                                TaskControlRoutes.of(
                                        none,
                                        (Operation operation) -> Allowed.OWNER_OR_TASK,
                                        Guard.none())),
                        caller),
                StandardCharsets.UTF_8);
    }
}
