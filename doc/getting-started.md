# Getting started

Start a task, let the agent work, and review its change.
The task uses a copy of your repository; your credential stays on your machine.

In detail: [Getting started in detail](getting-started-details.md).

`$XDG_CONFIG_HOME`, `$XDG_DATA_HOME` and `$XDG_STATE_HOME` are the XDG base directories.
Porelo uses their XDG defaults when they are unset.
For the commands in one block, see [the README](https://github.com/porelo-ai/porelo/blob/main/README.md#getting-started).
For each command, see [commands](commands.md).

## Before you start

You want to check that your machine can run Porelo.
Run `podman info` as your own user, without `sudo`; it must succeed.

Use Linux with podman 5 or newer, **OpenSSH 8.9 or newer** and systemd 254 or newer.
Supported distributions are Ubuntu 26.04, Debian 13, Fedora 43 and 44, and RHEL 10.
On Windows, install Ubuntu 26.04 or Debian 13 in WSL with `wsl --install -d <distribution>` and follow these steps there.
On a Mac with Apple silicon, get [the window](https://porelo-ai.github.io/frontend/macos/): with [Lima](https://lima-vm.io) installed, it sets up a Linux VM with Porelo itself.
The other way is by hand: start Ubuntu 26.04 in a VM with Lima and follow these steps in that VM.
In detail: [macOS and Lima](getting-started-details.md#macos-and-lima).

## 1. Install

You want the Porelo tool and an agent. Install the `porelo` and `porelo-agent-<name>` packages using your distribution's steps below.
The commands name two sources, `releases` and `snapshots`, the builds of `main`; the newer version is installed.
You can run them again at any time. For releases only, see [snapshots](#snapshots).

### Debian and Ubuntu

You want to install through `apt`.
Run these commands; the key check accepts fingerprint `BF27A2FA637F505CAFBE431768D19D175D904415`:

```
sudo apt install -y ca-certificates curl gnupg
curl -fsSL https://fuinorg.jfrog.io/artifactory/api/security/keypair/porelo-packages/public -o /tmp/porelo.asc \
  && [ "$(gpg --show-keys --with-colons /tmp/porelo.asc | grep '^fpr:')" = 'fpr:::::::::BF27A2FA637F505CAFBE431768D19D175D904415:' ] \
  && sudo gpg --yes --dearmor -o /usr/share/keyrings/porelo.gpg < /tmp/porelo.asc \
  || echo "The key was not fetched or is not Porelo's, so none was stored." >&2
sudo tee /etc/apt/sources.list.d/porelo.list <<'EOF'
deb [signed-by=/usr/share/keyrings/porelo.gpg] https://fuinorg.jfrog.io/artifactory/porelo-dist-deb releases main
deb [signed-by=/usr/share/keyrings/porelo.gpg] https://fuinorg.jfrog.io/artifactory/porelo-dist-deb snapshots main
EOF
sudo apt update
sudo apt install porelo porelo-agent-<name>
```

The packages install Porelo and the agent.

### Fedora and RHEL 10

You want to install through `dnf`. Run:

```
sudo dnf install -y curl gnupg2
curl -fsSL https://fuinorg.jfrog.io/artifactory/api/security/keypair/porelo-packages/public -o /tmp/porelo.asc \
  && [ "$(gpg --show-keys --with-colons /tmp/porelo.asc | grep '^fpr:')" = 'fpr:::::::::BF27A2FA637F505CAFBE431768D19D175D904415:' ] \
  && [ "$(grep -o 'BEGIN PGP' /tmp/porelo.asc | wc -l)" = 1 ] \
  && sudo install -m 644 /tmp/porelo.asc /etc/pki/rpm-gpg/RPM-GPG-KEY-porelo \
  || echo "The key was not fetched or is not Porelo's, so none was stored." >&2
sudo tee /etc/yum.repos.d/porelo.repo <<'EOF'
[porelo]
name=Porelo
baseurl=https://fuinorg.jfrog.io/artifactory/porelo-dist-rpm/releases
enabled=1
gpgcheck=0
repo_gpgcheck=1
gpgkey=file:///etc/pki/rpm-gpg/RPM-GPG-KEY-porelo

[porelo-snapshots]
name=Porelo snapshots
baseurl=https://fuinorg.jfrog.io/artifactory/porelo-dist-rpm/snapshots
enabled=1
gpgcheck=0
repo_gpgcheck=1
gpgkey=file:///etc/pki/rpm-gpg/RPM-GPG-KEY-porelo
EOF
sudo dnf install porelo porelo-agent-<name>
```

The packages install Porelo and the agent.
`dnf` shows the key and asks before it uses it, once for each source: answer yes only for the fingerprint
`BF27A2FA637F505CAFBE431768D19D175D904415`.
In detail: [repository signature settings](getting-started-details.md#fedora-and-rhel-10).

### The window

You want a graphical view of tasks and machines. On Linux, choose your package manager:

```
sudo apt install porelo-frontend      # Debian and Ubuntu
sudo dnf install porelo-frontend      # Fedora and RHEL 10
```

The package installs the window.
On Windows, choose the ZIP or MSIX in [the window's chapter](https://porelo-ai.github.io/frontend/windows/), which also explains how to check it.
For a local build, see [building](build.md); build the agent separately from its own repository.

### Optional gVisor runtime

To run containers with [gVisor](https://gvisor.dev/), install the release Porelo names:

```
sudo /usr/share/porelo/setup/porelo-gvisor.sh install
```

The runtime is optional, and served on Ubuntu, Debian and Fedora on x86-64; on arm64 the script refuses. The machine preparation script accepts `--with-gvisor` when it is wanted.
Running `install` again raises it to the named release; package upgrades leave it in place.
`status` works without root, and `status --json` reports the installed, named and oldest accepted releases.
An older accepted release remains usable; a release older than the accepted minimum is partial.
Run `sudo /usr/share/porelo/setup/porelo-gvisor.sh remove` before removing Porelo's package if
it should be removed too. Removal refuses while it is used. Stopped tasks keep their files;
installing the runtime again lets them start. The `zstd` package stays for other programs.

## 2. Set up your account

You want Porelo ready for your user account.

1. At a terminal, run:

```
porelo setup
```

2. Type the vault passphrase twice when asked.

Setup registers the container hooks, starts the daemon, and creates the vault.

## 3. Check the machine

You want to find missing parts before starting a task. Run:

```
porelo doctor
```

Read the results and follow the commands shown for missing parts.

### Debian and Ubuntu

You want to check the AppArmor profiles that apply the machine's access rules.
Run `porelo doctor` and look for:

```
apparmor profile    installed
```

If it names a command to load the profiles, run that command.

### Fedora and RHEL 10

You want to install the SELinux rules Porelo needs. If `porelo doctor` shows:

```
selinux policy      MISSING - a task cannot reach the vault proxy
                    -> sudo /usr/share/porelo/selinux/install-selinux-policy.sh
```

Run `sudo dnf install checkpolicy policycoreutils` and the command it prints, then check again with `porelo doctor`.

## 4. Put a credential in the vault

You want the agent to use your account. Authenticate on your machine and store the result in the vault.
Choose the command for your situation:

- Need to sign in: `porelo vault login <agent>` runs the agent's login at your terminal. Open its printed URL yourself. Porelo renews it.
- Have an API key: `porelo vault put <provider> --type api-key` asks for the key without showing what you type.
- The agent holds an API key here: `porelo vault import <agent>` copies it.

Never log in from inside a task. See [credentials](credentials.md) for unlocking, locking, and use in scripts.

## 5. Start a task

You want the agent to work on your code.

1. Commit the work you want the task to receive.
2. In your checkout, run:

```
porelo task start
```

3. If Porelo offers settings for the repository, read the hosts it would open and answer.

Porelo builds the image and starts the agent. A start reports the task, agent, credential route, and gate, for example:

```
task           myproject
project        default
security class guarded
agent     agent-a 2.1.236
vault     127.0.0.1:41873 -> https://api.provider-a.example
token     PROVIDER_A_API_KEY
provider  api.provider-a.example reachable; the credential is not, only a task-scoped token
container porelo-default_myproject
gate      http://host.containers.internal:38359/myproject.git
workspace /workspace ready
```

The **token** is a stand-in for this task. The **gate** is where its pushed work waits on your machine.

- Use `porelo task start <name>` to choose a task name.
- Use `--attach shell` for a shell, or `-P "your prompt"` for a run without a terminal.
- Use `porelo task list` to see tasks and `porelo task start` to return to one.
- Use `porelo task remove <name>` to remove a task.
- Use `porelo panic` to stop every task and helper while keeping the work.

## 6. Hand the work back

You want to send the task's work to the gate. Inside the container, in `/workspace`, run:

```
git add -A && git commit -m "what the agent did"
git push porelo HEAD:"$PORELO_TASK_REF"
```

The push waits on your machine for review.

## 7. Review and approve

You want to read the change and bring it back to your checkout.
Back in the checkout where you started the task:

```
porelo gate pending                           # what waits, in every project
porelo gate review  -p default myproject      # the full diff
porelo gate reject  -p default --commit <full-id> myproject  # discard the reviewed commit
porelo approve                                # bring it into this checkout as porelo/myproject
```

1. Run pending to see waiting work.
2. Run review to read the full diff.
3. Run reject to discard it, or `porelo approve` to bring it back.

`porelo approve` shows the waiting commit, its commits and the start of its diff, and asks you to confirm.
The work arrives as `porelo/myproject`; merge or cherry-pick it when ready.
For a project that sends work to an upstream, use the full ID and approval command printed by `gate review`.
See [approval behavior](getting-started-details.md#review-and-approval).

## 8. A project of your own

You want settings of your own, such as more hosts or another security class.
Choose where to keep `project.yml`:

- In the code repository's root, when the team keeps it there.
- In your own repository, naming the code repositories under `repositories:` with their `central:`.

Start with:

```yaml
project:
  name: "myproject"
  security_class: "guarded"
  # central: "git@forge.example:you/myproject.git"   # where approve pushes; required by online
image:
  from: "ubuntu:24.04"
egress:
  sets: [maven]      # only what a task reaches while it runs
```

Commit the file with the project's admin signature, then start its task:

```
porelo task start --project myproject --repository myproject
```

Porelo reads the project's settings and starts work on the named repository.
See [the project file](project-file.md), [security](security.md), and [running Porelo](running.md).

### A project file beside the code

You want to use Porelo without adding a file to the team's repository.
Keep this `project.yml` in a repository of your own:

```yaml
project:
  name: "payments"
  security_class: "guarded"
image:
  from: "ubuntu:24.04"
repositories:
  backend:
    central: "git@git.corp.example:team/backend.git"
egress:
  domains: ["nexus.corp.example"]
```

Set `$XDG_DATA_HOME` to your data directory, then set up and review the work with:

```
git init ~/payments-project && cd ~/payments-project     # project.yml in it
git add project.yml && git commit -S -m "The payments project"
porelo task start --project payments --repository backend     # names the task after the repository: backend
porelo gate review  -p payments -r backend backend
porelo gate approve -p payments -r backend --commit <full-id> backend
```

The task works on `backend`. Your project repository holds the settings.

### Working alone, with no forge

You want to keep the code and reviewed work on this machine.
For `default`, run `porelo task start` and `porelo approve` in your checkout.
For your own committed project file, set `$XDG_DATA_HOME` to the data directory containing `myproject`, then use:

```
porelo task start --project myproject --repository myproject
porelo gate review -p myproject -r myproject myproject
porelo gate approve -p myproject -r myproject --commit <full-id> myproject --upstream ~/myproject --branch porelo/myproject
git -C ~/myproject merge porelo/myproject
```

The work arrives on `porelo/myproject`, and the merge brings it into your checkout.

## When something is blocked

You want your build to reach a host. An undeclared host can appear as:

```
Could not resolve host: repo.maven.apache.org
```

1. Inspect the available sets and the project's access.
2. Preview or add the destinations you need:

```
porelo shield sets                                # the curated host lists, e.g. maven, nodejs
porelo shield egress                              # what this project may reach, and who decided
porelo shield egress --add-set maven --dry-run    # the hosts it would open, and what to write
porelo shield egress --add-set maven --add-domain nexus.corp.example
```

3. Write the shown `egress` section into `project.yml`, commit it, and start the next task.

For example, the last command shows the Maven hosts and `nexus.corp.example` to add.
See [what a task can reach](reach.md) for clearance prompts and network bounds.

## Removing Porelo

You want to remove Porelo from your account and machine.

1. See what blocks it and what would be lost: `porelo setup --uninstall --json`.
2. Take Porelo off your account. This removes your vault, tasks and copies of projects for good:

```
porelo setup --uninstall
```

3. Remove the packages with your package manager: `sudo apt purge porelo 'porelo-agent-*'` on Debian and Ubuntu,
   or `sudo dnf remove porelo 'porelo-agent-*'` on Fedora and RHEL 10.

Nothing is removed while a task runs or work waits. See
[what goes and what remains](getting-started-details.md#removing-porelo).

## Snapshots

You want to know which builds you get, or to follow releases only.

- **Both sources:** the commands in [1. Install](#1-install) name `releases`, the released versions, and `snapshots`,
  the builds of `main`. The package manager selects the newer available version.
- **Only one source in your file?** Run the commands in [1. Install](#1-install) again. They write the same file with both.
- **Releases only, on Debian and Ubuntu:** delete the line with `snapshots main` from
  `/etc/apt/sources.list.d/porelo.list`, then run `sudo apt update`.
- **Releases only, on Fedora and RHEL 10:** delete the section `[porelo-snapshots]` from `/etc/yum.repos.d/porelo.repo`.

An installed snapshot stays until a newer release comes.
See [snapshot version ordering and downgrades](getting-started-details.md#snapshots) to return to a release at once.
