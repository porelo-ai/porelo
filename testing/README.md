# testing

Fixtures shared by the modules' tests. Not published.

`src/keyring-test/java` is compiled as test code by `vault`, `apps/app` and `host`, which register the
keyring leak guard through JUnit autodetection. Keeping the source here avoids a dependency from
this module back to `vault`, whose tests already depend on this module. The guard's own test,
`KeyringLeakGuardTest`, lies in `vault` and runs once; it also holds that each of the three modules
registers the guard.

The guard sets `porelo.keyring.prefix` to `porelo-test-<pid>` unless already configured and watches
only that JVM's prefix, so concurrent builds and real vault unlocks keep their own cached passphrases.

`src/observer-test/java` is compiled as test code by `vault` and `supervisor`: `Recorded`, an observer that keeps every
call to another host it is told of. It builds the vault's `OAuthHttp`, so this module cannot hold it either.
