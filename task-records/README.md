# task-records

A task's records on disk: what a task is (`TaskProfile`, `TaskMode`), the names and addresses granted to it while it
runs, whether it waits for a person, and the shapes of the credentials Porelo looks for. The classes keep wire's
package, `org.fuin.porelo.wire`, and depend on [wire](../wire/README.md) alone; shared that way, the package works
on the class path only. The module is not published and nothing of a task belongs in wire again.

Licensed under [Apache-2.0](LICENSE), as the classes were in wire.
