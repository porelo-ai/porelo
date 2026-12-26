# architecture-tests - `porelo-architecture-tests`

The rules that hold across the repository's modules, checked on their classes with ArchUnit and, where a rule is
about a string literal or a word no class file shows, on their sources. Each rule reads more than one module, so it
lives in none of them. It holds no main code, is not published, and runs in every build.

Its class path holds the daemon, which takes in the apps, their areas and everything below them, the host tool and
the hooks; `apps/app-test-support` is never on it. Every scan of the sources finds the repository's root by this
module's `pom.xml` below it, is shown to find a known hit, and refuses an empty set of sources.

`ModuleRelationsTest` also imports the support and stub modules, the organization contract, the build checks and the
acceptance kit; the `tools` profile adds the acceptance legs and package checks.

- **`ModuleRelationsTest`** - every module's main bytecode uses only its own packages and those of its direct Porelo
  pom dependencies; the explicit map matches those poms and covers every reactor module, with named exclusions and
  nonempty imports; a class of a package several modules share is owned by the module whose jar holds it. Planted
  classes prove undeclared library edges and unmapped packages fail by name.
- **`SharedPackageInfoTest`** - every `package-info` of a package several modules share declares the same
  annotations, since the class path serves whichever copy comes first
- **`HooksAndWirePomsTest`** - the hooks name porelo-wire alone of Porelo's artifacts, porelo-wire
  porelo-contracts-base alone, porelo-wire-adapter only porelo-wire and the generated contracts, profiles included, and the stub agent only what an agent may build against.
- **`AgentIsolationTest`** - no module outside `agents/` depends on or names an agent, a provider or the stub
  ecosystem.
- **`ForgeLayeringTest`** - no class depends on a forge client or calls over `java.net.http` but the named non-forge
  users; each rule is shown to fail on a planted class.
- **`ProcessStartScanTest`** - no main source file but the designated ones starts `git`, `ssh`, its key tools, `scp`,
  `sftp` or `curl`; the other starters of today are a frozen list in the test, by file, which only shrinks.
- **`SharedClassUsersTest`** - every class of a shared module (`app-account`, `app-kernel`, `app-cli`, `app-signing`,
  `app-mailbox`, `app-base`, `app-task-state`, `app-model`) is used by the main code of at least two areas, a shared module above it counting as one;
  the others of today are a frozen list, by module and class, which only shrinks. It writes the usage table of every
  class to `target/shared-class-usage.tsv`.
- **`KernelScanTest`** - no class of `app-kernel` names picocli, writes a file or starts a process.
- **`KernelDependenciesTest`** - the kernel's main bytecode depends only on named packages and value or reader
  classes, with only a field read of `AdapterDirectory.PACKAGED` exempted to keep one packaged path. Planted classes
  prove that this read is allowed while adapter type uses, constructions, calls and the agent finder stay excluded.
- **`ForgePostCallerTest`**, **`ForgeUrlScanTest`**, **`ProfileTranslationBoundaryTest`**,
  **`ScannerImportRunCallerTest`**, **`TaskPartsBranchTest`**, **`ListingPathOfflineTest`**,
  **`BackgroundPassesTest`**, **`RealAccountTest`**, **`OrganizationBoundaryTest`** - each keeps one kind of call in
  the one place that may make it.
- **`ContainerNameShapeTest`**, **`ExecNamesItsUserTest`**, **`NullMarkedPackagesTest`** - scans of the sources.
- **`NoForeignFunctionMemoryTest`** - `wire`, the modules that share its package, and the hooks use no Foreign
  Function & Memory API, since the hooks link statically against musl on x86-64.
- **`NoFollowFlagPlaceTest`** - no main source outside `core-process` writes `O_NOFOLLOW` or its value, which differs
  between x86-64 and aarch64; they take it from `NoFollowFlag`.
- **`PublishedBomTest`** - the flattened `porelo-bom` carries no publishing flag an importer would inherit.
