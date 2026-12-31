package org.fuin.porelo.app.task;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.fuin.porelo.app.base.BadRequest;
import org.fuin.porelo.app.kernel.TaskIdentity;
import org.fuin.porelo.app.model.StartParts;
import org.fuin.porelo.app.taskstate.TaskIdentities;
import org.fuin.porelo.contracts.daemon.taskcontrol.StartRequest;
import org.fuin.porelo.contracts.http.Caller;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.core.project.ToolRelease;
import org.fuin.porelo.gate.review.Right;
import org.fuin.porelo.gate.review.TaskParts;
import org.junit.jupiter.api.Test;

/**
 * What a task may start over its socket, decided over fakes of the task records, with no socket and
 * no daemon.
 *
 * <p>The harm guarded: a task that starts more children than its project's file allows, one that
 * starts a child with more than it holds itself, into another project, without a prompt or for
 * longer than the file allows, and one that brings back a task that is not its own or with other
 * parts, agent or model than it was made with.
 */
class ChildStartAdmissionTest {

    private static final String LEAD = "porelo-uc-lead";

    private static final Caller.Task CALLER = new Caller.Task("uc", LEAD);

    /** As the lead's start records it: its own work, with every right its endpoint can carry. */
    private static final TaskParts LEAD_PARTS =
            new TaskParts(
                    TaskParts.Workspace.OWN,
                    List.of(),
                    true,
                    Set.of(
                            Right.PUSH,
                            Right.REPLY,
                            Right.START,
                            Right.STOP,
                            Right.DONE,
                            Right.REPORT),
                    false);

    /** The file's section: alpha with any model, beta with small only; one task, 60 minutes. */
    private static McpEndpoint endpoint(final int tasks, final int minutes) {
        final Map<String, List<String>> agents = new LinkedHashMap<>();
        agents.put("alpha", List.of());
        agents.put("beta", List.of("small"));
        return new McpEndpoint(List.of("Start"), agents, tasks, minutes, List.of());
    }

    private static final McpEndpoint ONE = endpoint(1, 60);

    /** The machine's task records, as a test sets them. */
    private static final class Records implements ChildStartAdmission.Records {
        final Map<String, TaskIdentities.Result> identities = new HashMap<>();
        final Map<String, TaskParts> parts = new HashMap<>();
        final Map<String, ChildStartAdmission.Made> made = new HashMap<>();
        final Set<String> children = new HashSet<>();
        final Set<String> reserved = new HashSet<>();
        volatile Runnable whileCounting = () -> {};

        Records() {
            found(LEAD);
            parts.put(LEAD, LEAD_PARTS);
        }

        void found(final String container) {
            identities.put(
                    container,
                    new TaskIdentities.Found(
                            new TaskIdentity(
                                    TaskIdentity.Format.LEGACY,
                                    "uc",
                                    container.substring("porelo-uc-".length()),
                                    container,
                                    "a".repeat(64))));
        }

        /**
         * A task the caller or another started, stopped, with the parts a start gives by default.
         */
        void child(final String container, final String parent, final String agent) {
            found(container);
            parts.put(container, TaskParts.ownWork());
            made.put(container, new ChildStartAdmission.Made(parent, agent, null));
        }

        @Override
        public TaskIdentities.Result lookup(final String task, final String project) {
            final String container = task.startsWith("porelo-") ? task : "porelo-uc-" + task;
            final TaskIdentities.Result result = identities.get(container);
            return result != null
                    ? result
                    : new TaskIdentities.Refused(TaskIdentities.Reason.MISSING, task);
        }

        @Override
        public TaskParts parts(final String task) {
            return parts.get(task);
        }

        @Override
        public ChildStartAdmission.Made made(final String container) {
            return made.get(container);
        }

        @Override
        public Set<String> runningChildren(final String caller) {
            whileCounting.run();
            return Set.copyOf(children);
        }

        @Override
        public boolean reserved(final String project, final String name) {
            return reserved.contains(name);
        }

        @Override
        public String container(final String project, final String name, final String shortName) {
            return "porelo-" + project + "-" + name;
        }
    }

