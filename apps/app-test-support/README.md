# app-test-support - `porelo-app-test-support`

Helpers the tests of the command line and its areas share, in the package `org.fuin.porelo.app.testsupport`:
`NoAccount`, `RulesLoadedAsPrepared`, `SocketPaths`, `TestSshAgent`, `TransportLogin`, `YamlRoundTrip` and the
JUnit extensions `NetworkServicesStandIn`, which stands in for the program a task start runs as the task's resolver and
proxy, and `WatcherLeakGuard`; both register themselves through `META-INF/services` on any test class path with extension
autodetection on. An ordinary jar, taken in test scope by `apps/app`, `daemon`, `host` and `docs-check`;
never by `architecture-tests`, whose import it would join. Not published.
