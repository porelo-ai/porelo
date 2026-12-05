# api

The contract between Porelo and an ecosystem adapter, published as `porelo-ecosystem-api`: the interface an adapter implements, the server it runs and the client Porelo uses, over the describe `org.fuin.porelo.Adapter1` and the service `org.fuin.porelo.Ecosystem4`. Its `detect` says what an adapter recognizes of its tool in a directory, its `resolve` looks up, when a project file is made, the exact versions of what that asks, and its `configure` answers the settings files that tool needs in a task. An adapter describes the services it offers and the functions it serves; one that lacks `detect` or `configure`, or names a contract version other than the one Porelo speaks, is refused by name. It starts one adapter from the chosen environment (the search path, the account, its home, locale and user bus), so nothing else of the caller's reaches it, and one for `resolve` alone with the person's proxy settings and nothing else. Its discovery lists installed executables, keeping the first directory's copy per name and reporting failed descriptions alongside accepted adapters. It reads no build file.

Licensed under [Apache-2.0](LICENSE), unlike most of this repository, so an adapter of any license can build against it; it depends on nothing under the GPL or the LGPL alone.

See [writing an ecosystem adapter](../../doc/ecosystem-adapters.md).
