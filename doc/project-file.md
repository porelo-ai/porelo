# The project file

You want to choose how a project's tasks run. Put those settings in `project.yml`.
A project groups work across one or more repositories.

In detail: [The project file in detail](project-file-details.md).

## Start with the defaults

You want to start work without writing a project file.

1. Run `porelo task start` in your checkout without naming a project.
2. If an ecosystem adapter offers settings, read them and answer yes to use them.

The task runs in the built-in project `default`. A first start with an adapter writes
`porelo.yml` after your yes and allows its settings on this machine.

## Write a named project

You want a project with its own name and settings.

1. Write `$XDG_CONFIG_HOME/porelo/projects/NAME/project.yml`.
2. Set `project.name` to the same `NAME`.
3. Run `porelo task start -p NAME`.

The task uses that project's settings. A file written by hand needs no repository or organization.
It also works for an account on a host.

Only `project.name`, `project.security_class` and `image.from` are required. The example below
shows the other settings, with comments explaining them.

```yaml
project:

  # Required. Lower-case letters, digits and hyphens, at most 63 characters.
  # A new task's container is named 'porelo-<name>_<task>', and project porelo's 'porelo_<task>'.
  name: "myproject"

  # Optional container spelling: [a-z][a-z0-9-]*, at most 16 characters, no underscore or porelo- prefix.
  # Recorded with a task at creation, which is then named 'porelo-<short>_<task>'; changing it
  # leaves existing task identities unchanged.
  short: "myproj"

  # Optional. For people; shown where the project is listed.
  description: "The thing that talks to the payment provider"

  # Required: offline, guarded or online. See security.md.
  #   offline  no network beyond this host; external egress and 'central' are refused,
  #            and host_services is allowed.
  #   guarded  reaches what egress names, pushes to a gate, holds no credential for 'central'.
  #   online   pushes to a gate that passes its own branch on at once; needs 'central'.
  security_class: "guarded"

  # The project's OWN repository at its central forge, a public or a company one; never a
  # host's address, which a host derives itself. Required for online, refused for offline, and
  # never seen by the agent: in guarded the gate forwards what a person approved, and in online
  # it forwards the task's own branch at once. Its old name 'upstream' is read alike;
  # 'porelo project verify' says to rename it. A user, password or token in it is never used: the
  # vault lends the credential. An address whose password cannot be told apart from the rest is
  # refused, here and in a repository below. A first start copies a checkout's file without one.
  central: "git@forge.example:you/myproject.git"

  # Optional. Whether a merge in the project's own repository on the host's forge needs another
  # person's approval: optional by default, where the person's merge is the approval.
  # Set required to ask for a second person's approval.
  # It is also the review of every repository below that names none of its own.
  # Porelo only reads it; the host's forge enforces it.
  review: "required"

  # Optional. The name the agent of the project's own repository goes by: "Agent Lead" in
  # a conversation and on its commits, with the rules of a repository's nickname below. Without
  # one it goes by "Agent Myproject".
  nickname: "Lead"

  # Optional. What a start does about a line of the tree the task checks out that looks like a
  # credential: warn, the default, names it and goes on; refuse ends the start with exit 65.
  # Only the project's file says it, never a repository's own. A false finding is acknowledged
  # on the machine with 'porelo project secret-known'.
  secrets: "warn"

  # Optional. Whose kernel the project's tasks run on: standard, the default, or gvisor.
  #   standard  the machine's own kernel.
  #   gvisor    gVisor's kernel, one for each task. Only for class offline; guarded and online are
  #             refused. An administrator puts gVisor on the machine with
  #             'porelo-gvisor.sh install'.
  # Only the project's file says it, never a repository's own. A task keeps the runtime it was
  # made with; one made before a change here is removed and started anew to get the new one.
  runtime: "standard"

# Optional. The repositories this project's agents change.
# A task works on exactly one, chosen with 'porelo task start --repository <name>' or by the
# checkout it is started in; there is no default. Each has its own mirror, gate and review branch.
repositories:

  # Names use lower-case letters, digits and hyphens, with single dots between letters or digits;
  # they start and end with a letter or digit and have at most 63 characters.
  backend:
    # Optional. The repository at its central forge: where approved work goes, and where a host
    # that carries it takes it from. Without one, the work stays on this machine. A file not yet
    # renamed keeps working as before: its 'upstream' is where work goes, and names no central.
    central: "git@forge.example:you/backend.git"
    # Optional. As the project's own 'review' above, for this repository, overriding the
    # project's. Without either, optional holds.
    review: "required"
    description: "The thing that talks to the payment provider"
    # Optional. The agent this repository is worked with, as 'porelo agents' lists it: a task
    # start without --agent takes it, and refuses when it is not installed here.
    agent: "agent-a"
    # Optional. Words of ASCII letters, digits and hyphens separated by single spaces, a letter
    # first, at most 32 characters: its agent goes by "Agent Payments" in a conversation and as
    # the author of its task's commits. A colon, a comma, a control or non-ASCII character, a
    # double space and a space at either end are refused. Without one it goes by "Agent Backend",
    # the name with its first letter capitalized and the rest as it is. No two repositories, the
    # project's own among them, may go by one name, whatever the case or the spaces, nor one by
    # another's followed by a space and more ("Agent Sea" beside "Agent Sea Lion").
    nickname: "Payments"
    # Optional. How far others can build on this repository, one of four words; any other is
    # refused. Porelo only checks the word and changes nothing by it.
    #   crazy-chicken  Just hatched and running in every direction: interfaces, formats and even
    #                  the purpose may change any day. Use it only to try ideas, never to build on.
    #   early-bird     Does its job and is used inside the project, but its contracts may still
    #                  change with notice in the changelog. Build on it if you can follow its
    #                  snapshots.
    #   stable         Its contracts change only in a new major version, with a migration path, and
    #                  it is released and tested on every supported platform. Safe to build on.
    #   deprecated     Kept only for those who still depend on it: no new features, fixes only for
    #                  security. Its replacement, if any, is named in its README.
    maturity: "early-bird"

  # A repository names no image, egress or limits: its image is in its own porelo.yml, and what a
  # task may reach or consume is the project's alone.
  web:
    central: "git@forge.example:you/web.git"

image:

  # Required. What the task image is built from. Porelo adds curl, git, ssh, tmux, dig, python3,
  # less, unzip and xz with apt, apk or dnf; a base without them must ship curl, git, ssh, tmux and
  # dig itself, and builds without python3, less, unzip or xz if it has neither the program nor a
  # package manager.
  # An image made for another processor than this machine's is refused before anything is built, and
  # so is one a COPY in 'run' names. A tag or the digest of an index gives this machine's own.
  # On Alpine a task runs only with an agent built for its C library; another one is refused.
  from: "ubuntu:24.04"

  # Optional. Variables set in the image, each an ENV line after the 'run' lines. A repository's
  # porelo.yml adds to this image: its 'from' wins, its lines and variables follow these.
  env:
    JAVA_HOME: /opt/graalvm

  # Optional. Extra Containerfile lines, run as root at build time: RUN, ARG and ENV, and COPY only
  # from an image pinned by its digest. Keep it small: any change rebuilds the image.
  run: |
    RUN apt-get update && apt-get install -y --no-install-recommends jq \
        && rm -rf /var/lib/apt/lists/*

  # Optional, instead of 'run': the same lines in a file of their own.
  # run_file: "Containerfile.fragment"

# Optional. What the image build itself fetches from.
build:

  # Optional. Where apt fetches from at build time. This is the default.
  # Use http: Ubuntu mirrors serve no TLS, and apt checks the signed Release file instead.
  # Each archive gets the first source that serves it, never two side by side - apt spreads
  # requests over all of them, so a slow one slows every build. The rest wait: an update that
  # fails, or a source that delivers the packages too slowly (3 minutes, while another is left),
  # goes on to the next source, then to the public mirrors of Ubuntu and Debian Porelo ships, one at
  # a time, and the build says so. The last source left is never cut off. Only matching archive
  # paths are replaced; suites and signing keys stay. A changed list rebuilds the image. An image
  # whose sources are no .sources files (Ubuntu 22.04) keeps its own and has no mirror after it.
  # The default changes Ubuntu only; a source without a path (a cache) replaces every URIs line, and
  # has no mirror after it.
  package_sources:
    - "http://azure.archive.ubuntu.com/ubuntu/"

# Optional. The containers a build in a task may start, such as a database its tests need.
containers:

  # Optional. The images it may start them from, each once and by its full reference: a name with a
  # tag, a digest or both. A pattern, or a name with neither, is refused. In 'default', a repository's
  # porelo.yml and your own .porelo.yml add to them, and a start asks before it allows an image.
  images:
    - "postgres:16"

# Optional. A virtual screen in each task, for a program with a window or pages you look at. Only your
# own account reaches it. 'view: {}' asks for one without a browser; without this key a task has none.
# A repository's porelo.yml may ask for it too: it counts once it is signed in an organization's
# project, and otherwise once you allowed it on this machine. Your own file for a repository may too:
# $XDG_CONFIG_HOME/porelo/projects/<project>/<repository>/.porelo.yml, for your tasks alone.
view:

  # Optional. Whether the task's image holds a browser for the screen. The default is false.
  browser: true

# Optional. What the task may reach. A name not allowed here does not resolve at all.
egress:

  # Curated sets by name. 'porelo shield sets' lists what this machine has.
  sets: [os-packages-debian, git-hosting, maven]

  # Any other host by name. Ports 80 and 443 only.
  domains: ["nexus.corp.example", "maven.corp.example"]

  # Services on this host, on TCP 443 only, in every class including offline.
  # These names resolve locally to the gate's host address, never through upstream DNS.
  host_services: ["forge.internal.example", "registry.internal.example"]

  # Only what a task reaches WHILE IT RUNS needs a set or a domain. The image is built on the host,
  # outside the task's firewall, so packages a 'run' installs need none; the gate fetches and
  # pushes on the host, so the task's own git needs none. A company's mirror is a domain, not a set.
  # What each set opens: os-packages-debian and -fedora the distributions' package mirrors;
  # git-hosting github.com, gitlab.com, bitbucket.org, codeberg.org; maven Maven Central; nodejs,
  # python, go, rust their package registries; containers the container registries.
  # 'porelo shield sets --verbose' lists every host.

  # Names that must never resolve, whatever allows them; also wins under an allowed parent.
  # Neither the task's resolver nor its proxy lets such a name through.
  refused: ["telemetry.nexus.corp.example"]

# Optional. What one task may consume. These are the defaults.
limits:
  memory: "8g"     # "none" opts out
  pids: 2048       # process count; stops a fork bomb
  cpus: "4"        # "none" opts out
  hand_in: "64m"   # the largest file 'porelo task give' may hand to a running task
  take_out: "64m"  # the largest file 'porelo task take-out' may take out of a task
  subagents: 0     # the most subagents a task's agent runs at the same time; 0 for none
  pass_on: "2m"    # how long the gate waits for the forge to take a push an online task passes on or an
                   # approval forwards, 10s to 1h
  reports: 0       # the most reports one task may hand back with Report; 0 for none, at most 100
  shown: 0         # the most pictures kept of one task's Show; past it the oldest goes; 0 for none, at most 100
  shown_bytes: 8m  # the largest picture a task may show, an SVG also once cleaned, at most 32m

# Optional. Whom the project's tasks may write to. Tasks of one project reach each other by task
# name without being listed, and a project with a conversation has 'people', the people in it,
# without being listed either.
mail:
  peers:
    # A peer's name is letters, digits, '-', '_', '.' and '@', starting with a letter or digit; a task
    # of another project is its whole principal, "task:<project>:<task>", the one form a ':' takes,
    # and only for a task a start can make: not 'people', 'person' or only digits, not beginning
    # 'porelo-', and with 'porelo-<project>-<task>' at most 64 characters.
    reviewer:
      # Required. <transport>:<address>; '<transport>:' is the task's conversation there.
      address: "chat:"
      # Optional: vouched (one of your own machines) or external (default, checked again here).
      trust: external
      # Optional. Messages per day with this peer, each way.
      per_day: 200
      # Optional. How closely a message to this peer is watched, over its class's rule below.
      # mode: prompt
  # Optional. How closely a message is watched, set once for every task of the project: prompt (it
  # waits for a person), allow (it goes once the filter accepts it), deny (it never goes), off
  # (like allow; the filter still checks). A person can still hold a peer's messages.
  # rules:
  #   project: allow   # another task of the same conversation - the default
  #   room: allow      # the conversation and the people in it - the default
  #   others: deny     # every other peer - the default
  # Whatever the mode, only what the filter flags waits for a person. A mode outside the four is
  # refused when the file is read, naming the key. The mode is read at every message, so a changed
  # file holds for the next message of every task.
  # Optional, default blocking. 'reporting' has the filter only report what it finds in a task's
  # outgoing message, never refuse it; a person holding it is shown what it would have refused.
  # outgoing_filter: blocking
  # Optional. The transports, by scheme, each with no settings: a conversation is kept on this
  # machine's own homeserver, and a project file that declares settings here is refused. A transport
  # named here gives the project its conversation, through which its tasks reach each other; a peer
  # is needed only for someone else.
  # transports:
  #   chat: {}

# Credentials every task of this project holds beyond its agent's own: vault entry name and the
# destination it is for. Only NAMES are here; a task gets a token worthless anywhere else.
# Anyone who can start a task here can use them. A run may add more with --credential but not
# remove these. An offline project declares none.
credentials:
  search: brave-search

# Optional. MCP servers outside of Porelo the agent reaches through the gateway: the server's name and
# its destination, which says 'kind: mcp'. The name is also the vault entry where the server takes a
# key. A name stands here or under credentials or signed, never in two of them. A command is refused:
# Porelo starts no MCP server on this machine. An offline project names none.
# A task may call of it only what tools below releases.
# mcp_servers:
#   docs: vendor-docs

# Optional, and for an ONLINE project only - this example is guarded, which refuses it. The forge
# that builds what a task pushes, as the adapter `porelo forge list` names it and the instance's
# https://host[:port]/ address; each build's verdict, and the log of each failed job, arrive in the
# task's /porelo/files. A token goes over plain http only to this host's own forge, named as
# http://127.0.0.1:<port>/ in address and api, without user information. credential is a
# credential's id, set only where a person settled which token reads the builds; unset, the
# person's credential at the address's instance that answers the need "build: read-status" and
# "build: read-log" reads them.
# builds:
#   adapter: forge-a
#   address: https://forge.example/
#   api: https://ghe.example/api/v3   # optional; unset is the forge's own public API
#   logs: failure                     # optional: failure (default) or all
#   credential: forge-actions         # optional; a vault entry's name

# Optional. The adapter instance the repositories are fetched and pushed at (git), and the one
# their pull requests are reviewed at (reviews), each as `porelo forge list` names its adapter and
# by its https://host[:port]/ address (http only on loopback). Unset, each is the instance whose
# adapter's git addresses cover the repository's upstream; two adapters that cover it equally are
# refused by name, and the project then names one here. reviews.credential is a credential's id,
# set only where a person settled which one answers the review service.
# git:
#   adapter: forge-b
#   address: https://forge.example/
# reviews:
#   adapter: forge-b
#   address: https://forge.example/
#   credential: person-review         # optional
#   comments: extended                # optional: extended (default) or trusted
#   ci_paths: [Jenkinsfile, .ci/]     # optional: CI definitions beyond the adapter's, ranked dangerous

# Optional. The values a task of this project may be started with, each checked against its
# declaration before anything is created and fixed for the task's life. A start hands them in with
# --set NAME=VALUE, --set NAME (from the caller's shell), --set-file FILE or --set-env. They are
# not secrets: they stand in the task's record and environment; credentials belong in the vault.
parameters:
  type:
    description: "The kind of work"
    values: [feature, bugfix, hotfix, release]   # a fixed list, or
    default: feature
  ticket:
    description: "The ticket of the work"
    pattern: "[A-Z]+-[0-9]+"                     # a regular expression the whole value matches
    required: false
    env: "TASK_TICKET"                           # default PORELO_PARAM_TICKET; none keeps it out
  CUSTOMER:                                      # a name is a letter or digit, then up to 62 more with '-'
    list: true                                   # 1 to 16 values, each once; --set CUSTOMER=a --set CUSTOMER=b
    default: [acme]                              # a list for a list parameter

# Optional. Trailers every commit of a task carries, each a trailer name to a template. The template
# names declared parameters, {task}, {project} and {repository}, and at most one list parameter, whose
# every value gives one accepted line. The task's gate refuses a push with a commit that lacks the
# filled line (any one accepted line of a key is enough), and the task's guide lists the same lines.
# A trailer whose parameters have no value is left out. At most 16.
commits:
  trailers:
    Customer: "{CUSTOMER}"

# Optional. How a task's branch at the forge is named, and which names the forge accepts. Without
# it, porelo/<task>. A repository may name its own under 'repositories.<name>.branch'.
branch:
  template: "{type}/porelo/{task}"   # {task}, {project}, {repository} and the values above
  pattern: "^(feature|bugfix|hotfix|release)/porelo/[a-z0-9-]+$"   # required with a template

# Optional. The model a task runs on for each provider when its start names none; without an entry,
# the agent's own default. See "The default model" below.
providers:
  provider-a:                      # a provider 'porelo providers' lists
    model: "model-a"               # required; one word, handed to the agent's model flag
    label: "Model A"                # optional; what a client shows for it

# Optional. The repositories a build tool in the task reaches. At each start of a new task, the
# ecosystem adapter each entry names writes the tool's settings for them into the task user's home,
# such as Maven's settings.xml with one mirror per repository. Egress names each host; a task reaches
# the URL as written, unless a credential recorded for its address and path reads it, and then it
# reaches it through its broker. An offline project declares none. See "A build tool's
# repositories" below.
tool_repositories:
  - ecosystem: maven               # the adapter, as 'porelo ecosystems' lists it
    name: corp                     # letters, digits, '_' and '-'; each name once
    url: "https://maven.corp.example/repository/maven-public/"   # https, or http on 127.0.0.1
  - ecosystem: maven
    name: private
    url: "https://nexus.corp.example/repository/maven-releases/" # the prefix the broker reads under
    credential: corp-nexus         # optional: a credential's id; settles which one reads it

# Optional. Settings for one adapter alone, by its name, passed to it unread at the start.
extensions:
  maven:
    mirrorOf:
      corp: "*"                    # this repository stands in for every other

# Optional. Services whose requests a task's porelo-mcp has signed as the task, through its socket's
# SignFor; a service not listed gets no signature, and no mcp section is needed. See "Signed services".
# signed: [ledger]

# Optional. What of each service under signed and each server under mcp_servers a task may be granted; one
# without an entry here grants nothing. See "What a task may call of a service".
# tools:
#   ledger:
#     tools: [getEntry, listEntries]   # exact names
#     patterns: ["find.*"]             # regular expressions, each held to the whole name
#     access: read                     # read or write, by the class the service itself gives a tool;
#                                      # refused for a server under mcp_servers
#     resources:
#       patterns: ["entries/.*"]       # names and patterns, as for prompts
#     sampling: false                  # whether the service may ask the task's agent for text

# Optional. Gives each task of this project an MCP endpoint, through which it starts, lists and
# stops tasks within these limits; without it a task gets none. See "A task's MCP endpoint" below.
# mcp:
#   methods: ["List", "Start", "Stop", "Events"]   # required
#   agents:                        # required; binds a task's own starts only
#     agent-a: ["model-a", "model-b"]   # an agent with a list is given one of its models
#     agent-b:                     # one with nothing under it takes any model
#     agy:
#   tasks: 6                       # optional: the most a task has running through it at once
#   minutes: 240                   # optional: the longest run a task's own start may give; the default of a person's start that names none
```

