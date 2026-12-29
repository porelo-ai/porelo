---
name: core-build
description: porelo (core) build and publishing rules. Use when building, packaging or publishing porelo.
---

# core-build

## Building

    ./mvnw -s settings.xml -Pwhole,tools clean install        # JDK 25+, the whole suite
    ./mvnw -s settings.xml -Pnative clean package        # native binaries
    ./mvnw -s settings.xml -Pnative,dist clean verify    # + .deb and .rpm

- **The tests tagged `slow` run only under `-Pwhole`**, which the whole suite before a hand-over and CI turn on; a run
  of the touched modules (`-pl <changed> -amd`) leaves them out, so **a change in `organization/` names `-Pwhole`**,
  as do the native and package builds above when their tests are to count. Only Organization Git Tree's three store
  classes carry the tag. `WholeSuiteProfileTest` in `ci-check` fails when the profile no longer runs them, another
  class is tagged, or a module chooses tests by tag of its own. **The local full run is `-Pwhole,tools`**, as the
  Build's: without `-Ptools` the build helpers and `ci-check`'s tests are left out.
- **A test lives where what it guards lives**: `apps/app` holds the tests of the command line and its areas; a rule
  over more than one module is in `architecture-tests`, a test that reads a page in `docs-check`, a test of the CI
  files or of the reactor's profiles in `ci-check`, and helpers the areas' tests share in `apps/app-test-support`.
- **No test reads the text of a workflow**: a workflow is proven by its run on GitHub, and code worth testing lives
  in a script the workflow calls, tested on real input.
- **Packaging binds to `verify`**, after native-image binds to `package`: `-Pnative,dist package` produces no package,
  or an older one beside a newer binary, which `./mvnw -Ptools -pl dist/package-check compile exec:java@package-check` catches.
- **`agent.package.skip` is on by default and each agent turns it off**, since `dist` lives in `agents/pom.xml` and
  the aggregator, `porelo-agent-api` and `porelo-agent-support` inherit it.
- **The root POM names its version as a literal `<porelo.version>`**, because `${project.version}` in a parent's
  `<dependencyManagement>` resolves against the inheriting module; an enforcer rule checks the two match.
- **An FFM downcall is not found by static analysis**: `./mvnw -s settings.xml -Pnative,ffm-check -Dagent=true
  -pl core-process,shield,vault -am verify` fails on one the tests made that is not registered, and
  `-Dporelo.ffm.update=true` records it; the changed `reachability-metadata.json` goes into the commit that adds or
  changes the downcall.
- **A library proves its own native metadata**: a `Native*Test` class, `porelo.native.test.skip` set to `false` in its
  pom, run with `./mvnw -s settings.xml -Pnative-test -pl <module> clean verify`; `doc/build-details.md` says how its
  entries are recorded and what `porelo.native.test.exact` does.
- **Two files are shell, since they run where there is no Java yet**:
  - `selinux/install-selinux-policy.sh` loads the shipped SELinux module, run once by an administrator;
  - `dist/dist-setup/target/porelo-setup.sh`, joined by the build from `dist/dist-setup/parts/`, prepares a machine
    that has nothing installed, run as root, and is also shipped in the `porelo` package at
    `/usr/share/porelo/setup/porelo-setup.sh`, where it keeps the channel the installed package came from.
- **The musl toolchain the hooks link against on x86-64 comes from the build tools**:
  `./mvnw -q -s settings.xml -N exec:exec@machines -Dmachines.args=musl`.
- **A new native image goes into its module's `porelo.cpu.images`**, or `porelo-cpu-check` never sees it; it holds
  each image to exactly the baseline `-march=${porelo.native.march}` names, `x86-64` or `armv8-a`, from porelo-parent.
- **FFM and static linking exclude each other** (`Linker.defaultLookup()` loads `libc.so.6`), so `porelo` and `porelod`
  link dynamically and the hooks, with no FFM, statically against musl on x86-64 (the profile `static-musl` of
  `hooks/pom.xml`; dynamically on aarch64, where GraalVM has no musl build); `NoForeignFunctionMemoryTest` in
  `architecture-tests` holds `wire` (with `wire-adapter`) and the hooks so, not their own `test`.
- **A CI job compiles with the pinned GraalVM**, through `.github/actions/pinned-jdk`, never `setup-graalvm` with
  `'25'`.
