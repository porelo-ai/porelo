# Structure in detail

It is built from a Maven multi-module Java 25 project and ships as signed native binaries, with no language runtime
on the host:

- **`porelo`** — the CLI, and the only command an operator types: it starts and stops task containers, edits
  configuration, and unlocks the credential vault.

- **`porelod`** — an optional daemon that serves the same domain over a unix socket for the desktop client; nothing in
  the CLI path needs it running.

- **supervisor hook** — starts the per-container supervisor (vault broker, SSH signer, git gate, clearance hub) as the
  container is created, and reaps it once the container is gone.

- **nft hook** — loads the pre-generated nftables ruleset inside the container's network namespace before the workload
  gets to run; if it fails, the container does not start, so there is no window without egress control.

- **NFLOG reader hook** — starts the reader that turns the kernel's packet-drop records into Porelo's network audit
  trail.

## Hook linking

On x86-64 the three hooks are statically linked against musl and make no native calls, so they run under whatever the
OCI runtime hands them at container-create time. The profile `static-musl` of `hooks/pom.xml` links them so.

On aarch64 they link dynamically against glibc, as `porelo` and `porelod` do: the pinned GraalVM has no musl build of
the JDK's static libraries for aarch64. podman starts the hooks on the host, whose `libc6` brings the loader.

## Build profiles and dependencies

`-Ptools` adds `acceptance/legs`, `dist/package-check` and `ci-check` to the reactor. Ordinary product builds leave all three out.
CI uses `-Pwhole,tools` to test the product and these helpers together, and so does the local full run before a
hand-over.

