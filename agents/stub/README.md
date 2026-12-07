# stub

The agent the acceptance suite drives, so the core stays testable without a vendor's CLI. Never published as a real agent.

A copy of its binary installed as `adapters/stub-sessionless/adapter` is the agent `stub-sessionless`: the same stub,
declaring no session id, for proving what Porelo says of an agent that cannot continue a conversation.

The stub's provider is `provider-a`, declared in `providers/provider-a.yaml`, which the acceptance legs install beside
the account's own providers: no package ships a provider file, and the suite's scenarios store their credential under
that name.