- **`porelo-release` is a set of commands**, called through `exec-maven-plugin`; a pin beside the CLI is a
  `porelo.release.pin.<name>.*` property moved with `--pin <name>`, and `--min-age 3d` takes a release only once aged.
- **A change that needs a new `porelo-buildtools` is two pushes in order**: `porelo-buildtools` first, this one after
  its publish, at `porelo.buildtools.version`; the agent repositories resolve this one's artifacts after its publish.
- **A contract changes in porelo-contracts**, whose build compares each with its released form; this repository takes
  the generated artifacts at `porelo.contracts.version`.

## Publishing

- **porelo's Build ignores a push that changes only `**/*.md`, `mkdocs.yml`, `doc/**`, `.github/**` or
  `porelo.yml`** (`paths-ignore` in `build.yml`), even without `[skip ci]`. A change there that needs a Build is
  dispatched, or rides on the next code push.
- **Ten artifacts reach Central: `porelo-agent-api`, `porelo-agent-support`, `porelo-wire`, `porelo-wire-adapter`, `porelo-acceptance-kit`, `porelo-bom`, `porelo-build-api`, `porelo-ecosystem-api`, `porelo-ffm-check` and `porelo-cpu-check`**, the `wire`, `wire-adapter` and `ecosystems/api` ones under Apache-2.0 and the others under GPL-3.0-or-later; the
  packages and the agents' go to Artifactory, `porelo-dist-deb` and `porelo-dist-rpm`.
- **Under `-Pcentral-sonatype-release` only `skipPublishing` counts**, default-deny in the root and off in those ten.
- **A snapshot publishes nine of them, unsigned and without sources or javadoc jars**: on the `snapshots` channel
  Publish adds `-Dgpg.skip=true -Dmaven.source.skip=true -Dmaven.javadoc.skip=true -DskipInternalPublishing=true`,
  which `porelo-ffm-check` alone reads as `skipPublishing`, since no repository resolves its snapshot, and Central validates no snapshot. A release on a `v*` tag publishes all ten, signed, with both jars.
- **Artifactory is spoken to with curl, through `.github/scripts/artifactory.sh`**: no client is downloaded into a job
  holding the token. A Debian upload needs `deb.distribution`, `deb.component` and `deb.architecture` (Annotate
  permission), or it is stored and never indexed; build-info is not published.
- **`.github/workflows/artifactory-smoke.yml` checks the upload path without building**; run it after rotating the
  token.
- **The bill a package installs is its own** (`dist-deb`'s `makeBom`, its subject `porelo-dist-deb`).
- **The published x86-64 binary is the one the Ubuntu leg tested**, fetched back with a manifest, since a hosted runner
  has no musl and a native image built on Ubuntu runs on Fedora too. The arm64 packages are built and installed in
  containers by the job `packages-arm64` on GitHub's arm64 runner, with no acceptance leg, and Publish uploads both
  architectures or neither.
- **What is published is built in one job and uploaded in others**, from its artifact: `packages`, then `jars`, then
  `deploy`, then `indexed`. `packages` runs beside the tests; `checked` holds every upload but the client's snapshot
  back until they passed, by `.github/scripts/may-publish.sh`, and a new job that checks the commit is added there. So
  "Re-run failed jobs" finishes a release that broke off, with the same bytes and without Maven Central. A file that
  moves with each release is uploaded before the last versioned one and never given to `porelo-release artifactory
  left`.
- **One commit runs green on the central forge and on a host's Forgejo, switched by forge variables, never by a branch
  in a workflow.** The legs, `proven` and the cancel of a failed commit's legs run only where `github.server_url` is
  GitHub's; `sweep.yml`, `artifactory-smoke.yml` and `delete-runs.yml` only where `PORELO_PUBLISH` is not `false`.
  Where it is `false`, `packages` and `jars` run after a passed Build alone, for `main` and version tags, with no
  package step, and `jars` deploys with the profile `PORELO_DEPLOY_PROFILE` names (refused when empty) to the registry
  `settings.xml` calls `porelo-forge`; unset on the central forge, the profile stays `central-sonatype-release`.
- **Every agent repository carries the three-job build**: build and unit tests on `ubuntu-24.04`, publish with an
  index check, and acceptance on rented `ubuntu` and `fedora` from the package repository (`agents/README.md`).
