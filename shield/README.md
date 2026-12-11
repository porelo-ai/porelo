# shield

The egress firewall: the ruleset generated for a task, and the path its audit events take.
`EgressEnforcement` is the one interface the rest of Porelo enforces a task's network block through;
`NftEgressEnforcement` is its implementation with nftables in the task's namespace, and the only
holder of the container's process id.
