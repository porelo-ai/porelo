# wire-varlink

The varlink client and server every Porelo process, agent and adapter speaks with (`VarlinkClient`,
`VarlinkServer`, `VarlinkConnection`, who a caller is and what it may call), and the socket files the server binds:
`SocketContext` labels a socket so a task container may connect to it under SELinux, and `LiveSocket` refuses to
bind over a socket something still answers on. It depends on [wire](../wire/README.md) alone and keeps the
packages `org.fuin.porelo.wire.varlink`, which it shares with [tasks-contract](../tasks-contract/README.md), and
`org.fuin.porelo.wire`; shared that way, the packages work on the class path only.

A call through `VarlinkClient` that is answered once waits for its reply at most `VarlinkClient.DEFAULT_DEADLINE`, 30
seconds, or the deadline its caller passes, and then throws `VarlinkTimeoutException`, naming the method, and closes
the connection, since a late reply would be read as the next call's. A stream (`callMore`) waits without a limit,
since it may rightly be quiet until there is news, unless its caller passes one for each reply. A call whose answer
waits for a person (`callAwaitingAPerson`, the shield reader's clearance `Report`) waits as long as that takes. A
call interrupted while waiting closes the connection too. The connect itself waits at most the same 30 seconds, or
the time its caller passes, since a socket whose backlog is full holds a connect until somebody accepts.

Licensed under [Apache-2.0](LICENSE), so that an agent, an adapter or a client of any license can build on it.
