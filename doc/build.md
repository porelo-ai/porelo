# Structure

Build Porelo from its Maven project with JDK 25 or later.
The native build produces the CLI, daemon, and container hooks.

In detail: [Structure in detail](build-details.md).

## Building

You want to build the project and run the whole test suite. Run:

```
./mvnw -Pwhole,tools clean install
```

The reactor installs the built artifacts. `-Pwhole` includes tests tagged `slow`; `-Ptools` includes the build helpers.

### Native binaries

You want executables that run without a Java runtime on the host.

1. Set `JAVA_HOME` to the pinned GraalVM and run:

```
export JAVA_HOME=/path/to/graalvm-25
./mvnw -Pnative clean package
```

2. If the musl toolchain for the hooks is missing, install it and repeat the build:

```
./mvnw -q -s settings.xml -N exec:exec@machines -Dmachines.args=musl
```

The outputs are `apps/app/target/porelo`, `daemon/target/porelod`, and three hook binaries in `hooks/target/`.

### CPU

You want to check which machines the native binaries support.
For example, the native build above runs `porelo-cpu-check` in `package`.
It checks the baseline x86-64 v1 feature list and the GraalVM builder.

See [CPU checks](build-details.md#cpu) for the required features and refused builders.

### FFM metadata

You want to check the native registrations for Java's Foreign Function & Memory API.
Choose a command:

```
./mvnw -s settings.xml -Pnative,ffm-check -Dagent=true -pl core,shield,vault -am verify                            # verify; fails on drift
./mvnw -s settings.xml -Pnative,ffm-check -Dagent=true -pl core,shield,vault -am verify -Dporelo.ffm.update=true  # writes the registrations
```

The first checks for drift. The second writes the registrations in `reachability-metadata.json` beside the code.

### Packages

You want installable `.deb` and `.rpm` files. Run:

```
export JAVA_HOME=/path/to/graalvm-25
./mvnw -Pnative,dist clean verify
```

The Porelo packages appear in `dist/dist-deb/target` and `dist/dist-rpm/target`.
Agent packages are separate; see [the agent guide](https://github.com/porelo-ai/porelo/blob/main/agents/README.md).

To check the built packages, first run `./mvnw install` and `-Pdist verify`, then:

```
./mvnw -s settings.xml -Ptools -pl dist/package-check compile exec:java@package-check
```

The check compares the packages and installs them in clean Ubuntu and Fedora containers.
See [package behavior](build-details.md#packages) for the contents and build phases.

### Installing on a machine that stays

You want to install the build on a prepared test machine.
Choose the first command to build and deploy, or the second to use packages already built:

```
./mvnw -q -s settings.xml -Ptools -pl acceptance/legs compile exec:exec@legs -Dlegs.args="deploy --vm user@host --key <key>"
./mvnw -q -s settings.xml -Ptools -pl acceptance/legs compile exec:exec@legs -Dlegs.args="deploy --vm user@host --key <key> --skip-build"
```

The command builds the packages CI would publish and installs them on the named machine.
Use `--account` to install into one account only.
See [machine installation and acceptance legs](build-details.md#machine-installation-and-acceptance-legs) for prerequisites and scope.

### Testing a package upgrade in one account

You want to check an upgrade while preserving an existing task.
Follow the [upgrade test procedure](build-details.md#testing-a-package-upgrade-in-one-account) in a dedicated disposable account.
For example, that procedure selects `@upgrade` and expects one passing scenario with no undefined steps.

### Testing the pull request conversation on GitHub

You want to check that task comments and replies travel through a real forge.
Follow the [forge conversation procedure](build-details.md#testing-the-pull-request-conversation-on-github).
The `@github` example creates a private scratch repository, reads the released replies back, and deletes the repository.

For Forgejo, use the [Forgejo procedure](build-details.md#forgejo-conversation-testing), which selects `@forgejo`.

## The documentation site

You want to check a documentation change before publishing it.
Run `mkdocs build --strict` in this checkout to check the pages and links.
For the assembled site, run `build/assemble.py --local porelo=<this checkout>` in the site repository, `porelo-ai/porelo-ai.github.io`.

The assembled site uses this repository's `doc/` and the order in `mkdocs.yml`.
See [site assembly](build-details.md#the-documentation-site).