In CI the unit tests run in five parts beside each other, on x86-64 and on arm64, each test in exactly one.
[The part list](https://github.com/porelo-ai/porelo/blob/main/ci-check/test-parts) gives parts 1 and 2 every module but
App, whose classes parts 3 to 5 share by a hash of their name, so a new App class needs no entry. `UnitTestParts`, which
the workflow runs, refuses a module or class in no part or in two, and an entry for a class that is gone. A part installs
this checkout without tests first, then runs, here for part 1 and an App part:

```sh
PARTS=ci-check/src/test/java/org/fuin/porelo/ci/UnitTestParts.java
java $PARTS prepare
./mvnw -B -s settings.xml -Pwhole,tools -pl "$(java $PARTS modules 1)" verify
./mvnw -B -s settings.xml -Pwhole,tools -pl apps/app verify -Dsurefire.includesFile="$PWD/target/test-parts/3.includes"
```

The code style, the compatibility report, the commit messages, the FFM check and the deploy dry run are asked once, in
the job `Build and checks`.

`-Pdocuments` skips every module's tests but those of `docs-check`, where every test that reads a page lives; the
shared rules workflow runs `-Pdocuments,tools test` after the document checks of the root's `validate`.

`-Pwhole` runs the tests tagged `slow` as well, which a build without it leaves out: the whole suite before a
hand-over and CI turn it on, and a run of only the touched modules (`-pl <changed> -amd`) leaves it off. A change in
`organization/` names it, and so do the [native builds](build.md#native-binaries) and
[package builds](build.md#packages) when their tests are to count. The tests
tagged `probe` need what neither CI nor a hand-over's machine has: a rootless podman with a local `ubuntu:24.04` image,
the network, a second account on the machine, or a TCP listener outside it. Every run leaves them out, the whole
suite included; `-Pprobes` takes them in, alone and never beside the profile `whole`, on a test machine and one
class at a time (`-Pprobes -pl <module> -Dtest=<class>`). A probe whose need is missing fails and names it.
`PORELO_TEST_AS_OTHER` names how a command runs as the second account, and `porelo.test.transport.fence.address`,
`.port` and `.name` the outside listener.
The tests tagged `memory-limit` drive a process into its memory limit and have the kernel kill it, which on a desktop
raises an alarm: every run leaves them out, and the Build and a run on a test machine take them in with
`-Dporelo.tests.limits.excluded=none`.

Requires JDK 25 or later. Byte Buddy is pinned to 1.17.8 via `org.fuin:bom`,
because earlier versions reject class-file major version 69.

The FFM and CPU checks live in [build/](https://github.com/porelo-ai/porelo/blob/main/build/README.md),
built and published with Porelo at `porelo.version`. Each profile that enables a check declares it as an
exec plugin dependency, so the reactor builds it before the module it checks.

`porelo-machines`, `porelo-release` and the package check's `porelo-json` stay in
[porelo-buildtools](https://github.com/porelo-ai/porelo-buildtools), taken from Maven Central at the root
pom's `porelo.buildtools.version`; the package check itself lives in `dist/package-check`. The build tools'
snapshots come from the Central snapshot repository that `settings.xml` names, so pass `-s settings.xml`
as CI does unless your own settings name it too.

### Native binaries

The native outputs are `apps/app/target/porelo`, `daemon/target/porelod` and three hook binaries
in `hooks/target/`.

The static musl hooks of x86-64 require a cross-toolchain; on aarch64 none is needed.

`exec:exec@machines` with `-Dmachines.args=musl` runs the installer the build tools carry, the same one a test machine's snapshot runs, with both downloads
checked against their digests. It installs to `x86_64-linux-musl-native` in the account's local `opt` folder (`MUSL_PREFIX` in the
environment moves it; tell the build with `-Dmusl.home=...`). Nothing needs to be added to `PATH`.

### Dynamic binaries

`porelo` and `porelod` are dynamically linked, and deliberately so: they use the
Foreign Function & Memory API, and `Linker.defaultLookup()` dlopens `libc.so.6`,
which a static image cannot do.

### CPU

Every image is built for the baseline every CPU of its architecture has: `-march=${porelo.native.march}` in the root
POM's native build arguments, a property `porelo-parent` sets by the machine that builds.

| Architecture | `-march` | Baseline | Features the image may require |
|---|---|---|---|
| x86-64 | `x86-64` | x86-64 v1 | `[CX8, CMOV, FXSR, MMX, SSE, SSE2]` |
| aarch64 | `armv8-a` | ARMv8.0-A | `[ASIMD, FP]` |

native-image's default is newer: on x86-64 the build host's generation - v3 on any recent machine - and on aarch64
`armv8.1-a`. Such a binary refuses to start on an older CPU or on a virtual machine that hides AVX2, which an operator
learns only by running it.

Each image carries the list of CPU features it checks for at startup. `porelo-cpu-check` reads that list in `package`,
right after the images are built, takes the architecture from the image's ELF header, and fails unless the list is
exactly that architecture's - in either direction, since a list that changed means the target changed. An image for
another architecture, or a file that is no ELF file, fails too. A native profile turns it on and names its images in
`porelo.cpu.images`; an image not named there is not checked.

### GraalVM validation

It also reads which GraalVM built each image, from the `com.oracle.svm.core.VM` string the image carries, and fails
for GraalVM CE 25.1 up to but not including 25.6: their Base64 decoder writes past its buffer on a malformed string
ending in an extra `=` (CVE-2026-114938). An image whose builder it cannot read is refused too.

### FFM metadata

Panama downcalls are not discovered by native-image's static analysis. An unregistered one is not a
build error, it is a `MissingForeignRegistrationError` at runtime in the shipped binary, so the
registrations are generated from a test run rather than maintained by hand.

The check is `porelo-ffm-check`, the exec plugin's dependency, and CI runs it. With `-Dporelo.ffm.update=true` it
writes what the run found into `reachability-metadata.json`, which is kept beside the code that makes the downcall.

### Native tests of the libraries

A library whose types or resources are reached dynamically ships its metadata in its own jar, under
`META-INF/native-image/org.fuin.porelo/<artifactId>/`, and proves it with a native test of its own: a class named
`Native*Test` that runs on the JVM with the module's other tests and, with `-Pnative-test`, in an image built from the
module's test class path alone, so no other module's hints can cover a gap. A module turns its image on with
`porelo.native.test.skip` set to `false`; CI deals those modules out to two jobs with `ci/native-test-modules.sh`, which
reads them off the poms, and Publish waits for both. They and the FFM check run on x86-64 alone: all read what the
shared sources register.

A missing reflection or resource registration in the packages `porelo.native.test.exact` names ends the image
(`--exact-reachability-metadata`, `-XX:MissingRegistrationReportingMode=Exit`), but for `ClassLoader.getResources`,
which finds nothing instead; a module whose library makes the
dynamic access for it, such as picocli or dbus-java, adds that library's package. A missing FFM downcall registration
is thrown into the code as `MissingForeignRegistrationError` instead, so the test checks the call's result.

The entries are recorded with the tracing agent (`-Pnative-test -Dagent=true -Dporelo.native.test.skip=true
-Dtest=<classes> test`, output under `target/native/agent-output/test/`) and kept to what the module's own code
reaches. Every run of a native test starts with `clean`, since the image takes every test id left in `target/`.

A resource read under a compile-time constant name is found by the builder without an entry, so no native test fails
for its absence; a JVM test holds such an entry in the jar's metadata instead, as `DaemonDocumentMetadataTest` does.

### Packages

Produces a `.deb` and an `.rpm` for Porelo itself, in `dist/dist-deb/target` and
`dist/dist-rpm/target`, those of `porelo-client` in `dist/dist-client/target`, plus test agent packages under `agents/*/target`.
Shipped agents build their packages in their own repositories.

**`verify`, not `package`.** Both packagers are bound to `verify`, because
native-image binds to `package` and a plugin inherited from a parent runs before
the module's own — so at `package` time the binary does not exist yet. Running
`-Pnative,dist package` therefore rebuilds every binary and produces no packages
at all, or worse, leaves an older package in place beside a newer binary.

The `porelo` package installs:

| Path | Contents |
|---|---|
| `/usr/bin/porelo`, `/usr/bin/porelod` | the two dynamically linked binaries |
| `/usr/libexec/porelo/hooks/` | the three hook binaries |

### Third-party notices

The build generates `THIRD-PARTY-NOTICES` from the shipped executables' third-party runtime jars, the CycloneDX bill
and GraalVM's notices, installed at `/usr/share/doc/porelo/THIRD-PARTY-NOTICES` in the `.deb` and as `%license` at
`/usr/share/licenses/porelo/THIRD-PARTY-NOTICES` in the `.rpm`.

### Per-account setup

The package registers no hooks. Podman reads OCI hook descriptors per user, so each
operator runs `porelo setup` once; that writes the descriptors into
`$XDG_CONFIG_HOME/containers` and points podman at them. Nothing in the package touches
a system-wide podman configuration.

### Agent packages

Agents are not part of it. They ship as separate `porelo-agent-*` packages that
depend on `porelo` and install as `/usr/libexec/porelo/adapters/<name>/adapter`, one directory per
adapter, which `porelo` looks in at runtime and asks to describe itself - see [the agent guide](https://github.com/porelo-ai/porelo/blob/main/agents/README.md).

### Snapshot versions

A snapshot build produces `0.1.0~SNAPSHOT`, with a tilde, because both dpkg and
rpm sort `~` below everything; left as `-SNAPSHOT` it would sort *above* the
release and neither apt nor dnf would upgrade from it.

### Package validation

`./mvnw -s settings.xml -Ptools -pl dist/package-check compile exec:java@package-check`, run after
`./mvnw install` and `-Pdist verify`, runs the package check from the root. It compares the deb and the rpm against each other — they declare their contents
in two different plugin syntaxes in two different modules, so they can drift —
and then installs both, plus an agent package, in clean Ubuntu and Fedora
containers to confirm the dependencies resolve and `porelo setup` finds the
packaged hooks. It also fails if a package is older than the binary it carries,
which is the `package`-instead-of-`verify` mistake above.

### Packages for arm64

The Build makes them on a hosted arm64 runner, in the job `arm64`: the native binaries, the packages, the check of
what the binaries link, and the package check, which installs and starts them in arm64 containers. No acceptance leg
runs on arm64. `PackageArchitectureTest` in `dist/dist-check` holds each package to the architecture of the executables
in it. The unit tests run on arm64 in the same five parts: a release is published only when they pass, and where one
fails a snapshot is still published while the run turns red.

`Packages to publish` takes the arm64 packages beside its own and passes only when both are there in one version, so a
version is published for both architectures or for none. The uploads are single files, one after another: a snapshot
whose upload breaks off can stand for one architecture until the next run publishes both. The bill of materials of the
arm64 packages is published as `porelo-arm64.cdx.json`; inside each package its name is `porelo.cdx.json`.

### Finishing a release that broke off

Four jobs publish, one after another: `Packages to publish` builds and checks everything and keeps it as an artifact,
`Publish the jars` sends the jars to Maven Central, `Publish` uploads the packages, and `Published packages are indexed`
waits until the indexes list them.

**A release whose upload broke off is finished with "Re-run failed jobs"** on its run. It takes the artifact of the
first attempt, uploads only the files that are still missing, and leaves Maven Central out once the jars arrived there.
Four things to know:

- **"Re-run all jobs" does not finish it.** Once Maven Central holds one of the artifacts at that version, it is refused
  before anything is built, and the refusal names the artifacts. Before that it builds the packages anew with other
  bytes, and a published file with other bytes is refused, before anything reaches Maven Central. That refusal names the
  file. "Re-run failed jobs" does not ask Maven Central again once `Packages to publish` passed.
- **It works for 30 days**, as long as a run can be repeated and its artifact is kept. After that the release is
  finished by a new version.
- **A release that is there whole leaves nothing to upload.** The rerun compares the bytes, uploads nothing and asks
  the indexes again. A new build of a published version is refused.
- **Where `Publish the jars` broke off, look into Maven Central's portal first.** The rerun submits a second deployment,
  and a deployment waits there until a person publishes it. Where the first one arrived, drop it before the second is
  published.

The bills of materials and `porelo-setup-latest.sh` move with each release. They go up before the last file that carries
the version, so a rerun uploads them again as long as the release is not whole. Where the index lists a newer version,
an older release that is finished later leaves them alone.

### Package-check cache

With `PORELO_PACKAGE_CHECK_CACHE` naming a directory, the check keeps there, per image, the package lists of the last
update that worked and the packages its last install fetched. An `apt-get update` that fails, or a dnf install that
cannot fetch, then installs from what is kept and says so on a `CACHED:` line; with nothing kept it fails.
CI keeps that directory in the Actions cache, one entry a day.

### Machine installation and acceptance legs

`deploy` builds the packages CI would publish and installs them on the named machine. The command lives in this
tree's `acceptance/legs`, which knows where its modules leave the packages; `--vm` and `--key` default
to `PORELO_VM` and `PORELO_VM_KEY`. `--account` installs into one account only. Any other `porelo-machines` command runs as
`./mvnw -s settings.xml -N exec:exec@machines -Dmachines.args='<command> <options>'`, in a JVM of its
own, and that is how the workflows here run a leg, a sweep and the pinned GraalVM.

#### Acceptance legs

**A leg** rents a machine booted from a snapshot, builds the product there and runs the acceptance
suite. Its features run under eight accounts beside each other (`--accounts 8`), the long ones (`@long`)
first, and what touches the whole machine (`@restart`) runs alone afterwards. A suite invocation can select whole
feature files with `-Dporelo.acceptance.part=i/n`: paths are sorted, long files first, and dealt to the `n` parts in
turn. Each file runs in one part; an absent or empty value runs all files. The largest features are split into
files of two to four scenarios to share the work across accounts and parts.

In the workflow the job `Native build` rents one machine per system, builds there and hands the binaries on, and the
leg takes them with `--built <directory>`. `--machines 4` then shares the features out over four machines beside each
other and runs `@restart` on a fifth; one part's failure ends the others. Each output line opens with its part, such as
`[features-2-of-4]`, and each part's timeline lies in a folder of that name. `PassCoverageTest` fails on a scenario that
no pass takes. The unit tests of the modules the suite needs are left out: the `Unit tests` jobs run them on the same
commit, and a leg run by hand has no such job beside it. Every image comes through a pull-through cache on
the machine, so no account waits on Docker Hub. Before ordinary features, the leg runs
[the host-services listener script](https://github.com/porelo-ai/porelo/blob/main/acceptance/suite/src/test/host-services/listener.sh)
with `up` through its root SSH connection.

It prepares a TLS listener on exactly `127.0.0.1:443` for
`forge.host-service.test`, answering `GET /` with `host-service-ok`. A fresh CA's public certificate is readable
at `/var/tmp/porelo-host-services/ca.pem`; its signing key is deleted before the listener starts, and private
material stays root-only under `/root/porelo-host-services`. Preparation refuses an occupied port or leftovers.
Only a successfully prepared suite runner gets `PORELO_ACCEPTANCE_HOST_SERVICES`. The leg calls `down` afterwards,
also when the suite fails; a failed stop is reported and retains the files for cleanup.

Restart scenarios run last,
with one account too, so they cannot remove the transient listener before the host-services feature uses it.

A direct invocation of the suite needs the same root preparation and cleanup on its VM before setting that variable.

After its scenarios a leg prints what the cache served. On the run of 2026-10-02 both legs printed 20 manifests and
20 blobs, `ubuntu` and `alpine`. A leg takes 15-20 minutes, against 26 when the scenarios ran one after another.

#### Message filter provisioning

**Every account gets the message filter before its first scenario.** The acceptance kit downloads the newest
snapshot of the `porelo-message-sluice-filter` package from Artifactory over https, a `.deb` where `dpkg-deb` is
installed and an `.rpm` where `rpm2cpio` and `cpio` are, checks the sha256 Artifactory names for it and places the
filter in the account's `$XDG_DATA_HOME/porelo/adapters/`, where Porelo finds a filter as an adapter, never machine-wide; the machine needs `curl` too. Without
it, the run fails at its first scenario naming the filter. `PORELO_ACCEPTANCE_FILTER` and
`PORELO_ACCEPTANCE_FILTER_SHA256` install a filter executable on the machine instead. The snapshot and the override
are described in the [kit's README](https://github.com/porelo-ai/porelo/blob/main/acceptance/kit/README.md#the-message-filter-in-every-account).

#### Workflow cancellation

**The legs start beside the unit tests.** A failed unit test in one of the x86-64 parts cancels the run; each leg's cleanup
still deletes its rented machine, and nothing is published. Measured on 2026-10-02 with a deliberately red test:
the unit test failed after a minute, both legs were cancelled 30 seconds later, and each deleted its one server.
A failed unit test on arm64 cancels nothing: it stops a release, and a snapshot is published all the same.
`Publish the jars` builds the jars once, in the step that publishes them, and runs no unit test again.

### Testing a package upgrade in one account

The package upgrade feature is one real-machine scenario, run alone in a disposable account.
It is skipped, saying why, while no published predecessor speaks HTTP: the old daemon would answer none of its calls.
Allow roughly ten minutes on a warm VM; that is an estimate until its first run. It never reboots the machine or
installs machine-wide packages.

It replaces that account's CLI, daemon and hooks, stops and starts its own transient
daemon, and removes only its recorded tasks. It uses the kit's one SSH connection, a test vault, a local TLS fake
provider, a queue transport that always defers delivery, and the installed MCP helper. Nothing calls a paid provider.

1. Prepare a dedicated, unprivileged account on a Debian or Ubuntu VM using the normal
   [machine preparation](running.md#preparing-a-machine) and `deploy --account` path above. An administrator must already have installed podman 5 or later, nftables, rootless
   uid/gid mappings, the kernel-keyring library, systemd user services, `python3` (the scenario's driver runs on
   the VM), OpenSSL and `dpkg-deb`, and enabled lingering.

   The account's login PATH must find the `porelo` the deploy places in its own bin directory.
   The scenario refuses existing containers,
   registered projects, custom TLS trust, nonstandard XDG roots, or `~/target/porelo-upgrade` leftovers. Keep the account
   exclusive for the run. Neither package installation in the scenario requires root; missing machine prerequisites
   must be prepared by the administrator, never by an invented privilege inside the scenario.

2. Stage the input files on that VM and set the following environment variables on the machine running Maven.
   Paths must be absolute VM paths to regular files, with no symlink. Obtain the
   baseline from a published predecessor package and take its digest from the publication's
   recorded metadata. Pick a recent predecessor that already supports the stub's sessions, routes and task MCP.

   The baseline must itself emit `porelo-porelo-kept`; a candidate container renamed to it is refused by the setup.
   The candidate is the `.deb` built from the checkout under test, the same payload `deploy --account` extracts.
   The two versions and digests are checked before the first install and printed in the scenario report.

   | Variable | Value |
   |---|---|
   | `PORELO_ACCEPTANCE_HOST` | VM address reachable by SSH; `127.0.0.1` when Maven runs on the VM itself |
   | `PORELO_ACCEPTANCE_UPGRADE_USER` | Dedicated VM login, also passed as the suite's user |
   | `PORELO_ACCEPTANCE_KEY` | SSH authentication material, supplied as for other acceptance runs |
   | `PORELO_ACCEPTANCE_BASELINE` | Absolute VM path to the published predecessor `.deb` |
   | `PORELO_ACCEPTANCE_BASELINE_VERSION` | Its exact `dpkg-deb -f FILE Version` value |
   | `PORELO_ACCEPTANCE_BASELINE_SHA256` | Its recorded SHA-256 |
   | `PORELO_ACCEPTANCE_CANDIDATE` | Absolute VM path to this build's `.deb` |
   | `PORELO_ACCEPTANCE_CANDIDATE_VERSION` | Its exact package version |
   | `PORELO_ACCEPTANCE_CANDIDATE_SHA256` | Its SHA-256 |
   | `PORELO_ACCEPTANCE_STUB_BASELINE`, `PORELO_ACCEPTANCE_STUB_BASELINE_SHA256` | VM path and digest of the stub agent built against the predecessor's agent API; installed with the predecessor |
   | `PORELO_ACCEPTANCE_STUB_CANDIDATE`, `PORELO_ACCEPTANCE_STUB_CANDIDATE_SHA256` | VM path and digest of the stub agent built against this build's agent API; installed with the candidate |
   | `PORELO_ACCEPTANCE_MCP`, `PORELO_ACCEPTANCE_MCP_SHA256` | VM path and digest of the `porelo-mcp` native executable |
   | `PORELO_ACCEPTANCE_FILTER`, `PORELO_ACCEPTANCE_FILTER_SHA256` | VM path and digest of `porelo-message-sluice-filter`; the kit installs the same file into the suite's account in place of the newest snapshot |

   The helper files are installed explicitly into the account. The provider and transport fixtures are written by
   the scenario, with a fresh TLS certificate trusted only by this account. The suite supplies
   `PORELO_ACCEPTANCE_FAKE_CREDENTIAL=sk-porelo-acceptance-not-a-real-key`; no real credential is needed.

3. Run this command from the candidate checkout, with JDK 25 and the variables above.

   ```sh
   ./mvnw -B -s settings.xml -o -pl acceptance/suite -am verify \
     -Dit.test=AcceptanceIT -Dfailsafe.failIfNoSpecifiedTests=false \
     -Dporelo.acceptance.host="$PORELO_ACCEPTANCE_HOST" \
     -Dporelo.acceptance.user="$PORELO_ACCEPTANCE_UPGRADE_USER" \
     -Dcucumber.filter.tags=@upgrade \
     -Dcucumber.glue=org.fuin.porelo.acceptance \
     -Dcucumber.features=classpath:org/fuin/porelo/acceptance/task/task-package-upgrade.feature
   ```

   Named features run once, inside `AcceptanceIT`: the suite's pom keeps failsafe from also finding the cucumber
   engine on its own, so its summary counts the scenarios run.

   Expected: one passing scenario, no undefined steps. The old task's id, name, initial start time, helpers, gate,
   attach, mailbox and route survive the package replacement and the separate daemon restart. A fresh clearance
   event reaches the daemon's restored subscription; MCP resumes only the old parent's child. Stop and resume by
   logical name retains the sentinel, original session input, signed queued mail and route token. New containers
   are `porelo-fresh` and `porelo-upgrade_fresh`. Those last assertions require the candidate's name allocator.
   Selecting `AcceptanceIT` keeps the kit's separate `MachineIT` connection probe out of this run; all scenario
   channels share the one SSH connection.

4. Inspect the scenario report and the account after the run. Successful cleanup
   removes its task containers, fixture service, TLS trust and staging directory; the kit removes its projects and
   test vault and restores the account's daemon if it had been running. The account remains on the candidate. A
   failed cleanup fails the run and names the survivor; retain the report and inspect that account before retrying.

   This feature has `@upgrade @isolated`, without `@slow` or `@restart`. The suite's default selection and ordinary CI
   legs explicitly exclude `@upgrade`; the command above selects it. A custom tag expression for an ordinary run
   should also exclude `@upgrade`. Once selected, missing inputs fail instead of skipping.

## The documentation site

The site at `https://porelo-ai.github.io` is built in the repository `porelo-ai/porelo-ai.github.io`, from this
repository's `doc/` in the order `mkdocs.yml` gives and from the other repositories' beside it. `mkdocs build
--strict` here checks this repository's pages and their links; that repository's `build/assemble.py --local
porelo=<this checkout>` shows the whole site with a change before it is pushed.
