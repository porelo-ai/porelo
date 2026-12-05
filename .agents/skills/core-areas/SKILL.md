---
name: core-areas
description: porelo's areas: the app-* modules, their dependency boundaries, daemon methods, contract parts and file locations, and who works in which. Use before changing an app-* module, its boundaries or a daemon method.
---

# core-areas

## Areas, and who works in which

The command line and the daemon's logic are modules by area, `app-<area>`, submodules of `apps/` beside `app`, each in the package `org.fuin.porelo.app`.

| Area | Module | Daemon methods | Contract part | File locations |
|---|---|---|---|---|
| shared ground: context, paths, records | `app-base`, `app-model` | - | `10-common` | `PoreloPaths` |
| agents and providers | `app-agents` | `AgentMethods` | `40-agent` | `AgentPaths` |
| the vault, credentials, grants | `app-vault` | `VaultMethods` | `30-vault` | `VaultPaths` |
| messages and their conversation | `app-messaging` | `MessagingMethods` | `45-messaging` | `MessagingPaths` |
| egress, the shield, clearance | `app-egress` | `EgressMethods` | `25-egress` | `EgressPaths` |
| tasks | `app-task` | `TaskMethods` | `15-task` | `TaskPaths` |
| projects, backups, clearing | `app-project` | `ProjectMethods` | `20-project` | `ProjectPaths` |
| the gate and review | `app-gate` | `GateMethods` | `35-gate` | `GatePaths` |
| the organization's commands: `org`, `project member\|repository\|address\|create-repository\|show`, `setup --organization` | `app-organization` | - | - | - |
| the command line, `doctor`, `setup` | `app` | `MachineMethods` | `50-machine` | - |

- **The modules' dependencies are the boundaries**: `base` depends on no area, `model` on `base`, `organization/api`,
  `organization/access` and `organization/forge`, `agents` on `base`; `vault`, `messaging` and `egress` on `base` and `model` and not on each other
  (`egress` also on `agents`); `task` on all of those and `organization/access`; `project` on `task` and `messaging`;
  `gate` on `messaging`; `organization` on `base`, `model`, `organization/api` and `organization/access`.
- **Only `app` and `host` declare `organization/git-tree`**: they compose the program, and every area reaches the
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
- **Each area registers its daemon methods in its `<Area>Methods` and describes them in its own contract file** under
  `wire/src/main/resources/varlink/org.fuin.porelo.Tasks1/`; `InterfaceDescriptionTest` holds each to its part.
- **File locations are per area** (`context.paths().messaging().mailbox(...)`); `PoreloPaths` keeps the roots.
- **The tests stay in `app`**, which shares the package with every area.
- **`vault clear` belongs to the `vault` command group but lives in the clearing area's module**, added where the
  command line is assembled, because it reaches transports and tasks, which the vault's area does not depend on;
  `ClearedItem` and `MachineDeployKey` sit in the common part of the contract, since project and vault both answer them.
- **A forge is called only by the code that is a forge's**: in the product's main code (apps, daemon, host,
  organization, core; not hooks or test kits) no new class depends on `org.fuin.porelo.forge..`, uses `java.net.http`
  for a forge, or depends on a class that carries a forge call, and no new source file or resource holds
  `api.github.com`, `/api/v1/` or `graphql`; the existing ones are the frozen baseline of `ForgeLayeringTest`
  (`architecture-tests/src/test/resources/archunit-store`) and the list of `ForgeUrlScanTest`, both of which only shrink. The build
  tools, the planner, the ecosystem adapters and the frontend's `forge.dart` are the exceptions.
- **`host push` and `host pull` belong to the `host` command group but live in the project area's module**, added where
  the command line is assembled, because they run Git against the central forge and the vault's area starts no Git
  transfer.
- **An agent changing an area it does not own says so in the channel first**, and a change to `app-base` or
  `app-model` is always said there first.
