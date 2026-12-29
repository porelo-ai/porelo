# dist

The packages Porelo is shipped in, and the script that prepares a machine for them. A module of packaging `pom` that
only groups them.

Both `porelo` packages carry generated `THIRD-PARTY-NOTICES` with the third-party jars' full license texts and the
GraalVM runtime's notices.

- [dist-client](dist-client/README.md) - the `.deb` and the `.rpm` of `porelo-client`, which both `porelo` packages require.
- [dist-deb](dist-deb/README.md) - the `.deb`.
- [dist-rpm](dist-rpm/README.md) - the `.rpm`.
- [dist-check](dist-check/README.md) - checks the packages and the native programs the build wrote.
- [package-check](package-check/README.md) - checks the `.deb` and the `.rpm` against each other and against a real install. Included only with `-Ptools`.
- [dist-setup](dist-setup/README.md) - joins the setup script, which prepares a machine that has nothing installed, run
  as root. Both packages carry it at `/usr/share/porelo/setup/porelo-setup.sh`, and Publish uploads it beside them.