    /** The launch's reading: the parts named, the rest by default at the task's own work. */
    private static final ChildStartAdmission.Launch LAUNCH =
            new ChildStartAdmission.Launch() {
                @Override
                public StartParts taken(final StartRequest asked) {
                    return new StartParts(
                            StartAsks.of(asked).parts(),
                            StartAsks.of(asked).parts().atOwnWork(),
                            null);
                }

                @Override
                public ChildStartAdmission.Naming naming(final StartRequest asked) {
                    return new ChildStartAdmission.Naming(StartNames.named(asked), null, null);
                }
            };

    private final Records records = new Records();

    private final ChildStartAdmission admission = new ChildStartAdmission(records);

    private static Map<String, Object> start(final String task, final String agent) {
        final Map<String, Object> start = new HashMap<>();
        start.put("project", "uc");
        start.put("repository", "uc");
        start.put("task", task);
        if (agent != null) {
            start.put("agent", agent);
        }
        start.put("minutes", 30);
        start.put("prompt", "go");
        return start;
    }

    private ChildStartAdmission.Answer admit(final Map<String, Object> call, final McpEndpoint file)
            throws Exception {
        return admission.admit(
                CALLER, call.keySet(), ReadCalls.read(StartRequest::read, call), file, LAUNCH);
    }

    private ChildStartRefusal refused(final Map<String, Object> call, final McpEndpoint file)
            throws Exception {
        final ChildStartAdmission.Answer answer = admit(call, file);
        assertThat(answer)
                .as("the start is refused")
                .isInstanceOf(ChildStartAdmission.Refused.class);
        return ((ChildStartAdmission.Refused) answer).refusal();
    }

    private ChildStartAdmission.Admitted admitted(
            final Map<String, Object> call, final McpEndpoint file) throws Exception {
        final ChildStartAdmission.Answer answer = admit(call, file);
        assertThat(answer)
                .as("the start is admitted")
                .isInstanceOf(ChildStartAdmission.Admitted.class);
        return (ChildStartAdmission.Admitted) answer;
    }

    // Harm: an agent opens a directory of the person's machine to a task it starts.
    @Test
    void aTaskMountsNoDirectoryOfTheHostIntoAnother() throws Exception {
        final Map<String, Object> named = start("child", "alpha");
        named.put("hostDirectory", "/srv/shared");
        final Map<String, Object> accepted = start("child", "alpha");
        accepted.put("hostDirectoryAccepted", true);

        assertThat(refused(named, ONE))
                .as("the directory")
                .isEqualTo(new ChildStartRefusal.ParameterNotAllowed("hostDirectory"));
        assertThat(refused(accepted, ONE))
                .as("the acceptance, which is the person's")
                .isEqualTo(new ChildStartRefusal.ParameterNotAllowed("hostDirectoryAccepted"));
    }

    @Test
    void aStartWithinEveryRuleIsAdmittedWithItsNameAndAgentSettled() throws Exception {
        final ChildStartAdmission.Admitted admitted = admitted(start("child", "alpha"), ONE);

        assertThat(admitted.request().task()).as("the name settled").isEqualTo("child");
        assertThat(admitted.request().agent()).as("the agent it runs").isEqualTo("alpha");
        assertThat(admitted.told()).as("its caller named it").isEqualTo(StartTold.NOTHING);
        admitted.reservation().release();
    }

    // Harm: a task believes its child has the name it would have had, or the child is recorded as
    // named by somebody.
    @Test
    void anUnnamedStartIsToldItWasNotNamedAndWhichNameWasHeld() throws Exception {
        final Map<String, Object> unnamed = start("child", "alpha");
        unnamed.remove("task");

        final ChildStartAdmission.Admitted admitted = admitted(unnamed, ONE);

        assertThat(admitted.told().unnamed()).isTrue();
        admitted.reservation().release();
    }

    @Test
    void aCallerWhoseIdentityIsNotFoundIsNotItsOwn() throws Exception {
        records.identities.clear();

        assertThat(refused(start("child", "alpha"), ONE))
                .isEqualTo(new ChildStartRefusal.NotItsOwn(LEAD, ""));
    }

