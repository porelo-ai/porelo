package org.fuin.porelo.agent.api;

import java.util.List;
import org.fuin.porelo.wire.adapter.AdapterDescription;
import org.fuin.porelo.wire.adapter.FunctionNotSupported;

/**
 * What an agent module provides.
 *
 * <p>Discovered with {@link java.util.ServiceLoader}, so nothing in Porelo names an implementation.
 * An implementation explicitly describes its functions. The definition and command builder are
 * mandatory; optional functions throw {@link FunctionNotSupported} unless implemented.
 *
 * <p><strong>An agent that needs behavior the definition cannot express overrides a method
 * here.</strong> It does not add a branch elsewhere: a branch outside this package would be
 * invisible to the next agent, which would fall into its {@code else} and be quietly wrong.
 */
public interface Agent {

    /**
     * Returns the agent's name and service, with every function it serves and the credential kinds
     * it takes. The server answers a call needing an unlisted function with {@code NotSupported}
     * without calling the implementation.
     *
     * @return The description; the same at every call.
     */
    AdapterDescription describe();

    /**
     * Returns everything about this agent that is data.
     *
     * @return The definition.
     */
    AgentDefinition definition();

    /**
     * Returns the agent's short name.
     *
     * @return Name.
     */
    default String name() {
        return definition().name();
    }

    /**
     * Returns how this agent's credential is read out of its config directory.
     *
     * @return Extractor; {@link CredentialExtractor#none()} explicitly finds nothing.
     * @throws FunctionNotSupported When {@code extract-credential} is not implemented.
     */
    default CredentialExtractor credentialExtractor() {
        throw new FunctionNotSupported("extract-credential");
    }

    /**
     * Returns how this agent says what it finds of itself on this machine.
     *
     * @return Finder; {@link Finder#cannotSay()} explicitly reports no knowledge.
     * @throws FunctionNotSupported When {@code find} is not implemented.
     */
    default Finder finder() {
        throw new FunctionNotSupported("find");
    }

    /**
     * Returns what this agent needs placed in a container before it will run.
     *
     * @return Setup; {@link ContainerSetup#none()} explicitly places nothing.
     * @throws FunctionNotSupported When {@code container-setup} is not implemented.
     */
    default ContainerSetup containerSetup() {
        throw new FunctionNotSupported("container-setup");
    }

    /**
     * Returns how this agent's output is presented.
     *
     * @return Formatter; {@link LogFormatter#plain()} explicitly keeps plain output.
     * @throws FunctionNotSupported When {@code format-log} is not implemented.
     */
    default LogFormatter logFormatter() {
        throw new FunctionNotSupported("format-log");
    }

    /**
     * Reads one line of this agent's output for the end of its run.
     *
     * <p>Each agent ends its output its own way, so the agent reads it: Porelo asks line by line
     * from the end, and the first line this answers for is how the run ended.
     *
     * @param line One line of the agent's raw output.
     * @return How the run ended, or {@code null} for a line that is not its end.
     * @throws FunctionNotSupported When {@code ended} is not implemented.
     */
    default @org.jspecify.annotations.Nullable AgentEnd ended(String line) {
        throw new FunctionNotSupported("ended");
    }

    /**
     * Reads one line of this agent's output for the tool calls it starts or ends.
     *
     * <p>Per line and without state: Porelo joins a start to its end by the event's id, and a
     * background job's start and end by its job id. A tool this agent does not know is {@link
     * ToolEvent.Kind#OTHER}, never left out, and a shell call's command line is passed as the
     * stream gives it, since Porelo masks it before anything is stored.
     *
     * @param line One line of the agent's raw output.
     * @return The line's tool events in their order.
     * @throws FunctionNotSupported When {@code tool-events} is not implemented.
     */
    default List<ToolEvent> toolEvents(String line) {
        throw new FunctionNotSupported("tool-events");
    }

    /**
     * Returns the container-build fragments this agent contributes, in order.
     *
     * @return Image layer; {@link AgentDefinition#imageLayer()} builds it from the definition.
     * @throws FunctionNotSupported When {@code image-layer} is not implemented.
     */
    default ImageLayer imageLayer() {
        throw new FunctionNotSupported("image-layer");
    }

    /**
     * Builds the command line for a non-interactive run.
     *
     * @param request What to run.
     * @return Command and arguments.
     */
    List<String> headlessCommand(RunRequest request);

    /**
     * Returns the flags this agent uses for a non-interactive run.
     *
     * @return Flags; {@link AgentDefinition#headless()} reads them from the definition.
     * @throws FunctionNotSupported When {@code headless} is not implemented.
     */
    default HeadlessFlags headless() {
        throw new FunctionNotSupported("headless");
    }

    /**
     * Returns this agent with the four factors its time limits follow, as Porelo handed them on in
     * {@code --limits}; called once before the agent serves.
     *
     * <p>An agent with time limits of its own - a sign-in it waits for, a probe, a file it reads
     * again - returns itself configured with them, so every helper it hands out applies them. One
     * with none keeps this default.
     *
     * @param limits The factors; all four 1.0 when Porelo named none.
     * @return The agent to serve.
     */
    default Agent withLimits(org.fuin.porelo.wire.LimitFactors limits) {
        return this;
    }

    /**
     * Reads one answer's usage from what Porelo's proxy observed.
     *
     * <p>Called only when the describe names the function {@code read-usage}, once per observed
     * answer, after it ended. Porelo keeps the framing, the bounds and the count measured on the
     * wire; what the provider's format says of tokens, tools, model and cost is read here, so
     * Porelo itself knows no provider's format.
     *
     * @param target The request's path and query.
     * @param request The request body as sent upstream, after any rewrite, its content coding
     *     undone.
     * @param stream Whether the answer was an event stream.
     * @param events The stream's event blocks in order, each with its {@code event:} and {@code
     *     data:} lines as received and without its closing blank line; one element holding the
     *     whole body for an answer that was not streamed.
     * @param status The answer's HTTP status as the provider sent it: a 429 stays 429, even where
     *     Porelo withheld the body and answered the agent otherwise.
     * @param headers The answer's response headers the definition's usage section names, by lower
     *     case name, each with its value; a declared header the answer did not carry is absent, and
     *     no other header is ever passed.
     * @return The usage, or {@code null} when the answer is none this agent reads. A limit is
     *     classified by {@code status}, {@code headers} and the answer's error object, never by
     *     generated text.
     */
    default @org.jspecify.annotations.Nullable AnswerUsage readUsage(
            String target,
            String request,
            boolean stream,
            List<String> events,
            int status,
            java.util.Map<String, String> headers) {
        return null;
    }
}
