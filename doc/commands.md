# Porelo Commands

Choose [a job](#for-a-given-job) below, then use its command. A task is an agent’s workspace in a container.
The gate holds pushed work for review; the vault stores credentials.

In detail: [Porelo Commands in detail](commands-details.md).

## For a given job

You want to find the command for your next step. For example, run `porelo task list` to see your tasks.
Use a task name from that list wherever an example says TASK.
Use a project name from `porelo project list` wherever it says PROJECT.

| You want to… | Go to |
|---|---|
| Set up your account | [setup](#setup), [doctor](#doctor), [installation](#installation) |
| Choose an agent or provider | [agents](#agents), [providers](#providers), [ecosystems](#ecosystems) |
| Sign in and store credentials | [vault](#vault), [credentials](#credentials), [host](#host) |
| Start, find or stop work | [task](#task), [panic](#panic), [lift](#lift) |
| Bring work back to your checkout | [approve](#approve) |
| Review and send work upstream | [gate](#gate), [review](#review), [forge](#forge), [build](#build) |
| Change which hosts a task can reach | [shield](#shield) |
| Read or send messages | [talk](#talk) |
| Manage projects and membership | [project](#project), [org](#org) |
| Manage your card and keys | [identity](#identity), [card](#card) |
| Check signatures at a host forge | [commit](#commit) |
| Check recorded events | [events](#events) |
| Send task records to your own collector | [telemetry](#telemetry) |
| Clean up or save records | [prune](#prune), [clear](#clear), [tighten](#tighten), [keep](#keep) |
| Hold a part of the installation, or see who holds it | [feature](#feature) |
| Connect a client or set up TAB completion | [daemon](#daemon), [service](#service), [completion](#completion) |

For all options of a command, use `porelo <command> --help`.
Project settings are in [the project file](project-file.md).

## build

You want to see whether a branch built successfully.
Run `porelo build status -p PROJECT --branch=BRANCH`.
The result shows the branch’s commit, build result, runs and jobs.

Choose `--branch` or `--commit` for the build you want.
Use `-p`/`--project` and `-r`/`--repository` to choose its project and repository.

- `--logs=failure`: show failed jobs’ logs.
- `--logs=all`: ask for every job’s log.
- `--logs=none`: ask for no logs.
- `--json`: print the result for a program.

| Command | What you get |
|---|---|
| `porelo build status -p PROJECT [-r REPOSITORY] --branch=BRANCH` | Shows the branch, build result, runs and jobs. |
| `porelo build status -p PROJECT [-r REPOSITORY] --commit=SHA` | Shows the build result for a full commit ID. |

[Options and behavior](commands-details.md#build).

## task

You want to start work in your checkout and return to it later.

1. Run `porelo task start` in the checkout. Porelo names the task and opens its session.
2. Press Ctrl+b then d to leave the session. The task stays available.
3. Run `porelo task list` to find it, then `porelo task attach TASK` to return.
4. Run `porelo task stop TASK` to stop it and keep its workspace.

To work in a named project, use `porelo task start -p PROJECT -r REPOSITORY`.
The task works on that repository.

Choose start options for the job:

| You want to… | Option |
|---|---|
| Choose a project and repository | `-p PROJECT`, `-r REPOSITORY` |
| Choose an agent, provider or model | `--agent`, `--provider`, `--model` |
| Choose reasoning effort or the sub-agent limit | `--effort VALUE`, `--subagents` |
| Use a short container name | `--short NAME` |
| Open a shell | `--attach shell` |
| Stop and keep the task when its shell exits | `--stop-on-exit` |
| End the session and stop the task when its agent ends | `--end-with-agent` |
| End the task once its agent has ended and nothing of it is held or waiting | `--end-when-settled` |
| Run with a prompt | `-P`/`--prompt` |
| Return when the task is ready | `--detach` |
| Remove the container when you leave | `--rm` |
| See all findings at a first start | `--notes` |
| Supply declared values | `--set NAME=VALUE`, `--set NAME`, `--set-file FILE`, `--set-env` |
| Name the forge branch or starting branch | `--branch NAME`, `--from` |
| Work on several repositories in a new checkout | `--source ADDRESS[@BRANCH][=DIRECTORY]`, `--checkout [FOLDER/]NAME` |
| Read all project repositories | `--all-repositories` |
| Read one repository | `--read-only` |
| Exchange files with the task in a directory of its host, which is potentially insecure | `--host-directory DIR`, `--accept-reminder` without a terminal |
| Give text files at the start | `--given <name>=<file>` |
| Skip the message filter for given files | `--no-screen-given` |
| Ask for a text file back | `--result NAME` |
| Choose what the task may call of a signed service or an outside MCP server | `--grant-tool SERVICE=NAME`, `--grant-pattern SERVICE=REGEX`, `--grant-access SERVICE=read\|write` |
| Choose run permissions and review work | `--right NAME`, `--read-landed TASK`, `--place URL\|own\|push:NAME[@COMMIT]` |
| Try waiting work without an agent | `--no-agent`, `--place push:NAME@COMMIT`, `--detach --json` |
| Start a task once for a caller's key | `--caller-key KEY` |
| Put the task into a conversation of its project | `--conversation NAME` |
| Choose the credential kind | `--credential-type` |
| Restart tasks interrupted by reboot | `--restarted` |
| Preview a start or control its questions | `--dry-run`, `--no-input`, `--yes` |
| Choose gate or upstream behavior | `--no-gate`, `--upstream` |
| Send one task's pushes on at once, without your approval | `--online`, in `default` alone |

`--stop-on-exit` and `--end-with-agent` are off by default. `--end-with-agent` implies
`--stop-on-exit` and leaves no shell after the agent. Both choices stay with the task when you
attach again. Detaching, closing the terminal, or interrupting keeps the task running, and so
does any other window of the session that is still open. Neither goes with `--rm`. Both are a convenience for the person, not a limit on the agent: a
process in the task can keep it from stopping, and `porelo task stop` is the way to be sure.

`--end-with-agent` only goes with an agent session: it is refused, with exit code 64, for a task
started with `--attach shell` or with `--prompt`, which have no agent whose end could end the
session. An agent that a signal ended (exit code 128 or more) is reported as interrupted, naming
the agent, with the task still running; a detach is reported as detached.

`--end-when-settled` ends the task by itself once its agent has ended and nothing of it is held, waiting,
or released and not yet sent. It stops and keeps the task, or removes it with `--rm`. It works with an
agent session and with `--prompt`, and whether or not your terminal is still open.
[When a task ends by itself](commands-details.md#when-a-task-ends-by-itself) says what keeps it.

Other task options:

- `porelo task refresh TASK` updates the gate’s source and tells the agent to fetch it.
- `porelo task logs TASK gate.log -f` follows a log.
- `porelo task logs TASK task.log -f` shows what an unattended agent is doing, in lines to read.
- `porelo task stop --all` stops every task and helper.
- `porelo task remove TASK --rescue` pushes unpushed work to the gate before removal.
- `porelo task remove TASK --force` removes the task and discards its work.
- `--no-input` controls questions during removal.
- For `clearance`, MODE is `prompt`, `allow`, `deny` or `off`.

To look at a web interface a task serves, run `porelo task port TASK 8080`. The task's port 8080
answers on `127.0.0.1` and `::1` of this machine only, never on its other addresses, until you press
Ctrl+C, run `porelo task port TASK 8080 --stop`, or stop the task. `--local PORT` chooses the port on
this machine, 1024 or above, and `0` takes any free one; without it, the task's port is taken, or any
free one when the task's port is below 1024. A port that is taken is refused, and so is a second
forward of the same port of the task. Each forward opened and closed is a line in
`$XDG_STATE_HOME/porelo/ports.log`, naming who ran it, the task and both ends; a forward whose
command was killed is journaled closed by the next forward of that port.

**A page opened from that address runs the agent's code in your browser, with your network and past
the task's egress policy.** The command says so before it prints the address. Open it only to look at
work you chose to look at. Only the account that opened the forward reaches the port: a connection
another account opens is closed before it reaches the task and journaled as `refused` with its uid.
Every program of your own account still reaches it, a page served there shares the browser's cookies
of every other site on `127.0.0.1` and `localhost`, and a page elsewhere can read it through DNS
rebinding. See [security](security.md#a-page-opened-from-a-task).

The `watch-builds` and `check-certificate` commands in the table are helpers run by Porelo or the host.

| Command | What you get |
|---|---|
| `porelo task start [TASK]` | Creates a task or starts a stopped one. |
| `porelo task list [--json]` | Shows tasks and what each is doing, and the starts under way or failed; `--json` adds what holds your unattended starts. |
| `porelo task status TASK [--json]` | Shows one task and its work. |
| `porelo task records --project PROJECT --since TIME [--json]` | Shows task records for a project. |
| `porelo task reports TASK [--after N] [--json]` | Shows what a task reported back. |
| `porelo task shown TASK [--save DIR] [--json]` | Lists the pictures a task showed and saves Porelo's copies. |
| `porelo task logs TASK [LOG]` | Shows the task helpers’ logs. |
| `porelo task logs TASK --zip [FILE] [--with-agent-output]` | Saves logs and task information in an archive. |
| `porelo task attach TASK` | Opens the task’s session; Ctrl+b then d leaves it. |
| `porelo task stop TASK` | Stops the task and keeps its workspace. Writes the end of its work record when that is still open, whether or not its container ran; an end a run already wrote is kept. Exits 70 when a process survived or when the end could not be written. |
| `porelo task remove TASK` | Removes the task and its workspace. |
| `porelo task label TASK [CAPTION]` | Sets a caption for the task. |
| `porelo task give TASK FILE [--as NAME]` | Gives a file to the task to read. |
| `porelo task take-back TASK NAME` | Takes a file back. |
| `porelo task files TASK` | Lists files given to the task. |
| `porelo task take-out TASK PATH [DESTINATION]` | Takes a file out of a task into a new file, after a reminder. |
| `porelo task port TASK PORT [--local PORT] [--stop]` | Opens a port of the task on this machine's loopback until interrupted. |
| `porelo task view TASK --stdio` | Joins a viewer to the task's screen, for a viewer that starts it here or over ssh. |
| `porelo task subtrees [-C PATH] [--json]` | Shows the repositories a checkout holds as subtrees and whether each moved. |
| `porelo task subtrees pull DIRECTORY...` | Brings subtrees up to their confirmed sources. |
| `porelo task subtree-source keep DIRECTORY --address ADDRESS [--branch BRANCH]` | Confirms where a subtree comes from. |
| `porelo task subtree-source forget DIRECTORY` | Forgets where a subtree comes from. |
| `porelo task watch-builds TASK ...` | Helper: delivers build results to the task. |
| `porelo task prepare -p PROJECT [-r REPOSITORY]` | Builds a task image without starting a task. |
| `porelo task clearance TASK MODE` | Chooses how blocked connections are handled. |
| `porelo task start TASK --host LOGIN@HOST --project PROJECT ...` | Starts a task on a host over SSH. |
| `porelo task certify TASK [--until TIME] [--host LOGIN@HOST --project PROJECT]` | Renews the certificate for a task’s signing key, for the usual time or until an end you name. |
| `porelo task certify --stock PROJECT --for PURPOSE --count N --until TIME (--repository REPOSITORY... \| --whole-project) [--host LOGIN@HOST]` | Certifies task keys ahead for one purpose, released for the repositories named; `--end` alone drops what is left. |
| `porelo task certificate FINGERPRINT [--json]` | Shows which task a certificate belongs to, and what a stock's key was released for. |
| `porelo task check-certificate --task TASK --login LOGIN --keys FILE [--krl FILE] [--most-days DAYS] [--json]` | Host helper: checks a task certificate. |

[Options and behavior](commands-details.md#task).

## shield

You want to let a task reach a service.

1. Run `porelo shield sets` to see named sets of allowed hosts.
2. Run `porelo shield egress -p PROJECT --add-set maven --dry-run` or
   `porelo shield egress -p PROJECT --add-domain example.com --dry-run`.
   The result shows the hosts and the `egress` section.
3. Put that section in `project.yml`.

For a running task, `porelo task clearance TASK prompt` asks you about blocked connections.

For `egress`, choose from these options:

- `--add-set maven` or `--add-domain example.com`: add a set or host.
- `--dry-run`: show the proposed project settings.
- `--task`: change a running task.
- `--also-project`: also print the section for the project file.

The `read`, `watch` and `serve` commands are task helpers. The watcher’s `--pid` names its task’s process.
See [the firewall](security.md) for how access is checked.

| Command | What you get |
|---|---|
| `porelo shield egress` | Shows or changes the hosts a task can reach. |
| `porelo shield sets` | Lists named sets of allowed hosts. |
| `porelo shield subscribe` | Follows blocked connections. |
| `porelo shield read` | Task helper: reads blocked connections. |
| `porelo shield watch` | Task helper: asks about blocked connections. |
| `porelo shield serve` | Task helper: answers name lookups and carries web connections. |
| `porelo shield hold` | Task helper: holds the task's ports on this host. |

[Options and behavior](commands-details.md#shield).

## host

You want to open a host’s vault from your own machine.
Run `porelo host unlock example.org --host-key SHA256:... --login <account>` with the host’s verified fingerprint.
Porelo reports the vault’s state.

For `host unlock`, choose:

- `--key SHA256:...`: select your key when your SSH agent holds several.
- `--previous-key FP`: change keys and keep the entries.
- `--remote-porelo PATH`: select the host’s executable.
- `--yes`: allow a vault reset for another key, losing its sign-ins.
- `--json`: print the result for a program.

| Command | What you get |
|---|---|
| `porelo host unlock <host> --host-key SHA256:... --login <account>` | Opens the host’s vault with your local SSH key. |
| `porelo host whoami [--json]` | Shows the host account and its daemon socket. |
| `porelo host give-up <host> [--json]` | Removes the host’s read keys at the central forge and its saved identity. |
| `porelo host forge-token [--if-forge]` | Stores your host forge token in the vault. |
| `porelo host follow` | Shows the result of following the organization now. |
| `porelo host push <project> [<repository>...]` | Pushes approved work from the host to central. |
| `porelo host pull <project> [<repository>...]` | Brings central work into the host’s copy. |
| `porelo host central-state <project> [--json]` | Shows how the host’s repositories stand against central. |
| `porelo host stop-secrets [--stdin] <need>...` | Supplies the secrets a host stop asks for. |

[Options and behavior](commands-details.md#host).

## vault

You want to sign in and make the credential available to a task.

1. Run `porelo providers` to find the provider name.
2. Choose how to store the credential:
   - `porelo vault login AGENT` runs the agent’s sign-in, which Porelo renews.
   - `porelo vault import AGENT` copies an API key the agent holds on this machine.
   - `porelo vault put NAME` reads a value from standard input.
3. Run `porelo vault list`. It shows each stored entry as a section of its own, never a value.

Use `porelo vault unlock` to open the vault and `porelo vault lock` to close it.
A host's vault, opened with `porelo host unlock`, stays open when Porelo is updated or its daemon restarts. It shuts
when you lock or clear it, or when the host reboots.
`porelo vault status` shows its state.

Additional choices:

- `vault init --passphrase-stdin` and `vault unlock --passphrase-stdin` read the passphrase from a pipe.
- `vault init --share-stdin` and `vault unlock --share-stdin [--json]` use a host share.
- `porelo vault unlock --for 30m` keeps the passphrase for a chosen period.
- `vault put --from-file` reads a credential from a file.
- `vault credential --for <url>` supplies the credential git needs at an HTTPS address, or an HTTP one on the loopback.
- `vault agent --for <url>` serves the one ssh key git needs at that repository.

The `serve`, `repositories`, `agent` and `credential` commands are helpers.
See [credentials](credentials.md) for sign-in and vault storage.

| Command | What you get |
|---|---|
| `porelo vault init` | Creates a vault. |
| `porelo vault rekey --share-stdin [--json]` | Changes the key used to open a host vault. |
| `porelo vault login [AGENT]` | Runs an agent’s sign-in and saves its credential. |
| `porelo vault renew NAME` | Marks a sign-in for renewal. |
| `porelo vault import [AGENT] [--provider NAME]` | Copies an API key an agent holds into the vault. |
| `porelo vault put NAME` | Reads and stores a value from standard input. |
| `porelo vault authorize NAME` | Shows a link and code, or uses a browser, to authorize access. |
| `porelo vault list [--json]` | Lists what is stored and where each value lies; `--json` prints it as one JSON array. |
| `porelo vault remove NAME [--without-revoking]` | Removes a stored credential. |
| `porelo vault unlock` | Opens the vault for later commands. |
| `porelo vault lock` | Locks the vault. |
| `porelo vault status [--json]` | Shows whether the vault is open, shut or absent. |
| `porelo vault passphrase` | Changes the vault passphrase. |
| `porelo vault devices` | Lists the ways to open the vault. |
| `porelo vault revoke ID` | Removes a device’s access. |
| `porelo vault clear [--yes] [--dry-run] [--force] [--json]` | Lists or removes the vault and its contents. |
| `porelo vault serve` | Task helper: brokers model credentials. |
| `porelo vault repositories` | Task helper: brokers package repository credentials. |
| `porelo vault agent --for URL` | Host helper: signs with the key git needs for that repository. |
| `porelo vault credential` | Git helper: supplies the credential for an address. |

[Options and behavior](commands-details.md#vault).

## approve

You want to bring a task’s pushed work back into the checkout it came from.

1. In that checkout, run `porelo approve` or `porelo approve TASK`.
   Porelo shows the waiting commit, its commits and the start of its diff.
2. Read the review and answer yes. The work appears on `porelo/TASK` in your checkout.

`porelo approve [TASK] [--commit ID] [--yes]` also supports scripts.
Use `porelo approve TASK --yes --commit ID` with the full commit ID you reviewed.

[Options and behavior](commands-details.md#approve).

## gate

You want to review a task’s push and send it upstream.

1. Run `porelo gate pending -p PROJECT` to see what waits.
2. Run `porelo gate review -p PROJECT NAME`. Read the commits, files and patch.
3. Run the printed approval command, such as
   `porelo gate approve -p PROJECT -r REPOSITORY --commit FULL_ID NAME`.
   On a host forge, the result includes the pull request’s URL.

To send work back instead, run `porelo gate reject -p PROJECT --commit FULL_ID NAME` with the commit you reviewed.
The task receives the rejection.

Use `-p PROJECT` and `-r REPOSITORY` to choose a repository for pending work, reviews, comments, checkouts, approvals, rejections, backups and restores.
For a reply, `--reply-to=THREAD` replaces the comment’s path, side and lines.

- `gate protect --remove` removes the installed check.
- `--no-verify` bypasses a Git pre-push hook.

| Command | What you get |
|---|---|
| `porelo gate pending` | Lists work waiting for review. |
| `porelo gate review NAME [--against=REF] [--ignore-line-endings] [--commit=ID]` | Shows the commits, files and patch to review. |
| `porelo gate comment NAME -p PROJECT [--repository REPO] --commit=ID --path=PATH --side=old\|new --lines=START[-END] --text=TEXT [--replacement-file=FILE]` | Adds a comment or proposed replacement to reviewed lines. |
| `porelo gate comments NAME [--json] [--cursor=CURSOR]` | Shows comment threads. |
| `porelo gate resolve NAME THREAD [--reopen]` | Resolves or reopens a thread. |
| `porelo gate held [TASK] [--json]` | Shows items waiting for your decision. |
| `porelo gate edit TASK ID --digest=DIGEST` | Changes the text of a held comment or reply, read from standard input. |
| `porelo gate decide TASK ID release\|refuse\|pass\|dismiss --digest=DIGEST` | Decides a held item. |
| `porelo gate checkout NAME` | Opens a copy of waiting work to read. |
| `porelo gate approve NAME [--branch=NAME] [--commit=ID] [--signed]` | Sends the reviewed commit to the task’s upstream branch. |
| `porelo gate reject NAME --commit=ID [--reason] [--force]` | Discards the reviewed commit and tells the task. |
| `porelo gate protect` | Adds a pre-push check to a checkout. |
| `porelo gate check` | Runs the pre-push check. |
| `porelo gate backup` | Saves a mirror as a verifiable bundle. |
| `porelo gate restore` | Restores a mirror from a bundle. |
| `porelo gate serve [--pinned REF --pinned-repository DIR]` | Task helper: serves the task’s Git repository. |

[Options and behavior](commands-details.md#gate).

## forge

You want to list the forge hosts used for pull requests.
Run `porelo forge list`. It shows the hosts and installed forge adapters.
A forge is the service that hosts a repository and its pull requests.

| Command | What you get |
|---|---|
| `porelo forge list [--json]` | Lists installed adapters and the services they describe. |

[Options and behavior](commands-details.md#forge).

## review

You want an agent to review a pull request.

1. Go to your checkout of the repository, on the pull request's branch.
2. Run `porelo review`.
3. Read the comments the agent wrote, and release or reject each one.

Name the pull request's address when you stand on another branch: `porelo review URL`.

You want to see which review points still need an answer.
Run `porelo review open -p PROJECT --gate-push NAME`.
The result shows open points and the review’s decision.

| Command | What you get |
|---|---|
| `porelo review [URL] [-P TEXT] [--online] [--agent NAME]` | Has an agent review a pull request of the checkout you stand in. |
| `porelo review open -p PROJECT (--gate-push NAME [--repository REPO] \| --pull-request URL \| --own-pull-request) [--task TASK] [--json]` | Shows open review points and the review’s decision. |

[Options and behavior](commands-details.md#review).

## credentials

You want to check how this machine signs in to a repository.
Run `porelo credentials check URL` with its address.
Porelo shows the credential it uses and checks access to the Git repository.

For `declare`, choose a source with `--vault`, `--file`, `--env` or `--agent`.
For `try-push`, choose `--agent --key FINGERPRINT` or `--file PATH`.

| Command | What you get |
|---|---|
| `porelo credentials list [--json]` | Lists how this machine signs in to destinations, as `porelo vault list` does; `--json` prints the records as one JSON array. |
| `porelo credentials declare --id ID --instance ADAPTER@ADDRESS --holder KIND --kind KIND` | Records a credential for an instance and its holder, and stores its secret from standard input. |
| `porelo credentials sign-in --instance ADAPTER@ADDRESS [--id ID] [--account LOGIN]` | Signs you in at a forge instance and stores the token it grants as your credential. |
| `porelo credentials check URL [--no-connect]` | Checks which credential an address uses. |
| `porelo credentials forget ID` | Forgets a credential record. |
| `porelo credentials keys` | Lists available SSH keys and their fingerprints. |
| `porelo credentials try-push URL --repository PATH --refspec SOURCE:refs/heads/BRANCH` | Checks whether a selected SSH key can push. |
| `porelo credentials trust-host HOST[:PORT] [--fingerprint=SHA256:...] [--json]` | Shows a host key for you to check and confirm. |

[Options and behavior](commands-details.md#credentials).

## card

You want to check a card against a key you trust.
Run `porelo card verify CARD --pinned SHA256:...` for a person’s card,
or `porelo card verify-host CARD --signer SHA256:...` for a host’s card.
The result says whether the card is accepted.

| Command | What you get |
|---|---|
| `porelo card verify CARD --pinned SHA256:... [--earlier CARD]... [--krl FILE] [--json]` | Checks a person’s card against a trusted key. |
| `porelo card make-host --host NAME --address ADDRESS --ssh-port PORT --ssh-host-key FILE [--service NAME=PORT:OPENS]... (--key FILE \| --agent-key FINGERPRINT\|PUBFILE)` | Prints a signed host card. |
| `porelo card verify-host CARD --signer SHA256:... [--json]` | Checks a host card against its admin’s key. |

[Options and behavior](commands-details.md#card).

## identity

You want to see your card and whether your signing key is available.
Run `porelo identity show`. It shows the card and where it stands.
Run `porelo identity keys` to list the keys your SSH agent serves.
`create`, `renew`, `rotate`, `revoke` and `backup-key` also take the forge's token as [`org`](#org) does.

| Command | What you get |
|---|---|
| `porelo identity show [--json]` | Shows your card and where it stands. |
| `porelo identity keys [--json]` | Lists the keys your SSH agent serves. |
| `porelo identity propose [--forge URL] [--json]` | Shows suggested card fields and their sources. |
| `porelo identity create --login LOGIN [--name NAME] [--email EMAIL] --key FINGERPRINT\|PUBFILE\|--keepassxc DATABASE [--entry GROUP/NAME] [--id ID] [--base REVISION] [--json]` | Creates your first card, or keeps the one you already have in the organization. |
| `porelo identity renew [--id ID] [--base REVISION] [--json]` | Renews your card. |
| `porelo identity rotate --key FINGERPRINT\|PUBFILE\|--keepassxc DATABASE [--entry GROUP/NAME] [--id ID] [--base REVISION] [--json]` | Changes the key on your card. |
| `porelo identity revoke --lost [--login LOGIN] --key FINGERPRINT\|PUBFILE\|--keepassxc DATABASE [--entry GROUP/NAME] [--dry-run] [--id ID] [--json]` | Creates a replacement card for a lost key. |
| `--keepassxc DATABASE [--entry GROUP/NAME]` on `identity create`, `rotate` and `revoke --lost` | Creates a key in KeePassXC for one of these commands. |
| `porelo identity backup-key (--organization \| --host HOST) (--out FILE \| --use FILE --card NEW_CARD) [--base REVISION] [--id ID] [--json]` | Makes or uses an offline backup key. |

[Options and behavior](commands-details.md#identity).

## org

You want to find your organization’s people, projects and hosts.
Run `porelo org`. The result lists them and your roles.
See [who may do what](roles.md) before changing membership.

For changes, `--base REVISION` names the state you read, `--id ID` names the change,
and `--json` prints its result for a program.
On a computer without a Porelo-Vault, a change of a private organization takes the forge's token once:
`--ask-token` asks for it, `--token-from-keepassxc FILE` reads it from your KeePassXC database.
The `fetch` and `signers` commands are host helpers.

| Command | What you get |
|---|---|
| `porelo org [--json] [--refresh\|--repositories [--ask-token\|--token-from-keepassxc FILE]]` | Shows the organization’s people, projects, hosts and roles; `--repositories` also counts each project’s repositories anew. |
| `porelo org card LOGIN [--json]` | Shows a person’s filed card. |
| `porelo org leave [--base REVISION] [--id ID] [--json]` | Withdraws your card and leaves the organization on this machine. |
| `porelo org host-card HOST [--json]` | Shows a host’s filed card. |
| `porelo org fetch --host HOST --settings FILE --ssh-key FILE --known-hosts FILE --pin FILE [--since REVISION] --json` | Host helper: fetches and checks organization state. |
| `porelo org signers --state FILE --project PROJECT --json` | Host helper: produces project signing keys. |
| `porelo org add-read-key --settings FILE --key FILE --json` | Adds a host’s read-only deploy key. |
| `porelo org remove-read-key --settings FILE --key FILE [--json]` | Removes a host’s read-only deploy key. |
| `porelo org create ADDRESS [--forge-adapter NAME] [--id ID] [--replace]` | Creates the organization in an empty forge repository. |
| `porelo org create ADDRESS --check [--forge-adapter NAME] [--replace] [--json]` | Shows what creating the organization needs. |
| `porelo org owner add LOGIN`, `porelo org owner remove LOGIN` | Adds or removes an owner. |
| `porelo org admin add LOGIN`, `porelo org admin remove LOGIN` | Adds or removes an Organization Admin. |
| `porelo org join [--withdraw] [--json]` | Files or proposes your card. |
| `porelo org person proposals [--json]` | Lists proposed cards. |
| `porelo org person accept LOGIN [--json]`, `porelo org person decline LOGIN [--json]` | Accepts or declines a proposed card. |
| `porelo org person revoke LOGIN`, `porelo org person replace LOGIN --card FILE` | Revokes or replaces a person’s card. |
| `porelo org project add PROJECT --admin LOGIN [--create-repository [--review required\|optional]]`, `porelo org project remove PROJECT`, `porelo org project admin PROJECT LOGIN` | Adds or removes a project, or names its first admin. |
| `porelo org host add HOST --admin LOGIN`, `porelo org host remove HOST` | Adds or removes a host. |
| `porelo org host change HOST [--address A] [--ssh-port P] [--host-key K] [[--service NAME=PORT:OPENS]... \| --no-services]]` | Changes a host’s card. |
| `porelo org host refresh HOST [--json]` | Shows the host’s result after receiving the organization token. |
| `porelo org host admin add HOST LOGIN`, `porelo org host admin remove HOST LOGIN` | Adds or removes a host admin. |
| `porelo org host carry HOST PROJECT [--repository NAME]...`, `porelo org host uncarry HOST PROJECT [--repository NAME]...` | Chooses which projects or repositories a host carries. |

[Options and behavior](commands-details.md#org).

## commit

You want to check a push at a host forge.
The forge’s pre-receive hook runs
`porelo commit verify --repository GIT-DIR --signers FILE --certifiers FILE` with the push on standard input.
It reports each refused commit on standard error.

| Command | What you get |
|---|---|
| `porelo commit verify --repository GIT-DIR --signers FILE --certifiers FILE [--krl FILE] [--certificates FILE] [--json \| --json-lines]` | Checks every new commit’s signature. |

[Options and behavior](commands-details.md#commit).

## talk

You want to read a message that waits for your decision.

1. Run `porelo talk held TASK` to list the messages.
2. Run `porelo talk read TASK ID` to read one in full.
3. Run `porelo talk release TASK ID`. Porelo reports whether the message was released or delivered.

To refuse the message and tell its sender, add `--refuse`.

Here TASK is the container name shown by `porelo task list`.

| Command | What you get |
|---|---|
| `porelo talk peers --project=NAME` | Lists peers the project’s tasks can address. |
| `porelo talk held TASK [--json]` | Lists held or unsendable messages. |
| `porelo talk read TASK ID` | Shows a held message in full. |
| `porelo talk release TASK ID [--refuse] [--reason]` | Releases or refuses a held message. |
| `porelo talk hold TASK PEER [--release] [-p PROJECT]` | Holds or releases a peer’s messages. |
| `porelo talk say TASK PEER [--kind=KIND] [--context=ID]` | Reads your message to a peer from standard input. |
| `porelo talk tell TASK` | Reads your words for a task from standard input. |
| `porelo talk pass TASK [--project NAME]` | Moves messages along once. |
| `porelo talk log TASK [--json]` | Shows what happened to messages. |
| `porelo talk verify TASK` | Checks the saved message record. |
| `porelo talk machine` | Shows this machine’s transport login. |
| `porelo talk join --project PROJECT --conversation NAME PERSON` | Creates a person’s conversation account. |
| `porelo talk members --project PROJECT --conversation NAME` | Lists people in the conversation. |
| `porelo talk remove --project PROJECT --conversation NAME PERSON` | Removes a person from the conversation. |

[Options and behavior](commands-details.md#talk).

## agents

You want to choose an installed agent.
Run `porelo agents`. It lists the agents on this machine.

- `--verbose` shows what each agent needs to reach and its reasoning efforts.
- `--supply-chain` shows what the agent’s installation pins.
- `--json` gives a program the list.
- `--directory=<path>` selects a directory.

Command: `porelo agents [--verbose] [--supply-chain] [--json] [--directory=<path>]`.

[Options and behavior](commands-details.md#agents).

## ecosystems

You want to see which build files Porelo can read.
Run `porelo ecosystems`. It lists installed ecosystem adapters, their paths and whether they are usable.

| Command | What you get |
|---|---|
| `porelo ecosystems [--json]` | Lists installed adapters that read build files. |

[Options and behavior](commands-details.md#ecosystems).

## project

You want to find a project and read its settings.

1. Run `porelo project list`. It shows your organization’s projects, local projects and `default`.
2. Run `porelo project show PROJECT`. It shows the project and any available repository details.

To draft settings for a checkout, run `porelo project init CHECKOUT`.
The result includes a `project.yml` draft.

```
porelo project list [--json]
porelo project show PROJECT [--json]
porelo project remove NAME [--dry-run] [--force] [--json]
porelo project clear NAME [--yes] [--dry-run] [--force]
porelo project default [list [--json] | add ADDRESS [--name=NAME] | remove NAME]
porelo project secret-known PROJECT PATH:LINE [--repository NAME] [--from BRANCH]
```

For changes, `--base REVISION` names the state you read, `--id ID` names the change,
and `--json` prints its result for a program.
`member`, `create-repository` and `address` also take the forge's token as [`org`](#org) does.

| Command | What you get |
|---|---|
| `porelo project member add PROJECT LOGIN --role admin\|developer`, `porelo project member remove PROJECT LOGIN`, `porelo project member role PROJECT LOGIN admin\|developer`, `porelo project member lock PROJECT LOGIN`, `porelo project member unlock PROJECT LOGIN` | Adds, removes, changes, locks or unlocks members. |
| `porelo project init CHECKOUT [--name NAME] [--json] [--project PROJECT [--yes]] [--central ADDRESS] [--upstream ADDRESS] [--review required\|optional]` | Prints a draft project file for a checkout. |
| `porelo project repository add PROJECT NAME --upstream ADDRESS [--central ADDRESS] [--review required\|optional]`, `porelo project repository change PROJECT NAME [--upstream ADDRESS] [--central ADDRESS] [--review required\|optional]`, `porelo project repository remove PROJECT NAME` | Shows repository entries to write into the project file. |
| `porelo project sign PROJECT [--full] [--yes --base REVISION] [--id ID] [--json]` | Shows what changed in a project file since it was last signed, then signs it with your approval. |
| `porelo project sign-repository-file PROJECT REPOSITORY [--full] [--yes --base REVISION] [--id ID] [--json]` | Shows what changed in a repository’s settings since they were last signed, then signs them with your approval. |
| `porelo project sign-repository-file [-C PATH] [--full] [--yes --base REVISION] [--id ID] [--json]` | Shows and signs repository settings through your registered checkouts. |
| `porelo project review PROJECT [NAME] required\|optional` | Shows the review setting to write into the project file. |
| `porelo project verify --repository GIT-DIR --signers FILE [--json]` | Host helper: checks a project file and its signature. |
| `porelo project create-repository PROJECT [--review required\|optional]` | Creates a private project repository and its first file. |
| `porelo project address PROJECT ADDRESS` | Files or changes a project’s repository address. |
| `porelo project show PROJECT [--json] [--refresh]` | Shows a project and any available repository details. |

[Options and behavior](commands-details.md#project).

## providers

You want to find the name under which to store a model credential.
Run `porelo providers`. It lists the providers, which agents use them and what the vault holds for each.

[Options and behavior](commands-details.md#providers).

## setup

You want to prepare your account to run tasks.

1. Run `porelo setup` at a terminal. It sets up the container hooks, starts the daemon and creates the vault as needed.
2. Read the final line. It says whether the account is ready.
3. Run `porelo doctor` to see the checks and any next steps.

Prepare the machine itself as described in [running Porelo](running.md#preparing-a-machine).

```
porelo setup [--hooks-only] [--uninstall [--json]]
porelo setup --organization ADDRESS [--forge-adapter NAME] [--replace] [--ask-token|--token-from-keepassxc FILE] [--json]
porelo setup [--organization-checkout PATH] [--project-checkout PROJECT=PATH]... [--json]
```

- `--hooks-only`: register the container hooks.
- `--uninstall`: take Porelo off this account, with its vault, tasks and copies of projects, unless something blocks it;
  with `--json`, only say what blocks that and what is lost.
- `--organization ADDRESS`: use an organization; `--replace` replaces the one configured here.
- `--forge-adapter NAME`: name the adapter of the organization’s forge, where several installed ones fit its address.
- `--ask-token`: type the forge's token for the first read of the organization; it is kept nowhere.
- `--token-from-keepassxc FILE`: read that token from the entry `forge-central-token` of your KeePassXC database.
- `--organization-checkout PATH` and `--project-checkout PROJECT=PATH`: record your checkouts for signing repository settings.
- `--json`: print the result for a program.

[Options and behavior](commands-details.md#setup).

## events

You want to see recorded approvals, connections and other task events, or when a task ran, was stopped and removed.
Run `porelo events`. It prints this account’s event log.

- `porelo events [--since INSTANT]` selects where to begin.
- `porelo events --verify` checks the saved log against the system journal.

[Options and behavior](commands-details.md#events).

## telemetry

You want a collector of your own to get when your tasks ran and what they used.
Run `porelo telemetry export add http://127.0.0.1:4318 --kind lifecycle --kind numbers --project PROJECT`.
From now on `porelod` sends these records. Without it nothing about a task's life is sent.

- `porelo telemetry export add ADDRESS --kind KIND --project PROJECT` names a collector, the kinds of records and the
  projects it gets. `--from NUMBER` sends older ones too.
- `porelo telemetry export status` shows what each collector got, what waits and what it refused.
- `porelo telemetry export remove ADDRESS` ends it.

[Options and behavior](commands-details.md#telemetry).

## doctor

You want to know whether this machine can run a task.
Run `porelo doctor`. Each check shows a state and, when needed, the next thing to do.

- `OK`: present and working.
- `DEGRADED`: works with a limitation shown on the line.
- `UNKNOWN`: the check could not tell.
- `MISSING`: a task lacks something it needs.

Use `--json` for a program, or `--color=always|never` to choose terminal colors.

[Options and behavior](commands-details.md#doctor).

## installation

You want to know what this machine carries of Porelo.
Run `porelo installation`. It names the installation, `minimal`, `local` or `host`, then each feature (`matrix`,
`forge`, `kvm`, `vm-pool`, `filter`, `gvisor`) with its state and every program that holds it.

Use `--json` for a program.

[Options and behavior](commands-details.md#installation).

## limits

You want a program that `porelod` does not start to follow this account's [time limits](limits.md).
Run `porelo limits --line`. It prints the limits line, the same one `porelod` hands on, for the program's
`--limits`.

[Options and behavior](commands-details.md#limits).

## settings

You want a program that asks no daemon to know this account's settings.
Run `porelo settings --json`. It prints how long certificates, cards and kept data last and where new checkouts go.

[Options and behavior](commands-details.md#settings).

## tighten

You want to fix file permissions reported by `porelo doctor` under `private files`.
Run `porelo tighten`. It makes the affected files private to your account and says what changed.

[Options and behavior](commands-details.md#tighten).

## prune

You want to remove files and records that no longer belong to anything.

1. Run `porelo prune --no-input` to see the list.
2. Run `porelo prune --yes` to remove the listed leftovers.

Add `--including-work` to include unreviewed pushes, stopped workspaces and held or unsent messages.

[Options and behavior](commands-details.md#prune).

## clear

You want to clear this account’s projects from a machine.

1. Run `porelo clear --dry-run` to see what would go.
2. Run `porelo clear --yes` to remove it. Each line says what was removed or kept.

Options: `--dry-run` previews the operation; `--force` also clears waiting work and running tasks.

[Options and behavior](commands-details.md#clear).

## panic

You want to stop all tasks and helpers.
Run `porelo panic` or `porelo task stop --all`.
Porelo stops them and keeps their workspaces.
It also reaches a task whose container a restart of the machine stopped but whose work record is still open,
and writes that record's end.
It exits 70 when a process survived or when an end cannot be written.
`porelo panic` also holds every unattended start of your account until you run `porelo lift emergency`;
`task stop --all` holds nothing.

Use `porelo panic --dry-run` to preview the stops.

[Options and behavior](commands-details.md#panic).

## lift

You want your account's unattended starts to go on after a restart of the host.
Run `porelo lift restart`. It needs neither the daemon nor an open vault.

You want them to go on after an emergency stop. Run `porelo lift emergency`.

While the host locks you or is taken down, it holds your unattended starts itself, with the reasons `lock` and
`down`. No `porelo lift` lets them go; the host lifts its hold when it admits you again or is up again.

[Options and behavior](commands-details.md#lift).

## keep

You want to save usage and work records in a directory of your choice.
Run `porelo keep <dir>`. The copies appear in `<dir>/usage/` and `<dir>/work/`.
Use `porelo keep --restore <dir>` to put them back before starting a task.

[Options and behavior](commands-details.md#keep).

## feature

You want to keep a part of the installation, such as the Matrix homeserver or a forge, from being taken out while a
program of yours needs it, or to see who holds one.
Run `porelo feature hold forge --why 'builds one repository' -- <command>`: the forge stays while the command runs.
Run `porelo feature holders` to see every holder and why; `--json` gives the same as one object.
A removal that runs as root takes a feature with `porelo feature take <feature> --until-pid <pid>`, and gives it back
with `porelo feature give-back <feature>` when it fails.

[Options and behavior](commands-details.md#feature). The contract for programs: [feature locks](feature-locks.md).

## daemon

You want to connect a client to the daemon over SSH.
Use `porelo daemon connect` as the SSH `ProxyCommand`.
It connects standard input and output to the daemon’s socket; see [the daemon](running.md#the-daemon).

[Options and behavior](commands-details.md#daemon).

## service

You want to connect a client to a service on a host.
Run `porelo service connect <name>` on the host over SSH.
The connection carries the service’s bytes on standard input and output.

Choose a name the host lists in its card and in its own service file: the host's card says each service's name, port and what a person's machine does with it, for example `forge-web`, `forge-git` or `transport`.

[Options and behavior](commands-details.md#service).

## completion

You want TAB to suggest names when using a copied binary.
Install the completion script for your shell:

```
porelo completion bash > $XDG_DATA_HOME/bash-completion/completions/porelo
porelo completion zsh  > <a-folder-in-your-fpath>/_porelo     # in $fpath before compinit
```

TAB then offers task and project names for commands that use them.

[Options and behavior](commands-details.md#completion).
