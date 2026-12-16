# organization/forge

The central forge's directory and a host's read keys, asked through an installed forge adapter and answered in the
organization's own terms: `AdapterForgeDirectory` is the [api](../api/README.md)'s `ForgeDirectory` (the keys a login
lists, who owns an organisation, whose a token is, how far it reaches) and `AdapterForgeReadKeys` is its `ForgeReadKeys`
(a deploy key added only read-only, and removed only as the host's own). It speaks the directory and administration
contracts of [build-api](../../builds/api/README.md) and the review contract's `Account`, described in
[build readers](../../doc/build-readers.md); the adapters that serve them live in
[porelo-adapters](https://github.com/porelo-ai/porelo-adapters). A started adapter lives for one question and is
ended after it; the token is lent in the call and is in no argument, message or log line. It needs `api`, `build-api`,
`wire` and `wire-adapter`, and names no adapter.
