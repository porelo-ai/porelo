# tasks-contract

The daemon's contract, `org.fuin.porelo.Tasks1`, as resources under `src/main/resources/varlink/org.fuin.porelo.Tasks1/`:
one `.varlink` file per area, and `parts`, the order in which the daemon serves them as one interface description.
`TasksContract` puts them together; `porelod` serves its text, and a client outside porelo reads the same text from
this jar. The module depends on nothing of Porelo's and keeps the package `org.fuin.porelo.wire.varlink`, which it
shares with [wire-varlink](../wire-varlink/README.md) on the class path.

Licensed under [Apache-2.0](LICENSE), so that a client of any license can read the contract.
