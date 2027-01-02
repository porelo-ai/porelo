# Ways of working

A way of working combines three choices: a [security class](security.md) (what may leave a task's container), a
model provider (which still receives prompts regardless of class), and a Git destination (`upstream` in
`project.yml`, either the host's forge or a central or company forge).

| Way | Class | Model provider | Git destination | For | Advice |
|---|---|---|---|---|---|
| Highest security | `offline` | a model on this machine (an organization's network keeps prompts in the organization, not on the machine) | none: history in and work out as a bundle carried by hand | confidential code, regulated settings | only tight with a model on this machine; a cloud provider still sees the prompts |
| Straight to the central forge | `guarded` | cloud or local | a hosted forge or a company forge | one person, a few agents, no porelo-host | the gate's approval is a code review; the first independent build runs on the forge after it |
| With the host's own forge | `online` | cloud or local | the host's Forgejo (porelo-host) | many agents, builds before any approval | Porelo's own way; see porelo-host's [`doc/local-forge.md`](https://github.com/porelo-ai/porelo-host/blob/main/doc/local-forge.md) |
| Against a private company forge | `online` | cloud or local | a private company forge with its own review rules | teams with a forge of their own | the company's merge rules are the approval |
| Not to use | `online` | - | a public repository | - | unreviewed work becomes public at once |
| Not useful | `guarded` | - | the host's forge | - | a third approval with no protection gained |

The interface and the IntelliJ plugin are clients of [the daemon](running.md#the-daemon), which serves what waits
at a gate (the checkpoint between a task and its Git destination), along with review, approval, and rejection. The
steps below show CLI commands.

## Highest security

You want to work on confidential or regulated code so nothing leaves your machine on its own.

In `offline`, no external host resolves and no Git work leaves automatically. Because model calls still go through
the host's broker, this setup is only tight with a model on this machine: a model in the organization's network
keeps prompts in the organization (not on the machine), and a cloud provider still sees the prompts.

1. Write `$XDG_CONFIG_HOME/porelo/projects/<project>/project.yml` on your machine. If you bring history in as a
   bundle, seed the mirror:
   `porelo gate restore <file> --project <project>`
2. Start a task:
   `porelo task start --project <project> --repository <repository>`
   The agent clones from the gate's Git mirror, builds and tests in its container, and pushes back to the mirror.
3. Read the waiting work with `porelo gate review -p <project> -r <repository> <task>`, or open it as a copy with
   `porelo gate checkout <task> -p <project> -r <repository>`.
4. Carry the work out as a single bundle (pending pushes included):
   `porelo gate backup <file> --project <project>`
   Gate approval refuses in `offline`.

- **The person decides** what history comes in and what work is carried out.
- **The first independent build** is yours: in a copy opened with `gate checkout`, or wherever you carry the
  bundle.
- **What it needs:** A project file with no `upstream` and no external egress, an agent, and a model provider.
  Porelo ships provider files for cloud providers only; a model on this machine or in the organization's network
  needs [a provider file of your own](credentials.md#model-providers).

## Straight to the central forge

You want one person running a few agents on a machine, reviewing every push yourself before it reaches a hosted forge or a
company forge.

A `guarded` project's gate holds every push from the agent until you approve it, then forwards it to the
repository's `upstream`.

1. Use an organization project whose signed file sets `security_class: "guarded"` and the repository's `upstream`,
   or write that file on your machine.
2. Start a task:
   `porelo task start --project <project> --repository <repository>`
   The agent builds and tests in its container and pushes to the gate, where the work waits.
3. Read the waiting work:
   `porelo gate review -p <project> -r <repository> <task>`
4. Forward or drop the work:
   `porelo gate approve -p <project> -r <repository> <task>`
   This pushes to the recorded starting branch or the branch `--branch` names. On the host's forge, the default is
   `porelo/<task>`: it opens or reuses a pull request as the task's account and prints the URL for review and
   merge (a project's branch block takes precedence over that default). Run `porelo gate reject` to drop the push
   and tell the task.

- **The person decides** whether the code goes to the forge; gate approval is your code review.
- **The first independent build** runs on the forge after approval, if the repository's workflow builds that push.
- **What it needs:** The project, an agent, a model provider credential, and the host's credential for the forge
  ([what this machine connects out with](credentials.md#what-this-machine-connects-out-with)).

## With the host's own forge

You want many agents working at once, with independent builds running before you review or approve anything.

This is Porelo's own way: an `online` project whose repositories name the host's Forgejo as `upstream`. Its setup,
registry, runner, credentials, and what is lost with the host are described in porelo-host's
[local forge](https://github.com/porelo-ai/porelo-host/blob/main/doc/local-forge.md).

1. Follow an `online` project whose repositories name the host's forge as `upstream`, with `builds:` naming the
   `forgejo` build reader and its credential in the vault.
2. Start a task:
   `porelo task start --project <project> --repository <repository>`
   The gate passes each push on to `porelo/<task>` on the forge at once.
3. Review the task's branch and its build in the pull request Porelo opens at the task's first push (as the task's
   own forge account, never yours, so the forge accepts your approval), then merge it into the forge's `main`.
4. Send the merged work to the central forge with `porelo host push` or the window's
   [gathered push](hosts.md#a-persons-gathered-push-and-pull).

- **The person decides** twice: merging on the host's forge, and sending the gathered push to the central forge.
- **The first independent build** runs on the host's forge runner before any approval, if the repository's workflow
  builds task-branch pushes or pull requests.
- **What it needs:** porelo-host's forge and runner, an agent, a model provider credential, and the `forgejo` build
  reader. A cloud model provider still sees the prompts; a local Git destination does not change that.
- **`main` is protected by the host:** each time the host follows the project, it sets the rule on every repository's
  `main`: no direct push, and a merge only by the project's people. With `review: "required"` in the
  [project file](project-file.md) the merge also needs another person's approval.
- **A reviewer is a task you start** at the pull request's address, with `--place` and the rights it needs
  ([the parts and place of a task's run](running.md#the-parts-and-place-of-a-tasks-run)).
- **Comments reach a task when its run starts** at the pull request, `--place own` for its own
  ([reading a pull request's conversation](messages.md#reading-a-pull-requests-conversation)).
- **Not built yet:** comments reaching a task during its run or waking it, ending the task after merge
  (`--end-when-settled` [does not look at the merge](commands-details.md#when-a-task-ends-by-itself)), and the
  automatic merge task.

## Against a private company forge

You want agents to push directly to a private company forge where your team's merge rules serve as the approval.

An `online` project forwards the task's branch immediately, so the repository must be private and the forge must
enforce team review.

1. Follow an `online` project whose repository's `upstream` names the company forge, with `builds:` naming a build
   reader if you want Porelo to read its builds.
2. Start a task:
   `porelo task start --project <project> --repository <repository>`
   Each push reaches `porelo/<task>` on that forge at once.
3. Review the task's branch and its build on the forge, and merge it under your company's rules.

- **The person decides** the merge, under the company's rules.
- **The first independent build** runs on the company forge, if its workflow builds the task's push or pull
  request.
- **What it needs:** The project, an agent, a model provider credential, the host's credential for the forge, and
  (for build reading) a reader and its API credential.
- **Comments reach a task when its run starts** at the pull request, `--place own` for its own
  ([reading a pull request's conversation](messages.md#reading-a-pull-requests-conversation)).
- **Not built yet:** Comments reaching a task during its run or waking it.

## Without any forge

You want to run a task in a local checkout with no project file and no forge.

1. Run `porelo task start` inside the checkout. Porelo uses the built-in `guarded` project `default`, with no
   project file or forge involved.
2. Run `porelo approve` in the same checkout. Porelo shows the waiting work, asks for confirmation, and imports it
   as the branch `porelo/<task>` for you to merge.

See [getting started](getting-started.md#7-review-and-approve).

## Not to use, and not useful

You want to avoid two combinations that either publish unreviewed code or add a gate with no safety gain:

- **Not to use:** `online` against a public repository makes unreviewed work public at once.
- **Not useful:** `guarded` against the host's forge holds the branch before the forge can build it and adds a
  third approval before the merge and gathered push, with no protection gained.

## How gate review and forge builds fit together

You want to know what you check at the gate and what the forge checks for you.

- **In the task:** The agent builds and tests inside its own container.
- **At the gate:** Your review is a code review. `porelo gate review` puts dangerous files first — a CI definition,
  a build script, or a dependency manifest — and `porelo gate checkout` opens a copy you can inspect. Porelo runs
  no build of its own on waiting work.
- **On the forge:** The forge checks the work apart from the agent. Porelo reads forge results through a
  [build reader](build-readers.md) on the host (whether the forge is on this machine or another); what a task sees
  is in [being told what the build did](running.md#being-told-what-the-build-of-a-push-did).

## Three kinds of AI coding tool

You want to see how Porelo's approach compares with other AI coding tools.

| Center | Metaphor | What it optimizes for | Where it falls short |
|---|---|---|---|
| **The project** | The factory | Autonomous cloud runs from a task description to a pull request | Review bottleneck; no view across several repositories on your own machine |
| **The agent** | The cockpit | Watching and steering several agents live in a terminal or editor | The person's attention is the bottleneck; agents run with the developer's own credentials and network |
| **The person** | The control tower | Letting agents work unattended inside hard boundaries per project, with explicit decisions at the gate or on the forge | Requires container isolation and declared project rules |

Porelo is built around the third: each task runs in its own container with a phantom token for its model provider,
reaches only the hosts the project declared, and pushes its commits to the gate. The project's security class
decides whether the gate holds the work for approval or passes the task's branch on at once.
