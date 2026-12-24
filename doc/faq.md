# FAQ

- [Why not lock the agent into a devcontainer?](#why-not-lock-the-agent-into-a-devcontainer)
- [How is Porelo protected against tool poisoning (an MCP server's rug pull)?](#how-is-porelo-protected-against-tool-poisoning-an-mcp-servers-rug-pull)
- [Can an agent reach Maven Central, npm or PyPI while it works?](#can-an-agent-reach-maven-central-npm-or-pypi-while-it-works)
- [Can a task use a proxy or a mirror instead of the public registries?](#can-a-task-use-a-proxy-or-a-mirror-instead-of-the-public-registries)
- [Why does an undeclared host fail silently instead of prompting me?](#why-does-an-undeclared-host-fail-silently-instead-of-prompting-me)
- [Why does the `dnsmasq nftset` line in `porelo doctor` matter?](#why-does-the-dnsmasq-nftset-line-in-porelo-doctor-matter)
- [What if my repository holds a token or a key?](#what-if-my-repository-holds-a-token-or-a-key)
- [How do I work on several repositories at once in one task?](#how-do-i-work-on-several-repositories-at-once-in-one-task)
- [If porelo is a command line tool, why is there a daemon `porelod`?](#if-porelo-is-a-command-line-tool-why-is-there-a-daemon-porelod)

## Why not lock the agent into a devcontainer?

A devcontainer sets up a build environment, not a cage for an agent. Inside one, an agent can edit the devcontainer file in the repository, reach any host on the network, use your forwarded ssh and git credentials, and write straight into your host checkout.

Porelo keeps its limits on the host instead:

- **Blocked network:** undeclared hosts are blocked ([egress](how-it-works.md#egress-nothing-is-reachable-unless-named)).
- **No real credentials in the container:** real keys stay on the host ([vault and broker](how-it-works.md#the-vault-and-the-broker-the-container-never-holds-the-credential)).
- **Reviewed changes:** the agent works on a copy cloned from the gate, and its changes leave only through [the gate](how-it-works.md#the-gate-work-leaves-only-after-review) — in a `guarded` project, only after you review and approve them.

You can still keep your devcontainer file as the recipe for the task's image. Porelo skips its features ([decisions](decisions.md#a-devcontainer-files-features-are-not-fetched)) and runs the container itself.

## How is Porelo protected against tool poisoning (an MCP server's rug pull)?

Porelo names a changed tool, but does not hold it back. For a server under `mcp_servers` in the project file, the gateway reads each list of tools and each call, and `porelo task status` names every tool that is new, changed or gone. A task calls only the tools the project file releases for the server, but Porelo does not judge what a description says, and it cannot stop an agent from sending data to a server the project allows.

A server over stdio inside the container, or one entered under `credentials` as a plain destination, is not read at all.

Porelo also limits what a poisoned tool can make an agent do:

- **No real key in the container:** the broker on the host adds the real key, refuses requests that mint a new token, and withholds answers carrying a credential.
- **Deny by default:** a task reaches only its agent, its provider, and the project's `egress`.
- **Controlled output and settings:** work leaves a `guarded` project only through the gate after review, messages between agents pass a filter, and the agent cannot change what a project may reach.

See [why you should use Porelo](corporate-security.md).

## Can an agent reach Maven Central, npm or PyPI while it works?

Yes, when the project declares those hosts under `egress`:

```yaml
egress:
  sets: [maven, git-hosting]
  domains: ["nexus.corp.example"]     # a private mirror, if you have one
```

How `egress` works for registries:

- Run `porelo shield sets` to list the available sets, and use `domains` for any host no set covers.
- Without `egress`, a task can reach only the hosts for its agent and its provider. Allowed hosts are reachable on ports 80 and 443 only.
- An `offline` project cannot declare external `egress` (`sets` or `domains`), only `egress.host_services` on TCP 443 on this host. Pre-fetch external dependencies during the image build instead, which runs outside the firewall.

## Can a task use a proxy or a mirror instead of the public registries?

Yes. How you set it up depends on where the mirror runs:

- **A mirror on the network:** add its host name to `egress.domains` and point your build configuration (`settings.xml`, `.npmrc`) at it. Leave out sets like `maven` if all traffic must go through the mirror.
- **A mirror on this machine:** declare a name for it under `egress.host_services`, which resolves to the host's gate address and opens TCP 443 on the host. Use that name in your build configuration, because container `localhost` is the container itself.
- **During the image build:** any mirror works, because the image build does not run behind the firewall.

## Why does an undeclared host fail silently instead of prompting me?

The host name never resolves. The task's resolver answers only for declared domains, so the program gets a DNS error before it can try a connection.

Because no connection is tried, there is nothing to prompt about. A clearance prompt appears only when a connection is tried to an address that is not yet allowed. See [DNS](security.md).

## Why does the `dnsmasq nftset` line in `porelo doctor` matter?

Without `nftset` support, a declared domain resolves, but nothing can connect to it and no error message explains why.

If `porelo doctor` shows anything other than `yes`, install `dnsmasq` 2.87 or later with `nftset` support before starting your first task.

## What if my repository holds a token or a key?

The agent can read it. With a usable forge token it could push past the gate, and it sends what it reads to the provider.

When a task starts, Porelo searches the tree it will check out for the credential forms it knows and names each finding by file and line, never its text:

- **Default (`warn`):** Porelo reports each finding and continues.
- **Refuse (`secrets: refuse`):** the project stops the start with exit 65 instead of continuing.
- **False positives:** acknowledge a line that only looks like a credential on your machine with `porelo project secret-known PROJECT PATH:LINE`; Porelo reports it again once that file changes.

Only the checked-out tree is searched. A token removed in an earlier commit is still in the history the task gets, so revoke it rather than only deleting it. See [what Porelo does not do](how-it-works.md#what-porelo-does-not-do).

## How do I work on several repositories at once in one task?

You have three choices when work spans more than one repository:

- **Bring the other repositories in as directories:** add each with `git subtree add --squash`, and one task works on all of them in one checkout:

```
git subtree add --squash --prefix=lib https://forge.example/you/lib.git main
```

  When the task's work is released, each directory it changed goes to its own repository as the task's branch. Porelo asks you once to confirm which address a directory belongs to; see [a checkout made of several repositories](how-it-works-details.md#a-checkout-made-of-several-repositories).

- **Let Porelo make the checkout:** name the repositories with `porelo task start --source ADDRESS --source ADDRESS --checkout NAME`; see [a new checkout of several repositories](commands-details.md#a-new-checkout-of-several-repositories).

- **Keep the repositories separate:** list them all in `project.yml`, run one task per repository, and let the agents coordinate through their mailboxes (see [messages between tasks](messages.md)).

Do not use git submodules. A task's workspace is filled from the gate without them, and the gate receives only the new submodule pointer, not the commit or its files.

## If porelo is a command line tool, why is there a daemon `porelod`?

Every command except `porelo daemon connect` works without `porelod` running. The daemon exists for two jobs:

- **Serving the graphical interface:** it offers the same functions over a socket that only you can open, including from another computer through ssh, and listens on no network port.
- **Background watching:** between commands, it watches the chat of a running task, watches the room of a project, and fetches the projects you follow.

`porelo setup` turns `porelod` on as a systemd user service for your account. See [the daemon](running.md#the-daemon).