    @Test
    void aCallerThatIsNoTaskOrSendsAParameterNoTaskMaySetIsRefusedBeforeTheCallIsRead() {
        final Map<String, Object> malformed = start("child", "alpha");
        malformed.put("mode", 7);
        malformed.put("clearance", null);

        assertThat(admission.screened(CALLER, malformed.keySet()))
                .as("a parameter sent as null still counts as sent")
                .isEqualTo(
                        new ChildStartAdmission.Refused(
                                new ChildStartRefusal.ParameterNotAllowed("clearance")));
        malformed.remove("clearance");
        assertThat(admission.screened(CALLER, malformed.keySet()))
                .as("a call a task may make is read and judged on")
                .isNull();
        records.identities.clear();
        assertThat(admission.screened(CALLER, Set.of("clearance")))
                .isEqualTo(
                        new ChildStartAdmission.Refused(new ChildStartRefusal.NotItsOwn(LEAD, "")));
    }

    @Test
    void aParameterATaskMayNotSetIsRefusedNamingTheFirstInOrder() throws Exception {
        final Map<String, Object> call = start("child", "alpha");
        call.put("zeta", "x");
        call.put("clearance", "off");

        assertThat(refused(call, ONE))
                .isEqualTo(new ChildStartRefusal.ParameterNotAllowed("clearance"));
    }

    // Harm: an agent lets another one's work out of the machine unread.
    @Test
    void aTaskStartsNoOtherOneOnline() throws Exception {
        final Map<String, Object> call = start("child", "alpha");
        call.put("online", true);

        assertThat(refused(call, ONE))
                .isEqualTo(new ChildStartRefusal.ParameterNotAllowed("online"));
    }

    @Test
    void aCallerWithoutTheRightToStartOrWithoutPartsThatReadIsRefused() throws Exception {
        records.parts.put(LEAD, TaskParts.ownWork());
        assertThat(refused(start("child", "alpha"), ONE))
                .as("parts without the right")
                .isEqualTo(new ChildStartRefusal.NoRightToStart());

        records.parts.remove(LEAD);
        assertThat(refused(start("child", "alpha"), ONE))
                .as("no parts that read")
                .isEqualTo(new ChildStartRefusal.NoRightToStart());
    }

    @Test
    void aChildAskingARightItsParentLacksBreaksTheRule() throws Exception {
        final Map<String, Object> call = start("child", "alpha");
        call.put("rights", List.of("openThreads"));

        assertThat(refused(call, ONE))
                .isEqualTo(new ChildStartRefusal.RuleBroken("exceedsParent", "rights openThreads"));
    }

    /** A file that releases two tools of one service, and one tool of another. */
    private static McpEndpoint releasing(final String... tools) {
        return new McpEndpoint(
                List.of("Start"),
                ONE.agents(),
                1,
                60,
                List.of("svc-a", "svc-b"),
                Map.of("svc-a", tools(tools), "svc-b", tools("x")));
    }

    private static ToolRelease tools(final String... names) {
        return new ToolRelease(
                new ToolRelease.Entries(List.of(names), List.of()),
                null,
                ToolRelease.Entries.NONE,
                ToolRelease.Entries.NONE,
                false);
    }

    @Test
    void aChildNamingNoGrantIsStartedWithItsParentsAndNotWithAllTheFileReleases() throws Exception {
        records.parts.put(LEAD, LEAD_PARTS.granted(Map.of("svc-a", tools("a", "b"))));

        final ChildStartAdmission.Admitted first =
                admitted(start("child", "alpha"), releasing("a", "b", "c"));
        final StartRequest made = first.request();
        first.reservation().release();
        final StartRequest fewer = admitted(start("other", "alpha"), releasing("a", "c")).request();

        assertThat(StartAsks.of(made).toolGrants())
                .as("the request the launch takes the parts from")
                .isEqualTo(Map.of("svc-a", tools("a", "b")));
        assertThat(StartAsks.of(fewer).toolGrants())
                .as("without what the file no longer releases")
                .isEqualTo(Map.of("svc-a", tools("a")));
    }

