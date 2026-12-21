# tasks-contract

The daemon's contract, `org.fuin.porelo.Tasks1`, as resources under `src/main/resources/varlink/org.fuin.porelo.Tasks1/`:
one `.varlink` file per function, beside a header and a common part that hold no method, and `parts`, the order in
which the daemon serves them as one interface description, with each part's function beside it. Every method belongs to
exactly one function; `15-task` holds the core, `TaskControl`, which every daemon offers. `TasksContract` puts the parts
together and answers each function's methods; `porelod` serves its text, and a client outside porelo reads the same text from
this jar. The module depends on nothing of Porelo's and keeps the package `org.fuin.porelo.wire.varlink`, which it
shares with [wire-varlink](../wire-varlink/README.md) on the class path.

Licensed under [Apache-2.0](LICENSE), so that a client of any license can read the contract.
