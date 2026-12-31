# How Porelo works

Porelo runs an AI agent in a container: a separate workspace with its own tools and network rules.
Your credential stays on your machine. In a `guarded` project, you review the work before sending it on.

In detail: [How Porelo works in detail](how-it-works-details.md).

Use the [glossary](#glossary) to look up a term.

<img align="left" width="300" src="images/dummy.svg" alt="A crash-test dummy hammering away at a laptop inside a sealed container, while outside the wall a padlock hangs shut and a sulking little cloud stands beside a signpost reading NXDOMAIN">

## The problem

You want an agent to work without asking you about every edit and command.
Start with [three ways of working](way-of-working.md) to choose how work reaches your Git remote.
For example, in `guarded`, the work waits on your machine for review.

Porelo runs on Linux with podman 5 or newer. Run `porelo doctor` to check the machine. See [getting started](getting-started.md) to install it.

<br clear="left"/>

## A task

You want an agent to work on a repository. In your checkout, run:

```
porelo task start
```

Porelo builds an **image**, the tools and Linux files for the container.
It starts a **task**, one container with one agent, and shows the agent's session.
The task works in `/workspace`, a copy of the repository.

- To use a shell, start with `--attach shell`.
- To run without a terminal, use `-P "do this and that"`.
- To stop and keep the work, use `porelo task stop`.
- To resume, use `porelo task start` with the task's name.
- To remove a task, use `porelo task remove`.
- To see a picture a task showed you, use `porelo task shown`. Porelo reads it out of the task as the
  agent's user, keeps it only when its bytes are a picture, and you open Porelo's copy, never a path the
  agent wrote.

See [commands](commands.md#task) and [what each agent can and cannot do](agents.md).

## A project, and the project `default`

You want to choose the task's tools and allowed destinations.
A **project** is a repository with a `project.yml` file holding those settings.
For example:

```yaml
project:
  name: "myproject"
  security_class: "guarded"
image:
  from: "ubuntu:24.04"
egress:
  sets: [maven]
```

This project uses Ubuntu and lets tasks reach the hosts in the `maven` set.
See [the project file](project-file.md) for each setting.

To try Porelo with its built-in settings, run `porelo task start` in a checkout.
The start uses `default`, and approved work comes back to that checkout on a branch of its own.

## The gate: work leaves only after review

You want to read an agent's change before sending it on.
The **gate** holds the task's pushed work in a Git copy on your machine.
For a project named `myproject` and a task named `backend`:

```
porelo gate pending                       # what is waiting
porelo gate review -p myproject backend   # what it would change
porelo gate reject -p myproject --commit <full-id> backend   # discard the reviewed commit, and tell the task
porelo gate approve -p myproject --commit <full-id> backend  # forward the reviewed commit
```

1. Run pending to find waiting work.
2. Run review to read the change and get its full commit ID.
3. Run reject to discard it, or approve with that ID to send it on.

For a task started in your checkout in `default`, use `porelo approve` to bring it back as `porelo/<task>`.
For a followed repository, `porelo gate approve` forwards it to its **upstream**, the Git destination named by the project.
See [What a task may do](rights.md).

To let one task's work go to your forge without that step, start it with `porelo task start --online` in your checkout.
See [an online local repository](how-it-works-details.md#an-online-local-repository).

## The vault and the broker: the container never holds the credential

You want the agent to use your provider account while keeping its credential on your machine.
For example, run `porelo vault login <agent>` to sign in and keep the result in the **vault**, the encrypted credential store.
See [credentials](credentials.md) for the available ways to sign in.

The task gets a **phantom token**, a stand-in for this task alone.
The **broker**, a process on your machine, adds the real credential when it sends the request to the provider.

## Egress: nothing is reachable unless named

You want a build to reach its dependencies. **Egress** means the task's outgoing network traffic.
Declare the destinations in `project.yml`, for example:

```yaml
egress:
  sets: [maven, git-hosting]
  domains: ["nexus.corp.example"]     # a host no set covers
```

Run `porelo shield sets` to see the available groups of hosts.
The declaration above opens those groups and the named company server for the next task.
See [security](security.md) and [what a task can reach](reach.md) for the bounds.

## Messages between tasks

You want tasks in one project to coordinate their work.
Run `porelo talk` to show and move their messages.
The project's transport, named under `mail.transports`, carries the conversation.

See [messages between tasks](messages.md#where-the-conversation-lives),
[commands](commands.md#talk), and [writing a transport](transports.md).

## What Porelo does not do

You want to check the limits before trusting a task with code.
For example, `porelo gate review` shows the patch for you to read.
A harmful change still needs a person to catch it.

Read [the limits in detail](how-it-works-details.md#what-porelo-does-not-do) before choosing the project's access.
The model provider can receive anything the agent puts in a prompt; [reach](reach.md) explains this open path.
An agent's web search can run at the provider too, so [it works although the network is blocked](reach.md#web-search-runs-at-the-provider).

## Glossary

You want to look up a term used on this page.
For example, **node** means one running `porelod` and the resources of its user account.
The [full glossary](how-it-works-details.md#glossary) defines the technical terms.