    @Test
    void aChildOfAParentWithoutGrantsGetsNoneAndSaysSo() throws Exception {
        assertThat(
                        StartAsks.of(admitted(start("child", "alpha"), releasing("a")).request())
                                .toolGrants())
                .as("named as nothing, which the launch does not fill")
                .isEqualTo(Map.of());
    }

    @Test
    void aChildAskingForAToolItsParentMayNotCallBreaksTheRule() throws Exception {
        records.parts.put(LEAD, LEAD_PARTS.granted(Map.of("svc-a", tools("a"))));
        final Map<String, Object> call = start("child", "alpha");
        call.put("toolGrants", List.of(Map.of("service", "svc-a", "tools", List.of("a", "b"))));

        assertThat(refused(call, releasing("a", "b")))
                .isEqualTo(
                        new ChildStartRefusal.RuleBroken(
                                "exceedsParent", "toolGrants svc-a tools b"));

        final McpEndpoint outside =
                org.fuin.porelo.core.project.file.ProjectReader.endpoint(
                                new java.io.StringReader(
                                        """
                                        project: {name: alpha, security_class: guarded}
                                        image: {from: "ubuntu:24.04"}
                                        mcp: {methods: [Start], agents: {alpha: }}
                                        mcp_servers: {my_search: vendor-search}
                                        tools: {my_search: {tools: [a, b]}}
                                        """),
                                "project.yml")
                        .orElseThrow();
        records.parts.put(LEAD, LEAD_PARTS.granted(Map.of("my_search", tools("a"))));
        call.put("toolGrants", List.of(Map.of("service", "my_search", "tools", List.of("a", "b"))));
        assertThat(refused(call, outside))
                .as("an MCP server outside of Porelo")
                .isEqualTo(
                        new ChildStartRefusal.RuleBroken(
                                "exceedsParent", "toolGrants my_search tools b"));
    }

    @Test
    void aStartIntoAnotherProjectOrNoneIsRefused() throws Exception {
        final Map<String, Object> other = start("child", "alpha");
        other.put("project", "other");
        final Map<String, Object> none = start("child", "alpha");
        none.remove("project");

        assertThat(refused(other, ONE))
                .isEqualTo(new ChildStartRefusal.ProjectNotItsOwn("other", "uc"));
        assertThat(refused(none, ONE)).isEqualTo(new ChildStartRefusal.ProjectNotItsOwn("", "uc"));
    }

    @Test
    void aStartInAnyModeButUnattendedIsRefusedNamingIt() throws Exception {
        for (final String mode : List.of("SHELL", "AGENT")) {
            final Map<String, Object> call = start("child", "alpha");
            call.put("mode", mode);
            assertThat(refused(call, ONE))
                    .as("mode %s", mode)
                    .isEqualTo(new ChildStartRefusal.UnattendedOnly(mode));
        }
        for (final Object mode : List.of("session", "", 7, " agent ", "unattended")) {
            final Map<String, Object> call = start("child", "alpha");
            call.put("mode", mode);
            assertThatThrownBy(() -> ReadCalls.read(StartRequest::read, call))
                    .as("mode %s is no mode at all, refused as the call is read", mode)
                    .isInstanceOfSatisfying(
                            BadRequest.class, bad -> assertThat(bad.field()).isEqualTo("mode"));
        }
        final Map<String, Object> unattended = start("child", "alpha");
        unattended.put("mode", "UNATTENDED");
        admitted(unattended, ONE).reservation().release();
    }

    @Test
    void aStartWithoutAPromptIsRefused() throws Exception {
        final Map<String, Object> none = start("child", "alpha");
        none.remove("prompt");
        final Map<String, Object> blank = start("child", "alpha");
        blank.put("prompt", "  ");

        assertThat(refused(none, ONE)).isEqualTo(new ChildStartRefusal.PromptRequired());
        assertThat(refused(blank, ONE)).isEqualTo(new ChildStartRefusal.PromptRequired());
    }

