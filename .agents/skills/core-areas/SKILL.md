---
name: core-areas
description: porelo's areas: the app-* modules, their dependency boundaries, daemon methods, contract parts and file locations, and who works in which. Use before changing an app-* module, its boundaries or a daemon method.
---

# core-areas

## Areas, and who works in which

The command line and the daemon's logic are modules by area, `app-<area>`, submodules of `apps/` beside `app`, each in its own package `org.fuin.porelo.app.<area>` (`app-test-support` in
`org.fuin.porelo.app.testsupport`, `app-task-state` in `org.fuin.porelo.app.taskstate`); `app` keeps
`org.fuin.porelo.app`. Below the areas lie the shared modules, from the bottom: `app-account` (what a command needs
of its account without a container runtime: settings, names, file locks, input, the vault's connection, the proposal of a
project from a checkout), `app-kernel` (the
paths and the values two or more areas pass; it names no picocli, writes no file and starts no process), `app-cli` (error
lines, version, console text), `app-signing` (signature checks, the pinned host key, the signing shim), `app-mailbox` (a
task's mailbox, the installed transports and filters), `app-base` (the context, the vault session, credentials), `app-task-state` (the task runner, reservations, identities, history and task records) and `app-model` (what
tasks, projects and their records are).

| Area | Module | Daemon methods | Contract part | File locations |
|---|---|---|---|---|
| shared ground: paths, context, task state, records | `app-account`, `app-kernel`, `app-cli`, `app-signing`, `app-mailbox`, `app-base`, `app-task-state`, `app-model` | - | `10-common` | `PoreloPaths` |
| agents and providers | `app-agents` | `AgentMethods` | `40-agent` | `AgentPaths` |
| sending task records to collectors | `app-export` | - | - | `ExportSettings`, `ExportPositions` |
| a person's identity: `identity`, `credentials trust-host` | `app-identity` | - | - | - |
| certifying a task's key with the person's agent, here or for a host | `app-certify` | - | - | - |
| the vault, credentials, grants | `app-vault` | `VaultMethods` | `30-vault` | `VaultPaths` |
| messages and their conversation | `app-messaging` | `MessagingMethods` | `45-messaging` | `MessagingPaths` |
| egress, the shield, clearance | `app-egress` | `EgressMethods` | `25-egress` | `EgressPaths` |
| tasks | `app-task` | `TaskMethods` | `15-task` (the core) to `19-task-care`, one part per function | `TaskPaths` |
| projects, backups, clearing | `app-project` | `ProjectMethods` | `20-project` | `ProjectPaths` |
| the gate and review | `app-gate` | `GateMethods` | `35-gate` | `GatePaths` |
| the organization's commands: `org`, `project member\|repository\|address\|create-repository\|show`, `setup --organization` | `app-organization` | - | - | - |
| the command line, `doctor`, `setup` | `app` | `MachineMethods` | `50-machine` | - |

- **The modules' dependencies are the boundaries**, each declared in the module's `pom.xml`: `account` depends on no
  app module and on none of the runtime, shield, gate, supervisor and agent modules; `kernel` and `signing` on `account` only;
  `cli` and `mailbox` on `kernel` only; `base` on `account` and `kernel`; `task-state` on `base`,
  `cli`, `signing`, `mailbox`, `account` and `kernel`; every area and `model` on `account` and `kernel` and, as it uses them, on `cli`, `signing`,
  `mailbox` and `task-state` (only the areas that act on tasks name `task-state`: `model`, `gate`, `messaging`,
  `project`, `task`, `egress`). Among the areas, `base` depends on none;
  `export` on `base` alone;
  `model` on `base`, `organization/api`, `organization/access` and
  `organization/forge`; `agents` on `base`; `identity` on `base`, `model`,
  `organization/api` and `organization/access`; `vault` on `base`, `model`, `identity` and `organization/api`; `messaging` on `base` and `model`; `egress` on `base`, `model` and `agents`; `certify` on `account` and `identity`; `task` on `base`,
  `model`, `agents`, `export`, `identity`, `certify`, `vault`, `messaging`, `egress`, `organization/api` and `organization/access`; `project` on `base`, `model`, `agents`,
  `identity`, `vault`, `messaging` and `task`; `gate` on `base`, `model` and `messaging`; `organization` on `base`, `model`, `messaging`,
  `organization/api` and `organization/access`; `test-support` on `kernel`, `base` and `organization`
  (and, outside the areas, `testing`, `core-process`, `runtime` and `shield`); `app` on every one.
  `vault`, `messaging` and `egress` do not depend on each other. Each module also names Porelo modules outside `apps/`
  (`core`, `core-file`, `core-process`, `wire`, `wire-adapter`, `task-records`, `host-files`, `runtime`, `shield`, the vault, the gate, the supervisor, the containers, the agent API), which are no area.
  `AreaLayersTest` holds these as layers, with no exception, and every class under `org.fuin.porelo.app` sits in one.
