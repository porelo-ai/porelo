# apps

The command line and the daemon's logic, as layers: the shared ground, one module per area, and `app`, which
assembles them into the `porelo` executable. A module of packaging `pom` that only groups them.

- [app-account](app-account/README.md), [app-kernel](app-kernel/README.md), [app-cli](app-cli/README.md), [app-signing](app-signing/README.md),
  [app-mailbox](app-mailbox/README.md), [app-base](app-base/README.md),
  [app-task-state](app-task-state/README.md), [app-model](app-model/README.md) - the shared ground.
- [app-export](app-export/README.md), [app-agents](app-agents/README.md), [app-identity](app-identity/README.md), [app-certify](app-certify/README.md), [app-vault](app-vault/README.md), [app-organization](app-organization/README.md), [app-messaging](app-messaging/README.md),
  [app-egress](app-egress/README.md), [app-task](app-task/README.md), [app-project](app-project/README.md),
  [app-gate](app-gate/README.md) - one area each.
- [app](app/README.md) - the executable.
- [app-test-support](app-test-support/README.md) - helpers the areas' tests share, taken in test scope only.

Which area depends on which is the table in [AGENTS.md](../AGENTS.md#areas-and-who-works-in-which).