    @Test
    void aRunShorterThanAMinuteOrLongerThanTheFileAllowsIsRefused() throws Exception {
        for (final int minutes : new int[] {0, -1}) {
            final Map<String, Object> call = start("child", "alpha");
            call.put("minutes", minutes);
            assertThat(refused(call, ONE)).isEqualTo(new ChildStartRefusal.RunTooShort(minutes));
        }
        final Map<String, Object> longer = start("child", "alpha");
        longer.put("minutes", 61);
        assertThat(refused(longer, ONE)).isEqualTo(new ChildStartRefusal.RunTooLong(61, 60));

        final Map<String, Object> byDefault = start("child", "alpha");
        byDefault.remove("minutes");
        assertThat(refused(byDefault, endpoint(1, 20)))
                .as("the default run must fit the file too")
                .isEqualTo(new ChildStartRefusal.RunTooLong(TaskLaunch.DEFAULT_MINUTES, 20));
    }

    @Test
    void anAgentOrModelTheFileDoesNotAllowIsRefused() throws Exception {
        final List<String> allowed = List.of("alpha", "beta:small");
        final Map<String, Object> large = start("child", "beta");
        large.put("model", "large");

        assertThat(refused(start("child", "gamma"), ONE))
                .isEqualTo(new ChildStartRefusal.AgentNotAllowed("gamma", "", allowed));
        assertThat(refused(large, ONE))
                .isEqualTo(new ChildStartRefusal.AgentNotAllowed("beta", "large", allowed));
        assertThat(refused(start("child", "beta"), ONE))
                .as("an agent whose models are listed is not started on its own default")
                .isEqualTo(new ChildStartRefusal.AgentNotAllowed("beta", "", allowed));
        assertThat(refused(start("child", null), ONE))
                .isEqualTo(new ChildStartRefusal.AgentNotAllowed("", "", allowed));
    }

    @Test
    void aStartPastTheRunningChildrenIsRefused() throws Exception {
        records.children.add("porelo-uc-first");

        assertThat(refused(start("child", "alpha"), ONE))
                .isEqualTo(new ChildStartRefusal.ChildLimitReached(LEAD, 1, 1));
    }

    @Test
    void aStartStillInFlightHoldsItsPlaceUntilItIsReleased() throws Exception {
        final ChildStartAdmission.Admitted first = admitted(start("first", "alpha"), ONE);

        assertThat(refused(start("second", "alpha"), ONE))
                .as("the place of a start in flight is taken")
                .isEqualTo(new ChildStartRefusal.ChildLimitReached(LEAD, 1, 1));
        assertThat(refused(start("first", "alpha"), endpoint(2, 60)))
                .as("the same task, started twice at once")
                .isEqualTo(new ChildStartRefusal.AlreadyStarting("porelo-uc-first"));

        // A start that failed frees its place as one that ended does.
        first.reservation().release();
        first.reservation().release();
        admitted(start("second", "alpha"), ONE).reservation().release();
    }

    @Test
    void aRefusedStartFreesNoOtherStartsPlace() throws Exception {
        final ChildStartAdmission.Admitted first = admitted(start("first", "alpha"), ONE);
        refused(start("first", "alpha"), endpoint(2, 60));

        assertThat(refused(start("second", "alpha"), ONE))
                .isEqualTo(new ChildStartRefusal.ChildLimitReached(LEAD, 1, 1));
        first.reservation().release();
    }

    @Test
    void bringingBackAnotherTasksChildOrOneWithoutParentIsNotItsOwn() throws Exception {
        records.child("porelo-uc-theirs", "porelo-uc-other", "alpha");
        records.child("porelo-uc-persons", null, "alpha");

        assertThat(refused(start("theirs", "alpha"), ONE))
                .isEqualTo(new ChildStartRefusal.NotItsOwn("porelo-uc-theirs", "porelo-uc-other"));
        assertThat(refused(start("persons", "alpha"), ONE))
                .isEqualTo(new ChildStartRefusal.NotItsOwn("porelo-uc-persons", ""));
    }

