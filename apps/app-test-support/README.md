# app-test-support - `porelo-app-test-support`

Helpers the tests of the command line and its areas share, in the areas' package `org.fuin.porelo.app`, so they reach
its package-private classes: `NoAccount`, `SocketPaths`, `TestSshAgent`, `TransportLogin`, `YamlRoundTrip` and the
JUnit extension `WatcherLeakGuard`, which registers itself through `META-INF/services` on any test class path with
extension autodetection on. An ordinary jar, taken in test scope by `apps/app`, `host` and `docs-check`; never by
`architecture-tests`, whose import it would join. Not published.