## A build tool's repositories

You want a task's build tool to use your company's package repositories.
Use `tool_repositories` and `extensions` as shown in the example, then start a new task.
The adapter writes the tool's settings into the task user's home.

See [repository settings and credentials](project-file-details.md#a-build-tools-repositories).

## Starting branch

You want to start from a branch other than the one in your checkout.
Run `porelo task start --from develop`. The start prints the branch and where it came from.

See [starting branch selection](project-file-details.md#starting-branch).

## branch

You want the task's work to arrive under a branch name your forge accepts.
Use the example's `branch` block: it can make `bugfix/porelo/login-fix` instead of `porelo/login-fix`.
The start shows the branch; `porelo task status` shows it as `forge`.

See [branch naming and approval](project-file-details.md#branch).

## Limits

You want to choose how much a task can use. Set the example's `limits` values before starting it.
For example, `limits.cpus: none` removes its CPU quota.

You want to choose how many subagents it can run. Start it with `porelo task start --subagents N`.
That number takes priority over `limits.subagents` and stays with the task.

See [resource, subagent and report limits](project-file-details.md#limits).

## The default model

You want tasks to use the same model without naming it at each start.
Set `providers.<provider>.model` in the project file, as in the example.
Each task's row shows its model, label and source.

Use `--model` for a single start. See [model selection](project-file-details.md#the-default-model).

## A task's MCP endpoint

You want a task to start and manage other tasks. MCP is the task's connection to Porelo's tools.
Add the example's `mcp` section and name the methods and agents it may use.
At its next start or resume, the task gets those tools within the project's limits and its own rights.

See [MCP methods, rights and limits](project-file-details.md#a-tasks-mcp-endpoint).

## Services on this host

You want a task to reach a service on its own host.
Add the service's name under `egress.host_services`, as in the example.
The task can reach that name on TCP 443, including in an offline project.

See [local names, networking and TLS](project-file-details.md#services-on-this-host).

## A repository's own image

You want a repository's tasks to have its build tools.
Check in `porelo.yml` at the repository's top level, using this form:

```yaml
image:
  from: "ubuntu:24.04@sha256:..."
  run: |
    RUN apt-get update && apt-get install -y --no-install-recommends rpm
  env:
    JAVA_HOME: /opt/graalvm
```

The repository's image adds to the project's image. Its later values win.
The file may hold `view` too, with or without an `image`.
See [image layers and trust](project-file-details.md#a-repositorys-own-image).

## A repository's own settings in default

You want different settings for a repository in `default`.
Put them in its checked-in `porelo.yml`, or in your local `.porelo.yml` beside it:

```yaml
egress:
  domains:
    - "build.example.org"     # added after the project's own
    - "!nexus.corp.example"   # the project's entry taken away; the quotes are required
limits:
  memory: "16g"               # a value set here wins over the project's
build:
  package_sources: ~          # null takes the project's key away
```

This example adds `build.example.org`, removes `nexus.corp.example`, sets memory to `16g`,
and removes the project's package sources. At a terminal, `porelo task start` shows the changes
and asks whether to allow them on this machine.

See [merging and allowing settings](project-file-details.md#a-repositorys-own-settings-in-default).

## How the file reaches a machine

You want to use a project listed by your organization. Run `porelo task start -p NAME`.
The start reads and checks the project's committed file, then places the checked settings on this machine.

Run `porelo project list` to see the projects and their repositories.
See [signatures, fetching and host placement](project-file-details.md#how-the-file-reaches-a-machine).

## A key Porelo does not know

You want to fix a setting that Porelo refuses. Read the file, line and key in its answer.
For example, an `image.base_image` entry gets the instruction to write `from` instead.

See [validation and refusal examples](project-file-details.md#a-key-porelo-does-not-know).

## Reaching a private repository

You want Porelo to read a private repository and push approved work.
Store its credential as described in [credentials](credentials.md).
Git uses the credential for that repository's address.

See [credential selection and access](project-file-details.md#reaching-a-private-repository).

## What is not in here

You want to choose a provider for one run, store a secret, or find Porelo's files.

- Choose a provider with `porelo task start --provider openrouter`.
- Keep secrets in the vault; `credentials:` names entries. See [authentication](credentials.md).
- Run `porelo doctor` to see the workspace, state and gate mirror paths.

See [settings kept elsewhere](project-file-details.md#what-is-not-in-here).
