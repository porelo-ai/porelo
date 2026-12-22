# wire-adapter

What every adapter answers first, the `Describe` of the contract `Adapter` (`AdapterDescription`, `AdapterRefused`,
`FunctionNotSupported`), where adapters are installed (`AdapterDirectory`), and what an adapter's
answers may hold (`AdapterWords`, `BuildFields`) and the environment it is started with (`ChosenEnvironment`).

The contracts themselves are generated in porelo-contracts, each a `Contract` with its version, its functions and the
calls each covers. `AdapterDescription` and `ForgeFacts` are Porelo's checked types beside them: `AdapterRecords` turns
them into the generated records and back, `ContractFunctions` finds a call's functions, `DescribedCalls` answers
`NotSupported` for a function the describe leaves out, and `AdapterHttp` holds how Porelo and an adapter speak over the
adapter's socket.

It depends on [wire](../wire/README.md) and on porelo-contracts' `porelo-contracts-adapter`, and keeps the packages
`org.fuin.porelo.wire.adapter` and, for `AdapterWords`, `BuildFields` and `ChosenEnvironment`, `org.fuin.porelo.wire`;
shared that way, the packages work on the class path only.

Licensed under [Apache-2.0](LICENSE), so that an agent or adapter of any license can build on it.
