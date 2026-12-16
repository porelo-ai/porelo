# support

Code the agent adapters share, published as `porelo-agent-support`: log text helpers, a bounded read of a regular
file, a configuration JSON file with its state, the checks a container setup makes on what Porelo hands it, and the
JSON formatter of the agents that write Pi's event stream. It builds against `porelo-agent-api` and `porelo-wire`
alone (with `porelo-wire-varlink` and `porelo-wire-adapter`, which the agent API brings), so an agent may depend on it
without depending on anything else.