- **No area class has a public instance field that is not final** (`MutableFieldsTest`): a seam a test replaces stays
  package-private, set from a test in the class's own package or through a constructor parameter or a factory.
- **A member that replaces a check stays package-private** (`SealedSeamsTest` lists them): one that takes a reader of
  file owners, a program check, a receiver of a secret, the adapters' descriptions or an offered credential, or that
  is there for tests. A test that needs one lives in its class's package or calls a test helper there; main code of
  another area gets an entry that runs the real checks and takes no seam (`HostForgeTokenCommand.forGathering`,
  `HostCentral.published`, `FollowCredential.openForOrganization`).
- **A package-private method of a class that can be subclassed becomes public only when main code of another area
  calls it**; a test that calls or overrides it lives in its class's package.
- **`app-test-support` is held by its own `TestSupportBoundariesTest`** to the packages its `pom.xml` declares and
  to no public mutable field, since `architecture-tests` cannot load its classes.
- **Only `app` declares `organization/git-tree`**: it composes the program, and every area reaches the
  organization's adapter through `organization/access` (`OrganizationKeeping.found()`, exactly one adapter, checked at
  start). `CompositionBoundaryTest` holds that list and the classes of the adapter no area names.
- **The central forge's directory and a host's read keys are asked through `organization/forge`**: it implements
  `ForgeDirectory` and `ForgeReadKeys` (in `organization/api`) over the forge adapter's Directory, Review and Admin
  interfaces, and `model`'s `ForgeServices` finds the installed adapter that covers a forge's address. No area builds
  an HTTP request for a forge's directory or keys.
- **A test that reads more than one module lives in `architecture-tests`, and one that reads a page in `docs-check`**,
  each one level below the root; a scan there finds the root with `RepositoryFiles.root()`, which refuses a folder
  without `architecture-tests/pom.xml` below it, since a scan of the wrong folder finds nothing and passes. `porelo-release check-readmes` holds every
  module's `README.md`; the documentation site shows `doc/` only, so a README is read in the repository.
- **Each area answers its daemon calls in its `<Area>Methods`, which implements the server interface generated from
  its part of the daemon's contract** in porelo-contracts; a call is changed there first, never here.
- **File locations are per area** (`context.paths().messaging().mailbox(...)`); `PoreloPaths` keeps the roots,
  and `AccountPaths` in `app-account` is its part without tasks, agents, gate and egress.
- **A command of the organization or of a person's identity takes `AccountContext`**, the part of `PoreloContext` that
  names no runtime, agent or gate.
- **The tests stay in `app`, each in the package of the area whose code it reaches most**; a test that sets a seam takes
  its class's package, and what a test reaches in another package becomes public with a Javadoc saying so.
- **`vault clear` belongs to the `vault` command group but lives in the clearing area's module**, added where the
  command line is assembled, because it reaches transports and tasks, which the vault's area does not depend on;
  `ClearedItem` and `MachineDeployKey` sit in the common part of the contract, since project and vault both answer them.
- **A forge is called only by the code that is a forge's**: in the daemon's main code (apps, daemon, organization, core;
  not the host tool, whose `LocalForge` `HostForgeBoundaryTest` holds, the hooks or test kits) no class depends on
  `org.fuin.porelo.forge..` or uses `java.net.http` but the non-forge users `ForgeLayeringTest` names, and no new source
  file or resource holds `api.github.com`, `/api/v1/` or `graphql` beyond the list of `ForgeUrlScanTest`, which only
  shrinks. The build tools, the planner, the ecosystem adapters and the frontend's `forge.dart` are the exceptions.
- **Only the designated files start `git`, `ssh`, its key tools, `scp`, `sftp` or `curl`** (the gate, the mirror, the
  transport, the organization's Git adapter, the host program's classes); every other starter is a frozen exception
  in `ProcessStartScanTest`, by file, and that list only shrinks. The scan follows a program name held in a constant
  that another class declares (not private) and a file reads qualified or by static import.
- **`host push` and `host pull` belong to the `host` command group but live in the project area's module**, added where
  the command line is assembled, because they run Git against the central forge and the vault's area starts no Git
  transfer.
- **An agent changing an area it does not own says so in the channel first**, and a change to `app-kernel`, which
  every app module compiles against, is always said there first.
- **A class of a shared module that fewer than two areas use lives in the one area that uses it**, or in `app` when
  none does (`SharedClassUsersTest`, a source scan with a frozen list that only shrinks); `KernelScanTest` and
  `KernelDependenciesTest` keep `app-kernel` free of picocli, file writes and process starts, the second on the
  bytecode against an allowlist of named packages and classes.