    @Test
    void bringingBackItsOwnTaskWithOtherPartsIsRightsChanged() throws Exception {
        records.child("porelo-uc-own", LEAD, "alpha");
        final Map<String, Object> fewer = start("own", "alpha");
        fewer.put("rights", List.of("push"));

        assertThat(refused(fewer, ONE)).isEqualTo(new ChildStartRefusal.RightsChanged());
    }

    @Test
    void bringingBackItsOwnTaskWhosePartsDoNotReadOrExceedTheParentsIsRefused() throws Exception {
        records.child("porelo-uc-own", LEAD, "alpha");
        records.parts.remove("porelo-uc-own");
        assertThat(refused(start("own", "alpha"), ONE))
                .isEqualTo(
                        new ChildStartRefusal.RuleBroken(
                                "exceedsParent", "no recorded parts that read"));

        records.parts.put(
                "porelo-uc-own",
                new TaskParts(
                        TaskParts.Workspace.OWN,
                        List.of(),
                        true,
                        Set.of(Right.PUSH, Right.OPEN_THREADS),
                        false));
        assertThat(refused(start("own", "alpha"), ONE))
                .isEqualTo(new ChildStartRefusal.RuleBroken("exceedsParent", "rights openThreads"));
    }

    @Test
    void bringingBackItsOwnTaskTakesOnlyTheAgentAndModelItWasMadeWith() throws Exception {
        records.child("porelo-uc-small", LEAD, "beta");
        records.made.put("porelo-uc-small", new ChildStartAdmission.Made(LEAD, "beta", "small"));
        final Map<String, Object> large = start("small", "beta");
        large.put("model", "large");

        assertThat(refused(start("small", "alpha"), ONE))
                .isEqualTo(
                        new ChildStartRefusal.MadeWithAnother("porelo-uc-small", "beta", "small"));
        assertThat(refused(large, ONE))
                .isEqualTo(
                        new ChildStartRefusal.MadeWithAnother("porelo-uc-small", "beta", "small"));

        final ChildStartAdmission.Admitted back = admitted(start("small", null), ONE);
        assertThat(back.request().agent()).as("its own agent, named by nothing").isEqualTo("beta");
        assertThat(back.request().model()).as("its own model").isEqualTo("small");
        assertThat(back.request().task())
                .as("brought back by its container")
                .isEqualTo("porelo-uc-small");
        back.reservation().release();
    }

    @Test
    void twoStartsAtOnceAgainstALimitOfOneAdmitExactlyOne() throws Exception {
        // Both are let to count at the same time, if the lock lets them: a check apart from the
        // reservation would let both see the one free place.
        final CyclicBarrier together = new CyclicBarrier(2);
        records.whileCounting =
                () -> {
                    try {
                        together.await(2, TimeUnit.SECONDS);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } catch (BrokenBarrierException | TimeoutException alone) {
                        // The other start waits for the lock; this one counts alone.
                    }
                };
        final List<CompletableFuture<ChildStartAdmission.Answer>> starts = new ArrayList<>();
        for (final String name : List.of("one", "two")) {
            starts.add(
                    CompletableFuture.supplyAsync(
                            () -> {
                                try {
                                    return admit(start(name, "alpha"), ONE);
                                } catch (Exception ex) {
                                    throw new IllegalStateException(ex);
                                }
                            }));
        }
        final List<ChildStartAdmission.Answer> answers = new ArrayList<>();
        for (final CompletableFuture<ChildStartAdmission.Answer> each : starts) {
            answers.add(each.get(30, TimeUnit.SECONDS));
        }

        assertThat(answers)
                .as("one start takes the one place, the other is refused")
                .filteredOn(ChildStartAdmission.Admitted.class::isInstance)
                .hasSize(1);
        assertThat(answers)
                .filteredOn(ChildStartAdmission.Refused.class::isInstance)
                .singleElement()
                .extracting(answer -> ((ChildStartAdmission.Refused) answer).refusal())
                .isEqualTo(new ChildStartRefusal.ChildLimitReached(LEAD, 1, 1));
    }
}
