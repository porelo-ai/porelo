# wire-adapter

What every adapter answers first, `org.fuin.porelo.Adapter1.Describe` (`AdapterDescription`, `ServiceContract`,
`AdapterRefused`, `FunctionNotSupported`), where adapters are installed (`AdapterDirectory`), and what an adapter's
answers may hold (`AdapterWords`, `BuildFields`) and the environment it is started with (`ChosenEnvironment`). The
description itself is `src/main/resources/org/fuin/porelo/wire/adapter/org.fuin.porelo.Adapter1.varlink`, declared
to a native image by this jar. It depends on [wire](../wire/README.md) and [wire-varlink](../wire-varlink/README.md)
and keeps the packages `org.fuin.porelo.wire.adapter` and, for `AdapterWords`, `BuildFields` and `ChosenEnvironment`,
`org.fuin.porelo.wire`; shared that way, the packages work on the class path only.

Licensed under [Apache-2.0](LICENSE), so that an agent or adapter of any license can build on it.
