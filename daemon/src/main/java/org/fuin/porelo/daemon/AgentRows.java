package org.fuin.porelo.daemon;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.fuin.porelo.agent.api.AgentDefinition;
import org.fuin.porelo.agent.api.LoginFlow;
import org.fuin.porelo.app.agents.AgentChoice;
import org.fuin.porelo.app.agents.KnownAgents;
import org.fuin.porelo.contracts.daemon.common.AdapterServiceDescribed;
import org.fuin.porelo.contracts.daemon.taskcontrol.Agent;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.GitIdentity;
import org.fuin.porelo.contracts.daemon.taskcontrol.InstallArtifact;
import org.fuin.porelo.contracts.daemon.taskcontrol.ShadowedAgent;
import org.fuin.porelo.wire.AdapterWords;
import org.fuin.porelo.wire.adapter.AdapterDescription;

/** Builds the row of each agent installed here, as {@code Agents} answers it. */
final class AgentRows {

    private AgentRows() {}

    /**
     * Answers {@code Agents} of the TaskControl contract.
     *
     * @param known The agents this server knows between its calls.
     * @return Every agent installed here, what could not be asked, and what is never run.
     */
    static AgentsAnswer agents(final KnownAgents known) {
        // Only an agent whose program is new or changed is started; the rest are answered as they
        // were, with what they found of themselves at the reading before.
        final KnownAgents.Snapshot agents = known.current();
        final List<Agent> found =
                agents.agents().stream()
                        .map(
                                agent ->
                                        found(
                                                        entry(
                                                                agent.name(),
                                                                agent.definition(),
                                                                agent.executable()),
                                                        agent.found())
                                                .services(services(agent.description()))
                                                .build())
                        .toList();
        // Which copy of a shadowed name runs is a rule, and it lives in AgentDirectory with the
        // scan that implements it. Reported separately because a shadowed binary is never started
        // and so has no agent entry to carry a flag. Two ways a binary ends up installed and never
        // run, and one list: an earlier location holds the same FILE NAME, or another binary
        // claimed the same DECLARED NAME first. Different causes, identical consequence, and an
        // interface has one thing to say about both - so they are not split into two fields
        // nobody asked for.
        final List<ShadowedAgent> hidden =
                agents.shadowed().entrySet().stream()
                        .map(
                                pair ->
                                        new ShadowedAgent(
                                                pair.getKey().toString(),
                                                pair.getValue().toString()))
                        .toList();
        // What could not be asked matters as much as what could: an agent that fails to describe
        // itself is installed and unusable, and silence would read as absent.
        final AgentsAnswer answer = new AgentsAnswer(found, Map.copyOf(agents.failures()), hidden);
        // Once this answer is made and before it is sent, so a sign-in since shows by the next
        // call without this one waiting for it.
        known.readAgain();
        return answer;
    }

    /** An adapter's words are a stranger's: each is made printable. */
    private static List<AdapterServiceDescribed> services(final AdapterDescription description) {
        return description.services().stream()
                .map(
                        service ->
                                new AdapterServiceDescribed(
                                        AdapterWords.shown(service.name()),
                                        AdapterWords.shown(service.contract()),
                                        service.version(),
                                        service.minor() > 0 ? (long) service.minor() : null,
                                        shown(service.functions()),
                                        shown(service.credentialKinds())))
                .toList();
    }

    private static List<String> shown(final List<String> words) {
        return words.stream().map(AdapterWords::shown).toList();
    }

    /**
     * Adds what an agent found of itself to its entry.
     *
     * @param entry The agent's entry.
     * @param finds What it found.
     * @return The entry.
     */
    static Agent.Builder found(final Agent.Builder entry, final AgentChoice.Found finds) {
        final String provider = finds.provider();
        return entry.found(finds.state().name())
                .foundProvider(provider == null ? "" : provider)
                .foundPaths(finds.paths())
                .foundVia(finds.throughVault() ? "vault" : null);
    }

    /**
     * Begins one agent as {@code Agents} answers it: all its definition says.
     *
     * @param name The name the binary calls itself by.
     * @param definition What it declares.
     * @param executable Where it was found.
     * @return The entry, without its services and what it found.
     */
    static Agent.Builder entry(
            final String name, final AgentDefinition definition, final Path executable) {
        final List<String> login = definition.loginArguments();
        final LoginFlow flow = definition.loginFlow();
        final String version = definition.version();
        final String documentation = definition.loginDocumentation();
        return Agent.builder()
                .name(name)
                .label(definition.label())
                .binary(definition.binary())
                .version(version == null ? "" : version)
                .from(executable.toString())
                // Declared in the manifest: Porelo must not guess a verb, because hardcoding one
                // agent's would be wrong for the rest. Empty when the agent declares no login at
                // all, which is most of them: a credential that is an API key has nothing to log
                // in to.
                .loginArguments(login == null ? List.of() : login)
                .canLogIn(login != null)
                // The whole command, not the verb for a client to spell out: a client that
                // composes it is right until the day the verb moves, and then it is wrong
                // everywhere at once.
                .loginCommand(login == null ? List.of() : List.of("porelo", "vault", "login", name))
                // Absent when the definition names none, so a client never reads a guess.
                .loginFlow(flow == null ? null : flow.value())
                .loginDocumentation(documentation == null ? "" : documentation)
                .allowedDomains(definition.allowedDomains())
                // Asked for and deliberately not given: absent from the allowed list alone means
                // nobody mentioned it, this means somebody decided.
                .refusedDomains(definition.refusedDomains())
                .artifacts(definition.artifacts().stream().map(AgentRows::artifact).toList())
                // What an agent's commits are signed with, which a pre-push guard decides on.
                .commitsAs(
                        new GitIdentity(
                                definition.gitIdentity().name(), definition.gitIdentity().email()))
                // What Start's effort takes for it, in the definition's order; empty: none.
                .efforts(definition.effort().values())
                // The flag a model is passed with; absent: it takes none, and Start refuses one.
                .modelFlag(definition.headless().modelFlag());
    }

    /**
     * Returns one download of an agent's image as {@code Agents} answers it.
     *
     * @param artifact The download.
     * @return It.
     */
    static InstallArtifact artifact(final org.fuin.porelo.agent.api.InstallArtifact artifact) {
        final String sha256 = artifact.sha256();
        final String reason = artifact.reason();
        return new InstallArtifact(
                artifact.url(),
                sha256 == null ? "" : sha256,
                artifact.target(),
                artifact.unverified(),
                reason == null ? "" : reason,
                artifact.owner().word());
    }
}
