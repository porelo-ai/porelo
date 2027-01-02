# Decisions

The choices Porelo is built on, each with why it holds and, for an accepted risk, the exposure, why it stays and what
would change the answer.

| Subject | What holds | Link |
|---|---|---|
| Scanner reports use a bounded process | mandatory kernel CPU and memory limits, streaming projection, and atomic profile publication; no clearance authority | [entry](#scanner-reports-use-a-bounded-process) |
| **Tasks and containers** | | |
| A task has a CPU quota and may still read the host's cores | accepted: `getconf` and `sysconf` see the host; the quota throttles, and pids and memory remain bounded | [entry](#a-task-has-a-cpu-quota-and-may-still-read-the-hosts-cores) |
| A task is the container whose id Porelo recorded | never by name or label; a container with no record is acted on by nothing | [entry](#a-task-is-the-container-whose-id-porelo-recorded) |
| A start at a terminal goes into a running task | as `attach` does; an option of creation is refused by name; a script still gets 65 | [entry](#a-start-at-a-terminal-goes-into-a-running-task) |
| A host playbook reads Porelo as a contract | `vault status` by exit code, `--json` answers; the machine file holds a host's keys, and the host installs every agent and starts no task | [entry](#a-host-playbook-reads-porelo-as-a-contract) |
| Waiting for a person is never inferred from silence | working and idle are observed from output; waiting only where something declares it; no status channel out of the container | [entry](#waiting-for-a-person-is-never-inferred-from-silence) |
| Nothing comes back by itself after a reboot | only `start` or the person's Go on brings a task back; no surprise restarts, no vault prompt at boot | [entry](#nothing-comes-back-by-itself-after-a-reboot) |
| After a restart of the host unattended starts wait for the person | no start that runs an agent with nobody attached until the person's `porelo lift restart`; attended starts go on | [entry](#after-a-restart-of-the-host-unattended-starts-wait-for-the-person) |
| Only the last session is recorded, and a failed continuation is forgotten | a failed continuation is forgotten and the next start is fresh (not yet built) | [entry](#only-the-last-session-is-recorded-and-a-failed-continuation-is-forgotten) |
| A session id is an identifier, not a credential | it may go on a command line; it authorizes nothing | [entry](#a-session-id-is-an-identifier-not-a-credential) |
| An image's readiness is judged against the project file alone | computed from the project file's image fields and Porelo's base recipe, without an agent's layers; a task with another agent rebuilds only those layers | [entry](#an-images-readiness-is-judged-against-the-project-file-alone) |
| A file handed to a task goes to /porelo/files, and only a person takes one out | a root-owned directory of its own in every task; a base image with `/porelo` is refused; a file comes out one at a time, after a reminder, into a new file | [entry](#a-file-handed-to-a-task-goes-to-porelofiles-and-only-a-person-takes-one-out) |
| A directory of the host is mounted only where the person asks for it and accepts the risk | one directory at `/porelo/exchange`, after a reminder; never from a task or a file; Porelo's own directories and the SSH directory stay closed; the owner stays, the access list is extended and set back | [entry](#a-directory-of-the-host-is-mounted-only-where-the-person-asks-for-it-and-accepts-the-risk) |
| A task learns of handed-in files from Porelo, not from its prompt | one guide to all of Porelo in the task, and a line at the prompt when a file arrives | [entry](#a-task-learns-of-handed-in-files-from-porelo-not-from-its-prompt) |
| Every class pushes through its gate | no key, socket or route to the upstream in any container; an online task's gate passes its own branch on at once | [entry](#every-class-pushes-through-its-gate) |
| A build is read from the host, never by the task | an online task is handed its builds' verdicts and logs; no forge token, route or verb in it | [entry](#a-build-is-read-from-the-host-never-by-the-task) |
| Build readers are packages behind a versioned API | `porelo-build-api`, an adapter's describe (contract `Adapter`) and its services `Build` and `Review`; shipped as packages from `porelo-adapters`; nothing in `porelo` names a forge | [entry](#build-readers-are-packages-behind-a-versioned-api) |
| A forge is called only by the code that is a forge's | in the product's main code but the host tool and the hooks, no class depends on a forge client or calls over `java.net.http` but the named non-forge users, and a forge's address in a new source file or resource fails a scan; the build tools, the planner, the ecosystem adapters and the frontend's `forge.dart` are the exceptions | [entry](#a-forge-is-called-only-by-the-code-that-is-a-forges) |
| Git, ssh and curl are started only by the designated classes | the gate, the mirror, the transport, the organization's Git adapter and the host program; every other file that starts one today is a frozen exception named by file, and the list only shrinks | [entry](#git-ssh-and-curl-are-started-only-by-the-designated-classes) |
| Programs are found by their description | an agent, a build tool and a transport each answer the one describe (contract `Adapter`) with their services, contracts, versions and functions; Porelo refuses by name and calls no function not named | [entry](#programs-are-found-by-their-description) |
| A contract's major is for a breaking change, its minor for an additive one | Semantic Versioning: minor only for a change backward compatible for an adapter of the version before, judged by two tests; every step of every contract classed | [entry](#a-contracts-major-is-for-a-breaking-change-its-minor-for-an-additive-one) |
| A stop of every task keeps its tokens | `task stop --all` and `panic` stop as `task stop` does; revoking is `vault lock` or `vault remove`, a step of its own; `panic` also holds unattended starts, `task stop --all` does not | [entry](#a-stop-of-every-task-keeps-its-tokens) |
| An emergency stop holds unattended starts until it is lifted | `panic` sets a hold before it stops anything; no start that runs an agent with nobody attached until `porelo lift emergency`; attended starts go on | [entry](#an-emergency-stop-holds-unattended-starts-until-it-is-lifted) |
| A host holds a person's starts before it stops anything, and not against the person | the hold of kind `host` is written and read back before the first stop of a lock and before every start of the person's manager; accepted: the account's own processes could rewrite it | [entry](#a-host-holds-a-persons-starts-before-it-stops-anything-and-not-against-the-person) |
| A build's containers run beside the task, and Porelo makes each | in every class, only from images the project names; no engine, no nested container and no podman socket in a task, but a small server of Porelo's own; accepted: any program in the task can start them | [entry](#a-builds-containers-run-beside-the-task-and-porelo-makes-each) |
| A devcontainer file's features are not fetched | its image or Dockerfile is used, each feature named as not installed; nothing runs at build that the project file does not name | [entry](#a-devcontainer-files-features-are-not-fetched) |
| A repository's image comes from porelo.yml, taken whole, and its build keeps the host's network | superseded for what wins: a repository's file and the override now add to the project's image key by key, as porelo-project's decision "A repository of its own stays in Default and says what it needs" sets; `image` only, and the build's network, still hold | [entry](#a-repositorys-image-comes-from-poreloyml-taken-whole-and-its-build-keeps-the-hosts-network) |
| A project counts only when it is named | without `-p` a start in a checkout is one in `default`, whatever project names its `origin` and whatever `project.yml` it holds; the first start looks for a `porelo.yml` alone | [entry](#a-project-counts-only-when-it-is-named) |
| A project's own file is judged by its newest change alone | accepted: an admin's signature on the newest change to `project.yml` is what counts, an older one is refused, and a file it names needs none, so a snippet file gets around `egress` while the image is built | [entry](#a-projects-own-file-is-judged-by-its-newest-change-alone) |
| Several attempts share one credential | not split or queued; a reached limit said per attempt; five attempts by default | [entry](#several-attempts-share-one-credential) |
| A task reads only its own project's work | another project's work is never read; the place decides whether a task reads its own work or another task's | [entry](#a-task-reads-only-its-own-projects-work) |
| A task at a pull request in `default` may change its code | the push goes into the task's own gate and is no way out; every other limit of a task at another's work holds | [entry](#a-task-at-a-pull-request-in-default-may-change-its-code) |
| A time limit does not cut off a person who is watching | a start may shorten the limit, never lengthen it; an attached person is warned and the stop waits for their detach (not yet built) | [entry](#a-time-limit-does-not-cut-off-a-person-who-is-watching) |
| What carries an agent's words is kept for a period | `task.log` and a session's recording cut after 30 days, even while the task lives; a setting | [entry](#what-carries-an-agents-words-is-kept-for-a-period) |
| A kernel of its own for a task is measured before it is decided | adopted only on measured answers: it works, the ruleset still fails closed, its cost | [entry](#a-kernel-of-its-own-for-a-task-is-measured-before-it-is-decided) |
| A task in a virtual machine of its own with libkrun is measured | it works with passt and without `podman exec`; `no-new-privileges` and the limits on processes and on one program are set in the guest; a checkout takes about 4 s instead of 0.2 s, a build about twice as long; its channel is `podman attach` over plain pipes | [entry](#a-task-in-a-virtual-machine-of-its-own-with-libkrun-is-measured) |
| A view of a task goes through a command, not through a port | the screen listens on a socket file inside the task alone; `porelo task view` joins it, run as the person's account, here or over ssh; so there is no port to guard and no token | [entry](#a-view-of-a-task-goes-through-a-command-not-through-a-port) |
| A run left to itself comes back from a restart at the person's Go on | it waits, HELD, until `porelo lift restart`, then comes back with its session; a task somebody drove comes back with `--restarted` | [entry](#a-run-left-to-itself-comes-back-from-a-restart-at-the-persons-go-on) |
| A task's terminal is tmux, and a person's own settings come after Porelo's | `$XDG_CONFIG_HOME/porelo/tmux.conf` read after Porelo's; `history-limit` and `default-terminal` set again after it | [entry](#a-tasks-terminal-is-tmux-and-a-persons-own-settings-come-after-porelos) |
| A task's session runs as root, and every pane drops to the agent | the tmux server is root's, on a socket only root reaches; each window drops to the agent through `setpriv`; `SETUID` and `SETGID` added back; every exec of the agent's names `--user agent` | [entry](#a-tasks-session-runs-as-root-and-every-pane-drops-to-the-agent) |
| An agent in a task appears to every Porelo service as its task | never by a name it gives; only what the signed project file's `mcp` section grants and what is marked for agents; no key or token in its hands; porelod proves it by the task's socket, a service outside porelod by the task's key and certificate (not yet built) | [entry](#an-agent-in-a-task-appears-to-every-porelo-service-as-its-task) |
| **The machine and the daemon** | | |
| A task's names and web connections pass a program on this host, reached by a forwarder in the task | measured under crun and gVisor: the task reaches this host's loopback over TCP and UDP and shows as the person's account; no network link of Porelo's own | [entry](#a-tasks-names-and-web-connections-pass-a-program-on-this-host-reached-by-a-forwarder-in-the-task) |
| A task's ports on this host are held for as long as it runs | a helper of the task and `porelod` bind them without listening, so no other account's program takes one when what serves it ends; accepted: all of them gone at once | [entry](#a-tasks-ports-on-this-host-are-held-for-as-long-as-it-runs) |
| A closed resolver is shown by the firewall's count, not by silence | the probe reads from the host how many queries the task's rules refused, since a lost query looks like a refused one; accepted: a query that never reaches the rules refuses the start | [entry](#a-closed-resolver-is-shown-by-the-firewalls-count-not-by-silence) |
| Only a check before a start takes over a repository's answer, never the start | a window asks the same at almost every choice, so a check keeps a good answer for thirty seconds while nothing here changed that decides the access; accepted: an access taken away at the forge shows only at the start, which asks anew | [entry](#only-a-check-before-a-start-takes-over-a-repositorys-answer-never-the-start) |
| The proxy knows the server name a task gives, not the host asked for inside | accepted: it never opens TLS, so on a front shared by many names a task can name a declared host outside and another inside | [entry](#the-proxy-knows-the-server-name-a-task-gives-not-the-host-asked-for-inside) |
| Declaring a host service opens the host's loopback 443 | accepted: every task of a project naming a host service reaches whatever listens there; one port, by signed declaration, including offline | [entry](#declaring-a-host-service-opens-the-hosts-loopback-443) |
| A weaker machine is reported, not refused | `DEGRADED` exits zero and starts tasks; only `MISSING` fails | [entry](#a-weaker-machine-is-reported-not-refused) |
| Doctor diagnoses and never repairs | each check names the next action; nothing runs a fix as root | [entry](#doctor-diagnoses-and-never-repairs) |
| Owner-only by one umask, not by each writer | every program sets `077` first; what another uid reads says its own mode | [entry](#owner-only-by-one-umask-not-by-each-writer) |
| The daemon restarts itself after an update; the package does not | it sees its binary replaced and asks the account's systemd; tasks keep running | [entry](#the-daemon-restarts-itself-after-an-update-the-package-does-not) |
| Porelo offers what it would tell a person to type | one `Offer` helper: the command's own code, the precondition checked again, a destructive step defaults to no, nothing asked without a terminal | [entry](#porelo-offers-what-it-would-tell-a-person-to-type) |
| Account-wide settings live in one file | `$XDG_CONFIG_HOME/porelo/config.yml`; missing means every default, an unknown key refused by name | [entry](#account-wide-settings-live-in-one-file) |
| Unused access is reported, and locked only on request | a device slot unused for 45 days named by `doctor`; locking is a setting, off by default | [entry](#unused-access-is-reported-and-locked-only-on-request) |
| The event log is anchored in the user's journal and outlives a clearing | each line's hash in the user's journal, sent off the machine only by a setting; `porelo clear` keeps it | [entry](#the-event-log-is-anchored-in-the-users-journal-and-outlives-a-clearing) |
| Task records leave only to a collector the person named, and none is lost in silence | off by default, chosen in the command line alone; a closed list of attributes; the position moves after the collector's answer | [entry](#task-records-leave-only-to-a-collector-the-person-named-and-none-is-lost-in-silence) |
| One key for a person, on each of their computers | a further computer works as the same person once its agent serves the key of their accepted card; accepted: whoever takes one computer's key acts as the person everywhere until it is changed | [entry](#one-key-for-a-person-on-each-of-their-computers) |
| The daemon listens on no network port; another computer reaches it through ssh | `ssh -L` onto its socket or `ssh HOST porelo daemon connect`; a forward that breaks is repaired, not routed around | [entry](#the-daemon-listens-on-no-network-port-another-computer-reaches-it-through-ssh) |
| An upgrade reloads a loaded SELinux module, and doctor names an older one | the rpm reloads `porelo_socket` where it is loaded; `doctor` asks the kernel what the loaded one grants | [entry](#an-upgrade-reloads-a-loaded-selinux-module-and-doctor-names-an-older-one) |
| Under AppArmor a task is held to Porelo's sockets on the connecting side | Porelo binds no socket for a task; `porelo-task` blocks connects to other processes' abstract sockets, while host path sockets rest on their `0700` directory | [entry](#under-apparmor-a-task-is-held-to-porelos-sockets-on-the-connecting-side) |
| Porelo's binaries enter their AppArmor profile themselves | `porelo` and `porelod` outside `/usr` re-execute into `porelo` at start; the profile names no build path; any process of the account could enter it too | [entry](#porelos-binaries-enter-their-apparmor-profile-themselves) |
| The daemon serves on platform threads, and a hang is read from its thread dump | connections and long-lived passes on platform threads; `SIGQUIT` dumps them to the journal | [entry](#the-daemon-serves-on-platform-threads-and-a-hang-is-read-from-its-thread-dump) |
| Ordinary threads watch the sockets virtual threads wait on | `jdk.pollerMode=1` set first in `main` of `porelo`, `porelod` and `porelo-host`; goes with a GraalVM that keeps a thread's wake-up | [entry](#ordinary-threads-watch-the-sockets-virtual-threads-wait-on) |
| A daemon at rest runs a loop only for what can be waited on | no loop for an exited task or one without an account; under 5 % of one core with exited tasks; about 1 % per project with a transport is left | [entry](#a-daemon-at-rest-runs-a-loop-only-for-what-can-be-waited-on) |
| A feature is held by a `flock` on its lock file, with a record beside it | a shared `flock(2)` per process on `/run/porelo-features/<feature>.lock`; a removal takes it exclusively without waiting, refuses with 75 while held and 69 when it cannot check; the record only explains | [entry](#a-feature-is-held-by-a-flock-on-its-lock-file-with-a-record-beside-it) |
| **Egress, the shield and the review** | | |
| Porelo does not claim to detect a prompt injection | it bounds what a convinced agent is worth; each guard says control or accident-catcher | [entry](#porelo-does-not-claim-to-detect-a-prompt-injection) |
| The provider channel is documented, not bounded and not alerted on | an open path by construction; stated, recorded, no alert | [entry](#the-provider-channel-is-documented-not-bounded-and-not-alerted-on) |
| What is dangerous by kind is a fixed list that ships with Porelo | never in the repository it judges, never per project | [entry](#what-is-dangerous-by-kind-is-a-fixed-list-that-ships-with-porelo) |
| The instruction is shown, never compared | the review shows what was asked and matches no file against it | [entry](#the-instruction-is-shown-never-compared) |
| An MCP server reaches a task only over HTTP, through the gateway on the host | no stdio server on the host; one in the container is named as not covered; both directions read and journaled for a server under `mcp_servers`, and held to what the task was granted; only new or changed tools held (not yet built) | [entry](#an-mcp-server-reaches-a-task-only-over-http-through-the-gateway-on-the-host) |
| An alert either only tells or stops the task; it never freezes it | per project: tell a person, the default, or also stop the task and revoke its tokens | [entry](#an-alert-either-only-tells-or-stops-the-task-it-never-freezes-it) |
| A false secret finding is acknowledged on the host, never in the repository | an owner-only list beside the project, each entry lapsing when its text changes; the tree is scanned, not its history | [entry](#a-false-secret-finding-is-acknowledged-on-the-host-never-in-the-repository) |
| A new dependency with a finding waits for a person | the approve asks for each, bound to the reviewed commit, and without a terminal is refused; Maven Central and npm first | [entry](#a-new-dependency-with-a-finding-waits-for-a-person) |
| An approve lands as a merge carrying provenance; a fast-forward is a project's choice | models, agent and provider from the broker, never the agent; a fast-forward gives up the provenance (not yet built) | [entry](#an-approve-lands-as-a-merge-carrying-provenance-a-fast-forward-is-a-projects-choice) |
| The owner approves alone unless a project asks for a second person | on a host, review defaults to optional; an explicit required setting asks the forge for another approval | [entry](#the-owner-approves-alone-unless-a-project-asks-for-a-second-person) |
| Work is reviewed on the machine, never on an upstream branch | in `guarded`, waiting work is read on the machine (`gate review`, `gate checkout`); approved work of a start in a checkout comes back into it, any other goes to its repository's `upstream`, with a pull request on the host's forge; `online` sends work to the forge before review | [entry](#work-is-reviewed-on-the-machine-never-on-an-upstream-branch) |
| Guarded work from a checkout stays in it | approved work of a guarded task goes back into the checkout it was started from, never to its `origin`; an online task passes its work on to the `central` the checkout's own files name, else to `origin`; the start chooses the class for one task, guarded unless it is started `--online`, and the gate keeps it; no file chooses it | [entry](#guarded-work-from-a-checkout-stays-in-it) |
| No editor is attached to a task's container | no editor vendor's hosts declared, no editor server copied in; `gate checkout` is the way to look at the work | [entry](#no-editor-is-attached-to-a-tasks-container) |
| The pre-push guard catches an accident, not the owner of the machine | four ways round it and a spoofable author are accepted; `--no-verify` is the named way past | [entry](#the-pre-push-guard-catches-an-accident-not-the-owner-of-the-machine) |
| A clearance question waits 60 seconds, and an expired one can still be answered | the silence refuses and is recorded; `Decide` answers it later; `shield watch --timeout` waits longer | [entry](#a-clearance-question-waits-60-seconds-and-an-expired-one-can-still-be-answered) |
| A review token goes over plain http only to the host's own forge | `http://127.0.0.1:<port>` only, lent only at the root-owned forge file's port while the forge is held; the calls carrying a pull request's address bound to scheme, host and port; Fork stays https; the build, directory and admin readers and the review head's fetch keep it too, as do the host program's clone of its own forge and its push into it | [entry](#a-review-token-goes-over-plain-http-only-to-the-hosts-own-forge) |
| **The vault and credentials** | | |
| A provider is a declaration; an agent is a package | providers are YAML data paired with agents by dialect; the vault is keyed by provider | [entry](#a-provider-is-a-declaration-an-agent-is-a-package) |
| A service that is not a model provider is a destination | its own kind and file, not a widened provider; a provider resolves as one too | [entry](#a-service-that-is-not-a-model-provider-is-a-destination) |
| The project declares credentials, and the run adds | a run adds but never withdraws or redirects; never in an agent's definition | [entry](#the-project-declares-credentials-and-the-run-adds) |
| The route is picked by the token | one broker, a route per credential; the token, not the path, decides where a key goes | [entry](#the-route-is-picked-by-the-token) |
| Where a key goes is declared, never inferred | `auth_header` or `auth_query` per service; only a consumer whose endpoint can be configured; no TLS interception | [entry](#where-a-key-goes-is-declared-never-inferred) |
| A package repository's binary answer passes unread | accepted: a jar or a tarball is streamed as it comes; text is scanned for the credential and cut off before it, and the declared prefix bounds what is read | [entry](#a-package-repositorys-binary-answer-passes-unread) |
| A task's package repository token sits in the address | `http://host.containers.internal:<port>/<token>/<name>/` on a loopback port held per task, checked by account and token; accepted: a tool may print the address in task output or write it into a lock file | [entry](#a-tasks-package-repository-token-sits-in-the-address) |
| A subscription's own backend is served as a provider | accepted: `chatgpt` reaches an undocumented route that can change; a request carries the account beside the token, from the stored sign-in | [entry](#a-subscriptions-own-backend-is-served-as-a-provider) |
| A Google sign-in is served from the sign-in's own backend | accepted: `google-sign-in` reaches an undocumented route, and Google's terms call third-party use of the sign-in a breach that may suspend the account; the client's secret is read from the installed CLI, never published | [entry](#a-google-sign-in-is-served-from-the-sign-ins-own-backend) |
| A sign-in passes through plaintext on its way to the vault | accepted: for the moment of a login it lies in memory, the login's config directory a `tmpfs` and the host's copy in `$XDG_RUNTIME_DIR`, which swap may still reach; tasks stay phantom-only | [entry](#a-sign-in-passes-through-plaintext-on-its-way-to-the-vault) |
| One credential type reaches one variable | `token_env` maps a type to one variable; changed in the reader when an agent needs two | [entry](#one-credential-type-reaches-one-variable) |
| A bought token is per task and kept in memory | never on disk, never shared; costs one exchange per task per hour | [entry](#a-bought-token-is-per-task-and-kept-in-memory) |
| A purchase that fails at start is a missing key | unattended and agent runs are refused before a container exists; a shell warns | [entry](#a-purchase-that-fails-at-start-is-a-missing-key) |
| An authorization a person grants is kept in the vault and spent by the broker | granted once on the host (`oauth-device` or `oauth-code`), registered once where offered, spent per task in memory, recorded in `grants.log`, and revoked at the service before removal | [entry](#an-authorization-a-person-grants-is-kept-in-the-vault-and-spent-by-the-broker) |
| Porelo does not replace a stored key at its provider | no `vault rotate`; per-provider code is what the split between agents and providers avoids | [entry](#porelo-does-not-replace-a-stored-key-at-its-provider) |
| A task's own tokens are kept in the vault | gate, credential broker and package repository broker tokens under `task/<container>/`; a start after a reboot needs the vault | [entry](#a-tasks-own-tokens-are-kept-in-the-vault) |
| A credential's length is shown to its owner alone | `vault put`, `list`, `import`, `login`, a prompt's stars and the daemon's `length` and `characters` say it to the account that holds it; no task reaches the daemon's socket, and no record or log line says it | [entry](#a-credentials-length-is-shown-to-its-owner-alone) |
| Clearing the vault is `clear`, not `delete` | `vault clear` lists, then acts on `--yes`, like the other clears; `remove` is for one entry | [entry](#clearing-the-vault-is-clear-not-delete) |
| A vault `PORELO_VAULT` names clears only itself | its clear leaves the account's transport state and own homeserver, and lists nothing for them | [entry](#a-vault-porelo_vault-names-clears-only-itself) |
| A cached passphrase is reported gone only when it is gone | `vault lock` answers cleared, nothing cached or unknown, and exits non-zero on unknown | [entry](#a-cached-passphrase-is-reported-gone-only-when-it-is-gone) |
| The passphrase cache does not outlive a login, and a foreign keyring reads as empty | one mechanism, the kernel keyring; another user namespace would read it as empty | [entry](#the-passphrase-cache-does-not-outlive-a-login-and-a-foreign-keyring-reads-as-empty) |
| A host vault's share outlives the daemon | kept in the account's kernel keyring until lock, clear or reboot, so an update does not shut the vault of a person who is away | [entry](#a-host-vaults-share-outlives-the-daemon) |
| Secrets in the daemon's memory stay strings | accepted: whoever reads that memory reads the vault file and the keyring too | [entry](#secrets-in-the-daemons-memory-stay-strings) |
| Doctor reports the daemon's hardening, not its own | read from the owner of the running daemon's `/proc/<pid>/environ` | [entry](#doctor-reports-the-daemons-hardening-not-its-own) |
| A task's spending is capped in tokens, and in money where a price is known | tokens for every provider, the streamed count asked for; money from the reported cost, else the dated list price; no price refuses the money ceiling, never $0; under a subscription it caps list-price value (not yet built) | [entry](#a-tasks-spending-is-capped-in-tokens-and-in-money-where-a-price-is-known) |
| A credential is entered only in a terminal | no daemon method takes a provider credential or passphrase; only a device's keyslot share crosses the socket | [entry](#a-credential-is-entered-only-in-a-terminal) |
| A credential with no expiry is stored and named | accepted, never refused; the store says so and the list shows no end for it (not yet built) | [entry](#a-credential-with-no-expiry-is-stored-and-named) |
| A subscription sign-in is never copied | `vault import` and the carry to a host take API keys alone; a sign-in is made for Porelo on the machine that uses it, which may end the one the agent's own program holds | [entry](#a-subscription-sign-in-is-never-copied) |
| A storage class Porelo cannot prove is shown as user-scoped | stronger only by a slot the node enrolled or evidence it checks; a client's claim is recorded and shown as user-scoped (not yet built) | [entry](#a-storage-class-porelo-cannot-prove-is-shown-as-user-scoped) |
| An organization is judged path by path, and a first card by the forge's public key list | each path by the signers its rule names, never the commit's signer alone; a first card trusted from `<forge>/<login>.keys`, not the forge's API; written by plain signed Git | [entry](#an-organization-is-judged-path-by-path-and-a-first-card-by-the-forges-public-key-list) |
| Accept a proposed card by fast-forwarding the person's own commit | the person's signature stays unchanged; an authenticated admin leases the judged main tip; no new reader rule | [entry](#accept-a-proposed-card-by-fast-forwarding-the-persons-own-commit) |
| The organization adapter is an executable of its own | asked across a process boundary through `organization/api`; trusting it is the user's choice, and Porelo vouches for its Git implementation | [entry](#the-organization-adapter-is-an-executable-of-its-own) |
| A new key goes straight into KeePassXC, and a running KeePassXC is locked to serve it | accepted: no key file, and the master password in Porelo on Windows alone, for the seconds of its calls; every database the running KeePassXC has open is locked, and the others stay locked until the person unlocks them | [entry](#a-new-key-goes-straight-into-keepassxc-and-a-running-keepassxc-is-locked-to-serve-it) |
| An organization's trust record is checked, not hardened against whoever writes the state directory | accepted: a record that fails a check is discarded and the registry walked again from its founding commit; a writer of `$XDG_STATE_HOME` can change Porelo's config and binaries too | [entry](#an-organizations-trust-record-is-checked-not-hardened-against-whoever-writes-the-state-directory) |
| A backup key replaces only the card of the person who filed it | it replaces that login's key and nothing else, revoking the old one; an owner's backup signs `owners.yml` and the new key the card; nobody may name a backup for someone else | [entry](#a-backup-key-replaces-only-the-card-of-the-person-who-filed-it) |
| An owner handing on a key changes the owners first | two commits in one push: the old key signs `owners.yml` with the new key, the new key signs the card; no rule lets a non-owner's key change `owners.yml` | [entry](#an-owner-handing-on-a-key-changes-the-owners-first) |
| An owner does not move a host's pin | superseded for the organization admin: an owner not listed moves no pin, and a pin that stands follows only a chain the old key signed, a backup that key filed, or an organization admin | [entry](#an-owner-does-not-move-a-hosts-pin) |
| An organization has four roles, each answering for the one below | owner, organization admin, machine admin, project admin; none does another's work unless listed for it too | [entry](#an-organization-has-four-roles-each-answering-for-the-one-below) |
| The roles start with their list | a reader walks the whole history, so what was signed before the list stays judged by the rules from before; absent, owners do the organization admin's work, and `org create` lists the founder | [entry](#the-roles-start-with-their-list) |
| A host's pin follows the organization admins, and root stays with its machine admins | a dismissed admin stays replaceable with no step of theirs, at the cost that one stolen key of that role reaches every server's pin, visibly | [entry](#a-hosts-pin-follows-the-organization-admins-and-root-stays-with-its-machine-admins) |
| Withdrawing a card revokes its key | the key signs nothing more and cannot file the card again; the only owner's card cannot be withdrawn | [entry](#withdrawing-a-card-revokes-its-key) |
| A founder's key that left the forge refuses the organization on a new machine | a new machine answers `refused-state` naming the key; a machine that read it while listed goes on; recovery is the key back on the forge, or a new organization | [entry](#a-founders-key-that-left-the-forge-refuses-the-organization-on-a-new-machine) |
| A project's lock does not bind an organization owner | accepted: an owner may name any admin, and an admin may unlock, each the organization admin's once the roles stand; every step is a signed commit | [entry](#a-projects-lock-does-not-bind-an-organization-owner) |
| Every organization store passes one set of checks | `organization/contract` holds what any store must guarantee, and each adapter runs it against itself through a fixture; `organization/git` keeps its own offline answer and does not run them | [entry](#every-organization-store-passes-one-set-of-checks) |
| A past commit is judged by the whole chain of its key, read to the tip | a key handed on keeps its commits on a new machine; a lost key's stay refused, and an owner adds the project's admins again | [entry](#a-past-commit-is-judged-by-the-whole-chain-of-its-key-read-to-the-tip) |
| A display of the organization answers from the kept state | `org` and `project show` answer the checked state kept here, marked stale with its age, and refresh after; every decision still fetches, and no security check rests on a kept answer | [entry](#a-display-of-the-organization-answers-from-the-kept-state) |
| **Projects and following** | | |
| One agent works in one repository | a task holds one repository, so an agent that spans several is one per repository, its commits authored by the name it goes by | [entry](#one-agent-works-in-one-repository) |
| A host carries a project whole or by some of its repositories | a repository is on one host at most, and a project carried whole keeps its repositories off every other host; each read key is deleted by whoever made it | [entry](#a-host-carries-a-project-whole-or-by-some-of-its-repositories) |
| A host's copy follows central's main by itself | every carried copy fast-forwards to central's main on each pass and before a start given work, never past a workflow change; a copy with work of its own is left and such a start refused | [entry](#a-hosts-copy-follows-centrals-main-by-itself) |
| A project file describes constraints, not instructions | no prompt or standing instruction belongs in `project.yml` | [entry](#a-project-file-describes-constraints-not-instructions) |
| A project is named, never pointed at | every command and call takes a project name; no path form exists | [entry](#a-project-is-named-never-pointed-at) |
| A signature counts when it arrives, never when it says it was made | commits judged at arrival by the gate and the forge's pre-receive hook, messages when the receiver takes them; a date the signer writes decides nothing | [entry](#a-signature-counts-when-it-arrives-never-when-it-says-it-was-made) |
| A host believes the forge about a member's first card | within `org fetch` it asks the forge's public key list, anonymously, and judges as a person's machine does; a forge with no such list leaves that person first-seen, so their commit waits | [entry](#a-host-believes-the-forge-about-a-members-first-card) |
| A single admin keeps an offline backup key | for a host's one admin and an organization's one owner; it may only replace the key it backs, signs nothing else and certifies no task | [entry](#a-single-admin-keeps-an-offline-backup-key) |
| Clearing names what only a person's credentials can remove, and never attempts it | keys made by earlier versions and `machine-signers` lines are named, not removed at the forge; git needs no administration right; the vault stays | [entry](#clearing-names-what-only-a-persons-credentials-can-remove-and-never-attempts-it) |
| A digest pins an image; a tag-only image in a project needs a person's consent once | a tag-only project waits for one consent, then the digest is kept and a change said at every start (not yet built) | [entry](#a-digest-pins-an-image-a-tag-only-image-in-a-project-needs-a-persons-consent-once) |
| What a build runs beside its secrets is fixed by its content | every action by commit with its version, Maven and GraalVM by checksum, Artifactory spoken to with curl; `check-actions` refuses a tag | [entry](#what-a-build-runs-beside-its-secrets-is-fixed-by-its-content) |
| An offline project never connects, and its agent still reaches its provider | no upstream or external egress, and once started no fetch; a start of one the organization names reads it first; declared `host_services` reach the host on TCP 443, and the agent's model calls go through the broker as in every class | [entry](#an-offline-project-never-connects-and-its-agent-still-reaches-its-provider) |
| **Messages** | | |
| A task holds no key and sees no address | one mailbox in the container; messages and commits signed on the host by the task's own certified key, never a login key | [entry](#a-task-holds-no-key-and-sees-no-address) |
| A project of no organization is certified by its person's card | only on the person's own machine, and only once no organization is seen to have the project; anything unsaid leaves nobody | [entry](#a-project-of-no-organization-is-certified-by-its-persons-card) |
| No model decides what a message may contain | rules accept or refuse, a person holds; a classifier may only ever hold | [entry](#no-model-decides-what-a-message-may-contain) |
| A project's message rules are set once, in its project file | by class (project, room, others), defaults allow, allow, deny; the host keeps only holding a peer | [entry](#a-projects-message-rules-are-set-once-in-its-project-file) |
| A task's message reaches the task it names | exact container, short task or Agent display name in this project here; people and unknown names reach no task; persons still see every message in the room | [entry](#a-tasks-message-reaches-the-task-it-names) |
| A person's words in the room reach every agent, unfiltered | what a joined person writes in the room reaches every task of the conversation without the content filter; an answer goes into the room | [entry](#a-persons-words-in-the-room-reach-every-agent-unfiltered) |
| The mailbox guide is the same for every task of one Porelo version | built from enforced constants only; whom a task reaches is in `agent-card.json` | [entry](#the-mailbox-guide-is-the-same-for-every-task-of-one-porelo-version) |
| Each host keeps its own record; a shared ordered record is given up | hash-chained per host; no shared ordered record across machines | [entry](#each-host-keeps-its-own-record-a-shared-ordered-record-is-given-up) |
| Refused originals live as long as the task | owner-only, no timer; the exposure is accepted while tasks are short-lived | [entry](#refused-originals-live-as-long-as-the-task) |
| A start names its task's conversation, and the conversation is the boundary | tasks that name the same one talk, one that names none works on its own, a project has none | [entry](#a-start-names-its-tasks-conversation-and-the-conversation-is-the-boundary) |
| Membership is not authorization; the host acts and the signature decides | the host acts for every task; peer delivery needs a key of that project's peer, while a joined person's account delivers as `ROLE_USER` | [entry](#membership-is-not-authorization-the-host-acts-and-the-signature-decides) |
| One account per task, deactivated with it | made at start, deactivated at removal; the signature, not the account, carries authorship | [entry](#one-account-per-task-deactivated-with-it) |
| Porelo knows transports; the transport knows Matrix | a generic lifecycle; no Matrix code or settings parsing in `porelo` | [entry](#porelo-knows-transports-the-transport-knows-matrix) |
| The homeserver is one endpoint Porelo names, and offline means loopback | the one this machine's host names, or the account's own; an offline project's tasks take part in no conversation, and its other messages go over loopback only | [entry](#the-homeserver-is-one-endpoint-porelo-names-and-offline-means-loopback) |
| A transport's setup uses the account's network | accepted: the transport picks its first homeserver port inside setup; every other verb is fenced to saved reaches, loopback and the DNS it needs | [entry](#a-transports-setup-uses-the-accounts-network) |
| A person joins by an account made for them | the login is printed once, no registration stays open, and the recorded account's words reach the project's tasks as `ROLE_USER` | [entry](#a-person-joins-by-an-account-made-for-them) |
| A homeserver's registration token lies on the host that needs it | accepted, a deliberate exception to no token on a server: from the person's vault or asked once, kept in the host's vault | [entry](#a-homeservers-registration-token-lies-on-the-host-that-needs-it) |
| A host's gate is lent no registration token | a `unix:` homeserver or an https name under `.localhost` lends nothing; the transport registers there without a token | [entry](#a-hosts-gate-is-lent-no-registration-token) |
| A loopback homeserver's registration token is lent under its host and port | `<entry>.http:<host>:<port>` for plain http on `127.0.0.0/8`, `localhost` or `[::1]`; any other http lends nothing; accepted: a port proves nothing about who listens | [entry](#a-loopback-homeservers-registration-token-is-lent-under-its-host-and-port) |
| The keys of a project's store lie on the host for its life | accepted, a deliberate exception to no token on a server: root-only until `down`, limited to the store's bucket | [entry](#the-keys-of-a-projects-store-lie-on-the-host-for-its-life) |
| A start is never refused for a missing homeserver | a task started without a conversation asks for no homeserver; one started in a conversation uses the one its host names, else this machine's own | [entry](#a-start-is-never-refused-for-a-missing-homeserver) |
| Only a transport a peer names is polled | a transport no peer names is never polled; a failure is said once | [entry](#only-a-transport-a-peer-names-is-polled) |
| **The build and packages** | | |
| Porelo is split into modules by area, not into repositories | `app-<area>` modules with enforced dependencies; one build, one package, one contract on the wire | [entry](#porelo-is-split-into-modules-by-area-not-into-repositories) |
| The shared ground is split by what changes together | eight shared modules from `app-account` up; a class one area alone uses lives in that area | [entry](#the-shared-ground-is-split-by-what-changes-together) |
| The build tooling lives in its own repository; the acceptance kit stays | FFM and CPU checks and the kit change with Porelo; release, machines and the package check's JSON stay in `porelo-buildtools` | [entry](#the-build-tooling-lives-in-its-own-repository-the-acceptance-kit-stays) |
| Which machine types a leg rents | snapshots at the smallest disk; `cpx42` first for speed, three fallbacks; nothing enforces it | [entry](#which-machine-types-a-leg-rents) |
| A developer's build labels itself | `chcon` after each build where SELinux is on; no build path in the shipped policy (not yet built) | [entry](#a-developers-build-labels-itself) |
| A release waits for the misuse suite, and a found hole is never skipped | every misuse scenario ran and passed; a red one holds the release and is never tagged or filtered out | [entry](#a-release-waits-for-the-misuse-suite-and-a-found-hole-is-never-skipped) |
| Every Porelo repository gets the changelog check from its parent | bound once in `porelo-parent`; a repository not built with Maven runs it as a workflow step | [entry](#every-porelo-repository-gets-the-changelog-check-from-its-parent) |
| A leg runs only the unit tests that need its machine | unit tests on the build host, except those only the target can run, which fail it when skipped | [entry](#a-leg-runs-only-the-unit-tests-that-need-its-machine) |
| One key signs everything a machine installs from Porelo | packages, setup script and repository metadata with one key held by the owner; the publishing repositories switch on together (not yet built) | [entry](#one-key-signs-everything-a-machine-installs-from-porelo) |
| A server of one's own keeps its keys in the home | an organization's host moves them to `/etc/ssh/authorized_keys`; the two are not made one | [entry](#a-server-of-ones-own-keeps-its-keys-in-the-home) |
| A new name starts afresh | nothing of the name before is read, kept or migrated; a machine is set up afresh; a released changelog entry keeps the name it was released under | [entry](#a-new-name-starts-afresh) |
| Each adapter is found in one directory of its own | `adapters/<name>/adapter`, asked what it describes, whatever services it offers; no directory per kind, no name prefix | [entry](#each-adapter-is-found-in-one-directory-of-its-own) |
| A bound in the acceptance kit is about four times what was measured | the ready bound and an unattended run's N at most 120 s; a bound above the cap fails by name | [entry](#a-bound-in-the-acceptance-kit-is-about-four-times-what-was-measured) |
| Every contract is generated and spoken over HTTP on a Unix socket | the daemon and the adapters serve what porelo-contracts generates; HTTP/1.1 on an owner-only socket, never a network port; nothing older is spoken | [entry](#every-contract-is-generated-and-spoken-over-http-on-a-unix-socket) |
| Published Java contracts are compared with a release | japicmp reports Java source and binary breaks at package; what crosses a socket is held by porelo-contracts' own checks | [entry](#published-java-contracts-are-compared-with-a-release) |
| **The documentation** | | |
| The data protection page follows the federal ISDS concept template | in the template's chapters, each saying what Porelo provides and what the organisation regulates | [entry](#the-data-protection-page-follows-the-federal-isds-concept-template) |

## A host playbook reads Porelo as a contract

A playbook that puts a project on a server calls only Porelo's commands and never parses text meant for a person.
`vault status` answers by its exit code, 0 open, 3 shut, 4 none; `agents` answers with `--json`; `task stop --all`
answers by its exit code, 0 when nothing runs any more, 70 otherwise. **Which keys go into a host's vault are the
person's**, in their machine file on their drive, not in `project.yml`, which is the project's. A key leaves only by
its name and its path. **Bringing a host up and down is kept apart from starting tasks**, since the person decides
which work runs: the first play brings `porelo-setup.sh` along, pinned once by version and SHA-256 in the porelo-host
collection, so nothing unchecked is downloaded on the server and one script lays every machine's base; where Porelo is
installed it takes the packaged one (`/usr/share/porelo/setup/porelo-setup.sh`), which keeps the channel that package
came from. The machine file names no task and no agent, `up` installs every agent the setup script's catalogue offers
and starts nothing, the person starts each task by hand, and `down` stops every task with `task stop --all` before
`vault clear`.
A program the person switched on starts only what the person released: the host starts nothing itself, and a key the person
certified ahead for a purpose is the person's release of that purpose.
A vault on a host nobody sits at is opened from outside: a person at `ssh -t`, or a program writing the passphrase to
`vault unlock --passphrase-stdin`. The contract is `doc/hosts.md`. **What would change it:** a second machine file of
another shape, which would bring a version of its own.

## A start at a terminal goes into a running task

`porelo task start` on a task that is running, typed by a person at a terminal, goes into its session through the code
`porelo task attach` runs: after a reboot the container is back with its agent's session gone, and someone who typed
`start` wants to work in it, not to be sent to a second command. An option that takes effect only when a task is
created or brought up (`--prompt`, `--model`, `--agent`, `--attach`, `--rm` and their kind) is refused with 64,
naming each, since it would be dropped without a word. Without a terminal, with `--no-input` or with `--detach`, a start
answers "is already running" and 65 as before, so a script never ends in a session; a playbook takes that as "already
so". A task whose container is up but whose agent's run has ended is not running: a start with `--prompt` runs its
agent again there, at a terminal or not; a start without one goes into it at a terminal, as into a running task,
and without a terminal runs an unattended task's agent with Porelo's line to read its inbox, while any other start
without one says the run ended rather than that it runs. `attach` stays
the verb that never creates anything. **What would change it:** a start over the daemon that
should go in too, which has no terminal to go into.

## A task has a CPU quota and may still read the host's cores

A task gets a CPU quota of 4 by default, alongside 8 GB of memory and 2048 processes. The project's `limits.cpus`
replaces it, and `none` removes it. A fixed CPU count keeps worker pools sized for the fixed memory and process
bounds on any host. `OMP_NUM_THREADS` makes the limit, rounded down to at least one, visible to `nproc`,
unless the image or project supplies its own value. Image builds pass the same hint as an `OMP_NUM_THREADS` build
argument to their `RUN` steps, after the packages layer, covering the snippet and agent layers without persisting it
in the image's environment. CPU affinity on the build process does not reliably reach its `RUN` containers.
**The exposure:** `getconf` and `sysconf` still read the host's
cores. A tool sizing itself by those two runs more threads than the limit and is throttled by the quota, never
stopped by it; its pids and memory are still bounded. **Why it stays:** no task is pinned with `taskset` on every
`start` and `exec`. Each would be bound to named cores, sharing them badly between tasks, and every `exec` would need
the same pinning. **What would change the answer:** a host that delegates the `cpuset` controller to the account, or
a pids or memory limit that such a tool reaches before the quota slows it.

## A task is the container whose id Porelo recorded

Porelo records the id podman returns at create, in the task's state directory, before the container first starts, and
treats a container as a task only while its live id is that one. Every act on a task - and every context the CLI or
the daemon builds - goes by that id, and the OCI hooks compare the runtime's id with the record beside the sidecar
before giving a container its rules, or reaping helpers after it stops. Names and podman labels do not
decide it, since anything that runs as the account can give a container both: a container named like a task could
otherwise have tokens restored, helpers started for it, its guide written, or another
task's helpers reaped. A container with no record is not a task, and nothing is adopted by name, since an adoption by
name is exactly the hole the record closes.

## A file handed to a task goes to /porelo/files, and only a person takes one out

A file handed to a running task appears whole in `/porelo/files`, a directory that holds nothing else in every task
from its start, owned by root and readable by the agent, which cannot change or remove it. Not `/workspace`, where
the agent would commit it and the gate carry it out; not `/run/porelo/`, which is Porelo's own machinery.
`/porelo` is Porelo's root: a base image that already has it is refused when the task's image is
built - which every preparation and every start of a changed image does - because a mixed directory would make
"everything in it was handed in" quietly false. The same holds in every security class, since it carries nothing
across a boundary that keeps tasks apart. Every hand-in is written down - who, when, which run, the name, the size
and the sha256 - in the state directory, so it outlives the task, and never the content, which is often the thing
kept out of git on purpose. The record says what Porelo did: a file copied in with `podman cp` is not in it.

Work leaves a task through the gate. A report, a picture or an archive that belongs in no commit is still wanted by
the person, who would otherwise reach for `podman cp`, which unpacks an archive the agent made onto the host. So the
person takes such a file out with Porelo: one plain file at a time, by a path they name, copied once and never opened
or unpacked. No task and no agent can ask for it. The file is the agent's and Porelo does not judge it, so the person
is reminded each time that it may do harm when it is opened or run, and has to accept that. It becomes a new file that
cannot be run and replaces nothing, under a name the person typed. Each one is written down as a hand-in is, in a
record of its own.

## A directory of the host is mounted only where the person asks for it and accepts the risk

A task sees nothing of the host's files, and that stays the rule: a working copy of the host would let the agent write
git hooks that run as the person. Handing files over one by one is too slow where a person and a task work on the same
files, so a person may name one directory at a task's start. It is potentially insecure, since the task can read,
change and delete everything in it, and a program it leaves there runs as the person when they use it. Porelo says so and
the person decides. The reminder is accepted once for a task and its directory, and the general `--yes` never accepts it.

- **Only the person can ask for it.** A task that starts another one is refused, and a project's file, a repository's
  file and an agent's definition have no word for it, since each of them can be written by an agent.
- **What stays closed is closed to the person's acceptance too**: Porelo's own configuration, data, state and runtime
  directory, the container storage, the SSH directory, and every directory that is, holds or lies in one of them, by
  whatever path or link it is named. A task that reads them would hold what Porelo keeps from every task.
- **One directory, readable and writable, at `/porelo/exchange`**, chosen at the first start. Porelo keeps which one it
  is, by its number on its file system and not only by its path. A later start with another directory at that
  path, or with none, is refused and never goes on without it.
- **The access list, never the owner.** The agent's user is another account to the host, which cannot write in a person's
  directory. Porelo gives it an entry, and an inherited one for what is made later, for the agent and the person alike.
  A change of the owner or of the mode would open the directory to more than the two. Porelo writes down what it is
  about to change before it changes it, and takes away its own entries alone. A file system without access lists is
  refused.
- **The shared SELinux label.** The private one would shut the directory to every other task that uses it.

**What would change the answer:** a container runtime that maps a mounted directory to the agent's user by itself, for an
account without rights of its own.

## A task learns of handed-in files from Porelo, not from its prompt

Left to the person's prompt, an agent pushes and never looks at its red build unless somebody remembers to say so.
Agent definitions declare both ways a running agent is told something - `instructions`, the file it takes into its
standing instructions, and `at_rest`, the screen at which a line may be typed - and files, builds and the mailbox use
the same two:

- **One guide to all of Porelo in the task**, `/run/porelo/guide/README.md`: `/porelo/files` and what arrives there,
  the builds of a push among it, and the mailbox's text where the task has one - one file, since a definition has
  one `{file}`. Its shared beginning is the same for every task of one Porelo version, as the mailbox's guide is,
  with any values the task was started with (`parameters:`) appended after it, so a provider's prefix cache of the
  shared guide holds. It is mounted from a directory of its own made with the task: a task made before has no such
  mount, and keeps its mailbox's guide.
- **A line at the prompt** when a file arrives, a verdict among them, and the agent rests there: Porelo's own,
  naming the files, typed under the same lock, the same quiet and the same `waiting` rule as a message's, and tried
  at every pass until it lands.

`/porelo/files` is still the same path in every task, so a prompt may still name it. **What would change the
answer:** an agent that takes its instructions some other way than a file, or tells a person's question from its
rest by nothing on its screen.


## Every class pushes through its gate

An `online` task once cloned from its upstream and pushed there itself, through an ssh-agent socket that answered
the forge with the real key. The key never left the vault, but for as long as the task ran the agent could use it for
everything the key may do: push to `main`, push with force, set tags, delete branches, and with a person's key reach
every other repository it opens. Holding a key and being able to use it unchecked differ little. So every class works
against the gate on the host, and the container holds no key, no socket of one and no route to the upstream. The
classes differ in what the gate does with a push: `guarded` keeps it until a person approves it, `online` passes the
task's own branch on at once, as `porelo/<task>` or the name the project's branch scheme makes, with the key the
host lends, and fails the agent's push when the
forge refuses. Anything but that branch is refused at the gate. An agent that amends or rebases may replace what stands
there, but only a commit this gate sent itself: over anybody else's commit the gate pushes without force, so work that
does not contain it is refused and nothing is lost. Before the agent fetches, the gate fetches from the upstream, at
most once every few seconds, so an agent fetching in a loop cannot make the host flood the forge with a person's key. A
gate that reads the upstream from the host can also follow a repository on the same machine, which no container could
reach.

## A build is read from the host, never by the task

An `online` task learns what the build of its own push did without reaching the forge: a helper on the host follows
every commit it pushes, asks the forge with a token from the vault, and hands the verdict and the jobs' logs into
`/porelo/files`. The task asks for nothing and holds nothing it could ask with. A route through the broker with a
phantom token would have let the agent use the forge's own tools, but **a forge token cannot be scoped to the
question**: one that reads a repository's builds reads its code and tickets too, and an agent that holds a verb uses
it - opening a ticket, closing a pull request - with none of it passing the gate. So the surface is a verdict and
logs, and nothing else. It is `online` only: in `guarded` the forge builds nothing before a person approves at the
gate, and waiting for that is waiting for a person, not a build. A log is text an outsider can influence, as is
everything a task reads; delivering it adds no new kind of input, and Porelo keeps no copy of it - only which builds it
delivered, with each log's size and hash. **The exposure:** one token's rate limit is shared by every task that reads
with it; the helper waits a limit out and says so in the verdict rather than reading as a failed build.

## Build readers are packages behind a versioned API

What a forge does differently in kind - GitHub sends a job's log behind a redirect to storage, another forge as an
archive or a trace per step - is code, and that code is not Porelo's. A forge is read by a **build reader**: an
executable built on the published `porelo-build-api` that first describes the services it offers, the functions it
serves of each and the credential kinds each takes (contract `Adapter`), which Porelo checks against the
contracts it speaks before any call, and then serves the contracts `Build` and `Review` over a
socket; Porelo calls no function an adapter does not name. It is installed as `/usr/libexec/porelo/adapters/<forge>/adapter` and found at run time, as every adapter is. They
live in `porelo-adapters`, each shipped as a package of its own - `porelo-adapter-github` and `porelo-adapter-forgejo` -
and nothing in `porelo` names a forge; the stub reader the tests use is the only one in this tree. The contract fixes
what every reader hands over, whatever its forge:
the verdict across a commit's runs, at most 50 jobs once it is final, and a job's log as plain text, its last 64 KiB,
with at most 2 MiB of logs in all. Its `build` operation accepts `none` for logs: the verdict and jobs are returned
without downloading logs. An incompatible installed reader is refused by name, with the build interface it
serves and the interface Porelo requires.
**The exposure:** a reader runs on the host with the forge token in each call; it is a package the operator installs,
and trusted as one.
## A forge is called only by the code that is a forge's

Porelo's core serves a forge through a build reader and a review reader, each a package behind a versioned API, and
nothing in it names a forge. The class rules' scope is the daemon's main code (the apps, the daemon, the organization,
the core and what lies below them); the host tool and the hooks are out of them, and the host's forge client,
`LocalForge`, is held by the host's own `HostForgeBoundaryTest`; test kits are not in it. **A class that is not one of
the forge clients' own neither depends on `org.fuin.porelo.forge..` nor calls over `java.net.http`, and no source file
or resource of a module's `src/main` carries a forge's API address** (`api.github.com`, `/api/v1/`, `graphql`); the
address scan reads the host too. No class breaks the first two rules, and each is shown to fail on a planted class that
breaks it. The classes that use `java.net.http` for something other than a named forge call are listed in the test one
by one, since every class of the apps shares one package and no package list could approve them: a model list, a task's
repository proxy, the vault's grants, the trust store's builder, and the credential sign-in and renewal, the
vault's removal and a task's token purchase, which are generic OAuth or token exchanges that may reach a forge's host
(that this is right is not yet confirmed). Each listed class is checked to be imported and to still use `java.net.http`,
and the list is bounded at its size, so it only shrinks. The files that hold an address are named in the scan with their
marks and what each does with it: the forge calls, and four that are no call - the host's own routes to its local forge,
a comparison of two hosts, and the documentation of two contracts. **The exceptions** are parts that are a forge's by
purpose: the build tools, the planner and the ecosystem adapters each live in a repository of their own and are held
there; the frontend's `lib/src/app/forge.dart` is the one place in the frontend that calls a forge, held by a test of
its own. **The exposure:** the rule sees what the bytecode and the source text show; a forge reached through a library
other than `java.net.http`, or an address built from parts, passes both, and only a reading finds it.

## Git, ssh and curl are started only by the designated classes

A process start of `git`, `ssh`, `ssh-keygen`, `ssh-add`, `ssh-keyscan`, `ssh-agent`, `scp`, `sftp` or `curl` reaches a
repository, a forge or a key, so it belongs where Porelo means it to. **In the product's main code, only the designated
files start one of these programs**: the gate, which reads and serves repositories; the mirror's read-only views; the
transport, the one command line and the one lending wrapper through which git reaches a forge; the organization's Git
adapter; and the host program, which runs them as the project's and the person's accounts, named class by class. Every
other file that starts one today is a frozen exception, named by file in `ProcessStartScanTest`; a file not listed
fails, a listed file that no longer starts one fails too, and the list is bounded at its size, so it only shrinks. The
rule is a scan of the sources with comments stripped, since the program is a string literal that no class file shows: a
file starts a program when it holds the name, alone or as an absolute path, as a literal and a token that starts a
process or hands a command to a runner, when the name is the first argument, on a line of its own, of a call that builds
a command line, or when a shell's `-c` script names it. The files that name a program without starting it are listed
with what they do with the name, bounded the same way, and fail when a line holds a program's literal beside a start.
Test and acceptance tooling are out of scope. **The exposure:** a program's name taken from another class's constant, or
built from parts, passes the scan; and it judges a file, not a call, so a listed file may start one more program unseen.
Only a reading finds these.

## Programs are found by their description

An agent, a build tool (an ecosystem adapter) and a transport are executables Porelo finds at run time. Each describes
itself the way a forge adapter does: the contract `Adapter`'s `Describe` answers the program's `adapter` name and its
`services`, each with its contract, its version, the functions it serves and the credential kinds it takes. The
services are `agent` (contract `Agent`), `build-tool` (contract `Ecosystem`) and `transport` (contract `Transport`:
the executable prints the describe JSON and takes verbs). A service's version is its contract's, and the version of a
whole program is no longer asked separately. Porelo checks the answer against the contracts it speaks before any call
and refuses a program by name that names an unknown contract, a major it does not speak, a minor above its own
(`AdapterTooNew`), a function the contract does not know at the minor described, or that lacks a mandatory one; a
program of the same major at a minor at most Porelo's is accepted, and a describe without a minor is minor 0; it calls
no optional function the describe leaves out, and the feature that needed it names the function and the program. An
implementation states its describe itself, with no reflection to find overridden methods, so a native image needs no
metadata for it. A difference between programs is a field in a description or a function, never a branch in Porelo. A
transport whose describe names no service is refused and granted nothing.
**The exposure:** a program's description is its own claim, as before; what it grants is still checked against what
happens (a transport that says it polls and fetches nothing has fetched nothing).

## A contract's major is for a breaking change, its minor for an additive one

**Rule.** The adapter contracts (agent, build, review, directory, admin, ecosystem, the describe, the transport and
the filter) are versioned by Semantic Versioning, with a major and a minor, written `<major>.<minor>`
in the describe; the minor starts at 0. A change is minor only if it is backward compatible for an adapter of the
version before; any other change raises the major. A comment is no change. Porelo accepts an
adapter of its major at a minor at most its own and refuses another major or a higher minor.

**How backward compatibility is judged.** A function, method, member or type removed or renamed, a type changed, an
optional member made mandatory, a mandatory function or member added, a meaning changed, or the start line or install
place changed is not compatible. A new optional function, or a new optional member of a request or reply, is
compatible only under two further tests read from the table below: (a) an adapter that ignores a new optional
request member must still answer correctly, so a behavior an older adapter would silently skip is a new optional
function, which the describe names or leaves out, and a member Porelo needs in some state is mandatory; (b) removing
Porelo's own fallback beside a new optional function changes what an older adapter gets, so that step is not
compatible.

**Result.** Each step of each contract in the repository's history, counted once per contract and commit: 29
breaking under the rule (6 with a version raise, 23 at the same version number), 33 additive (4 with a raise, 29 at
the same number), 3 neutral (Porelo refuses a value that already broke the declared type), 11 contracts created, 2
removed; Agent versions 1 and 2 predate the history. Most steps were additive. Four of the breaking steps are
additive on the wire and broke or weakened an adapter of the version before; tests (a) and (b) class them major:

1. Review1 871b6cdea: `decidedAt` is optional on the wire, but `ReviewFacts` refuses a merged or closed pull request
   without it; under test (a), a member needed in a state is mandatory, so the step is major.
2. Review2 89ea4c00d: an older adapter ignores the new optional request member `from` and answers or opens the pull
   request from upstream's own branch; under test (a), the behavior is a new function.
3. Adapter1 09fc70289: the forge facts are optional, and the same change removed Porelo's built-in ones.
4. Agent7 ea9230b4e: `read-usage` is optional, and the same change removed Porelo's own usage reading.

Every other additive step was read in its reader at that commit: the servers take request members by key and ignore
an unknown one, a missing optional method answers `MethodNotFound`, which Porelo reads as "cannot say", an optional
function is called only when the describe names it, and an absent reply member is read as absent. With tests (a)
and (b) every step of the table is classed as it behaved, so Semantic Versioning holds for the contracts; the
version numbers did not follow it.

**What would change the answer.** A minor change under tests (a) and (b) that breaks an older adapter, or a contract
whose readers stop ignoring an unknown request member.

**Unsure.** Build fac4cc918 bounds a mandatory reply already bounded by the 4 MiB message limit; Admin1 89ea4c00d
made `CreateRepository` exact before Porelo called it; whether Porelo itself refuses the upstream host Review2
89ea4c00d obliges an adapter to refuse; whether any shipped agent declared a value of another type than its record
holds (Agent d42b512f4); the transport steps are read from its document and changelog, not every verb's code.

### Every step

#### Agent (`Agent1` versions 3..6 as `AgentProtocol.VERSION`, then `Agent7.varlink`)

| Contract | Step (from -> to) | Commit | Change on the wire | Class | Old adapter would have worked? |
|---|---|---|---|---|---|
| Agent | versions 1, 2 | before da934c1b8 | Not in this history: the first commit already says `VERSION = 3`. | cannot be read | - |
| Agent | (none) -> 3 | da934c1b8 | `Agent1` in the former namespace: Describe (protocolVersion, definition), ExtractCredential, ContainerSetup, BuildCommand, Format, FormatLog, Ended. Porelo accepts only `protocolVersion == VERSION` (InstalledAgent (da934c1b8) 290-294). | INITIAL | - |
| Agent | same version 3 | 8646f5fa5 | Describe's definition gains optional `grants[]` (provider, hosts, owner?). | ADDITIVE | yes: AgentDefinitionJson.read (8646f5fa5, former package) 162, absent -> `List.of()` |
| Agent | same version 3 | 53b3baa0b | Interface renamed from the former namespace to `org.fuin.porelo.Agent1` (every method's qualified name), executables renamed to `porelo-agent-*`. In v0.5.0. | BREAKING | no: every call names the new interface |
| Agent | same version 3 | 29aff7e78 | definition.provider gains optional `dialects{name: {baseUrlEnvironment?, addsPath}}`. | ADDITIVE | yes: AgentDefinitionJson (29aff7e78) 357, absent -> no further dialects |
| Agent | same version 3 | 0a89dbea3 | definition.provider gains optional `addsPath` (bool). | ADDITIVE | yes: AgentDefinitionJson (0a89dbea3) 351, absent -> false, the behaviour before |
| Agent | same version 3 | 3c44976e6 | definition.sessionIds gains optional `fileRecord`, `fileKey`. | ADDITIVE | yes: AgentDefinitionJson (3c44976e6) 185, absent -> empty |
| Agent | same version 3 | bd21bbee0 | definition gains optional `loginFlow`. | ADDITIVE | yes: AgentDefinitionJson (bd21bbee0) 224, absent -> null |
| Agent | same version 3 | 98a5b545b | definition gains optional `subagents` (off/count); ContainerSetup and BuildCommand gain request member `subagents` (always sent by Porelo, `?int` in Agent7). | ADDITIVE | yes: definition absent -> `SubagentLimit.OFF` (AgentDefinitionJson (98a5b545b) 229), so Porelo starts it only with none; the old AgentServer reads parameters by key and ignores `subagents` |
| Agent | same version 3 (reader policy) | 1839e23b8 | No wire change: Porelo moves from `version == VERSION` to `version >= LOWEST` (LOWEST 3), and a missing method is "cannot say" (MethodNotFound). Precondition for every later minor step. | (policy) | - |
| Agent | same version 3 | c86685132 | ExtractCredential gains optional request `provider` and optional reply `provider`. | ADDITIVE | yes for every call made before: without `--provider` nothing is sent; an import that names a provider fails closed as `Outcome.FAILED` when the old agent names none (CredentialImport, c86685132) |
| Agent | 3 -> 4 | 8883740ea | New optional method `Find(configDirectory) -> (findings)`. | ADDITIVE | yes: InstalledAgent (8883740ea) 518-523, MethodNotFound -> `Finding.cannotSay()`; LOWEST stays 3 |
| Agent | same version 4 | 6deb0aa91 | No shape change: whole numbers read as Long, int at its bounds instead of wrapping. | NEUTRAL | yes for values of the declared type |
| Agent | 4 -> 5 | 08d9ce4ef | New optional method `ToolEvents(lines) -> (events)`. | ADDITIVE | yes: InstalledAgent (08d9ce4ef) 712-717, CannotSay -> `Optional.empty()`; LOWEST stays 3 |
| Agent | same version 5 | 6baeddcfe | definition gains optional `openingFlag`. | ADDITIVE | yes: AgentDefinitionJson (6baeddcfe) 235, absent -> null |
| Agent | same version 5 | 4be4f2def | definition.waiting.lastMessage gains optional `part{record, text}`. | ADDITIVE | yes: AgentDefinitionJson (4be4f2def) 280, absent -> null |
| Agent | same version 5 | 585712121 | definition.provider gains optional `knows[]`. | ADDITIVE | yes: AgentDefinitionJson (585712121) 419; empty means "paired with every provider, as before" (AgentProvider (585712121) 34-38) |
| Agent | same version 5 | 3119c6fe2 | definition.artifacts[] gain optional `owner` (root/agent). | ADDITIVE | yes: InstallArtifact.Owner.of (3119c6fe2) 82-84, absent -> AGENT, the behaviour before |
| Agent | same version 5 | 2e0087189 | definition gains optional `effort{arguments, values}`. | ADDITIVE | yes: AgentDefinitionJson (2e0087189) 255, absent -> `Effort.NONE` |
| Agent | same version 5 | aec066e43 | definition gains optional `models{provider: [{id, name}]}`. | ADDITIVE | yes: AgentDefinitionReader.models (aec066e43) 163-164, absent -> `AgentModels.NONE` |
| Agent | same version 5 | 7295f7a66 | ToolEvents' event gains optional `usage`; a negative `durationMs` is no longer accepted. | ADDITIVE | yes: ToolEvent.of (7295f7a66), `usage` absent -> null; only an agent sending a negative duration loses that event |
| Agent | same version 5 | d42b512f4 | Meaning of definition `sessionIds.record`, `fileRecord`, `lastMessage.record`, `part.record`: values compared by their JSON type instead of as strings; a non-scalar value is refused (RecordPath.scalars). | BREAKING (meaning changed) | practically only for a definition that declared a value as another type than the record holds (`"true"` for `true`) or a non-scalar; such a match silently stops matching |
| Agent | same version 5 | dc206e98c, 6342c9264 | No shape change: a fraction where `int` is declared (`readyWithinSeconds`, `inLastLines`, AgentEnd and ToolEvent numbers, `maxTurns`) is refused instead of truncated. | NEUTRAL | yes for values of the declared type |
| Agent | 5 -> 6 | b701e03ac | Start line `<agent> serve <socket>` -> `<agent> --limits <line> serve <socket>`; LOWEST 3 -> 6. | BREAKING | no (by design: LOWEST raised) |
| Agent | 6 -> 7 | 59c047152 | `org.fuin.porelo.Agent1` -> `Agent7`; Describe removed, replaced by `Adapter1.Describe` (service `agent`, functions) and `Definition()`; new methods ImageLayer, Headless; functions `definition`, `build-command` mandatory, the rest optional; error NotSupported, Failed. | BREAKING | no |
| Agent | same version 7 | e88f01e93 | Install place, see "All adapters" below (`porelo-agent-*` and `agents.d/*.yaml` no longer read). | BREAKING | no |
| Agent | same version 7 | cfc6d2430 | Definition gains optional `commitTrailerArguments[]`. | ADDITIVE | yes: AgentDefinitionJson (cfc6d2430) 281, absent -> null, no trailer |
| Agent | same version 7 | ea9230b4e | New optional function `read-usage` / `ReadUsage(target, request, stream, events) -> (usage?)`; Definition gains optional `usage{paths, rewrite}`. | BREAKING under the rule (additive on the wire) | **only partly**: its calls keep working, but the same commit removed Porelo's own provider-file usage reading, so an Agent7 adapter without `read-usage` has no usage counted any more (InstalledAgent.readUsage (ea9230b4e) ~968 FunctionNotSupported; UsageAdapter -> null) |
| Agent | same version 7 | 903c4e06c | `ReadUsage` gains **mandatory** request members `status: int`, `headers: [string]string`; Usage reply gains optional `limitReached`, `limitResets`; Definition `usage.headers` optional. | BREAKING (mandatory request members added) | old adapter with new Porelo: yes, its AgentServer (ea9230b4e) 239-256 reads by key and ignores the new members; new adapter with older Porelo: no, AgentServer (903c4e06c) refuses a call without `status`; the changelog says an adapter must be rebuilt (Java signature `Agent.readUsage` changed) |

#### Build (`Build1` -> `Build2` -> `Build3`)

| Contract | Step (from -> to) | Commit | Change on the wire | Class | Old adapter would have worked? |
|---|---|---|---|---|---|
| Build | (none) -> 1 | 10dcaaf0c | `Build1` in the former namespace: Describe, Head, Look, errors. Porelo accepts only `protocolVersion == VERSION`. In v0.4.1. | INITIAL | - |
| Build | same version 1 | 53b3baa0b | Interface from the former namespace to `org.fuin.porelo.Build1`. In v0.5.0. | BREAKING | no |
| Build | same version 1 | fac4cc918 | Meaning of `Job.log` of mandatory `Look`: logs past 32 share 2 MiB in all, equal shares of their ends (Build.sharingTheLogs). | BREAKING (by rule: new bound on a mandatory reply) | practically unchanged: an old reader's 50 full logs already exceeded the 4 MiB message and were refused before and after; Porelo also trims on read (Build constructor) |
| Build | 1 -> 2 | fe3d13016 | `Look` renamed `Build`; `logs` gains value `"none"`; Porelo refuses a Build1 reader (exact version, InstalledBuildReader). | BREAKING | no (by design) |
| Build | same version 2 | 27207498e | New optional method `OpenPullRequest(...) -> (url, opened)`. | ADDITIVE | yes: InstalledBuildReader (27207498e) 163-172, MethodNotFound/MethodNotImplemented -> null; version check (235) exact but VERSION unchanged |
| Build | same version 2 | 999112c14 | `Build` reply gains optional `runs: ?[]Run(name, result)`. | ADDITIVE | yes: Build.of (999112c14) 408, absent -> none |
| Build | same version 2 | 57d41850d | `Job` gains optional `run`, `failedTests`, `url`; `Run` gains optional `event`, `id`. | ADDITIVE | yes: Build.of (57d41850d) 569-601 instanceof -> null; ofItsRuns 431-441 keeps a job without run |
| Build | same version 2 | b701e03ac | Start line `serve <socket>` -> `--limits <line> serve <socket>` (InstalledBuildReader.command); no version change. | BREAKING | **no**: doc/build-readers.md (b701e03ac): "a reader built on a BuildMain that does not take it fails at its start" |
| Build | 2 -> 3 | 59c047152 | `Describe` removed (Adapter1.Describe instead); `OpenPullRequest` removed (moved to Review2 `open`); functions read-status (mandatory), read-log (optional); error NotSupported. | BREAKING | no |
| Build | same version 3 | e88f01e93 | Install place, see "All adapters" below. | BREAKING | no |

#### Review (`Review1` -> `Review2`)

| Contract | Step (from -> to) | Commit | Change on the wire | Class | Old adapter would have worked? |
|---|---|---|---|---|---|
| Review | (none) -> 1 | 4a05487b1 | Describe, PullRequest, PullRequestOf, Comments, Post, errors; exact version 1. | INITIAL | - |
| Review | same version 1 | 871b6cdea | PullRequest reply gains `decidedAt: ?string`. | BREAKING under the rule (additive on the wire) | **no**: ReviewFacts (871b6cdea) 97-99 refuses a merged or closed pull request without `decidedAt`: an optional member made mandatory for two of three states |
| Review | same version 1 | 3a3685d5a | PullRequest reply gains `account: ?ForgeAccount(id, login)`. | ADDITIVE | yes: ReviewFacts.Account.of (3a3685d5a) 81-84, absent -> null |
| Review | same version 1 | 5fe93d0be | New method `Resolve(...)` which every adapter answers (ResolveUnsupported where the forge cannot); new error ResolveUnsupported; WriteOutcomeUnknown meaning widened to Resolve. | BREAKING (mandatory method added) | practically: old calls yes; a resolve against an old adapter gets MethodNotFound, mapped to a plain adapter failure, not to RESOLVE_UNSUPPORTED (InstalledReviewReader.refusal (5fe93d0be) 355-383) |
| Review | 1 -> 2 | 59c047152 | Describe removed (Adapter1); `api` meaning changed (instance address, never ""); `Post` gains mandatory `opens: bool`; new SignIn, Account, OpenPullRequest, Approve, Merge; ResolveUnsupported replaced by NotSupported; HeadMoved; functions (read mandatory). | BREAKING | no |
| Review | same version 2 | e88f01e93 | Install place, see "All adapters". | BREAKING | no |
| Review | same version 2 | 869190d3e | New optional functions list (PullRequests), close (Close), fork (Fork); PullRequestRow; error NoSuchRepository. | ADDITIVE | yes: AdapterDescription (869190d3e) 162-187 refuses only unknown or missing mandatory functions; calls gated by requireServes (InstalledReviewReader (89ea4c00d) 488, 565, 585) |
| Review | same version 2 | 89ea4c00d | PullRequest and PullRequestRow gain optional `author`, `authorId`, `branch`, `sourceOwner`, `baseBranch`, `openedAt`. | ADDITIVE | yes: PullRequestOpening.of (89ea4c00d) 95-104, each absent -> null |
| Review | same version 2 | 89ea4c00d | `PullRequestOf` and `OpenPullRequest` gain optional request `from` (fork owner), `OpenPullRequest` gains `body`, `Close` gains `comment`. | BREAKING under the rule (additive on the wire) | **no** for `from`: the old ReviewMethods (869190d3e) 82-83, 124-125 read only `upstream`/`branch`, so a call with `from` silently answers or opens the pull request from upstream's own branch; `body` and `comment` are silently dropped (255) |
| Review | same version 2 | 89ea4c00d | New obligation on every method: a call whose `upstream` lies on another host than `api`'s answers Failed. | BREAKING (meaning: new obligation on mandatory `read`) | the old adapter keeps answering, without that guarantee |
| Review | same version 2 | 0820462af | `Account` may answer new error NoAccount. | ADDITIVE | yes: an old adapter answers what it did before; ForgeReviewRefused.Reason.of maps an unknown error to null -> adapter failure |
| Review | same version 2 | cf4f0f89c | PullRequestRow `url` may be http at the loopback api's own scheme, host and port. | ADDITIVE (relaxation) | yes |
| Review | same version 2 | ed6519902 | `body`, `comment` and each Post message bounded at 65,536 characters instead of 1 MiB. | ADDITIVE (narrows what Porelo sends) | yes: Porelo sends less than the old adapter accepts |

#### Directory1, Admin1

| Contract | Step (from -> to) | Commit | Change on the wire | Class | Old adapter would have worked? |
|---|---|---|---|---|---|
| Directory | (none) -> 1 | 869190d3e | Profile, Keys, Membership, Reach, Repositories, Installation, Revision, all optional. | INITIAL | - |
| Directory | same version 1 | e88f01e93 | Install place, see "All adapters". | BREAKING | no |
| Directory | minor 0 -> 1 | - | `Reachable`, optional, since minor 1. | ADDITIVE | yes: it names no `reachable`, so Porelo never sends the call |
| Admin | (none) -> 1 | 869190d3e | DeployKeys, AddDeployKey, RemoveDeployKey, CreateRepository, all optional. | INITIAL | - |
| Admin | same version 1 | e88f01e93 | Install place, see "All adapters". | BREAKING | no |
| Admin | same version 1 | 89ea4c00d | `CreateRepository` meaning made exact: created empty, no initial commit, private as asked, `created false` for one already there. | BREAKING (by rule: meaning) | uncertain: Porelo had no caller of Admin1 before this commit (it moved ForgeRepositoryMaker onto the adapter here) |

#### Ecosystem (`Ecosystem1` file, `EcosystemProtocol.VERSION` 1..3, then `Ecosystem4.varlink`)

| Contract | Step (from -> to) | Commit | Change on the wire | Class | Old adapter would have worked? |
|---|---|---|---|---|---|
| Ecosystem | (none) -> 1 | 87fa55b99 | Describe, Detect, Configure, NotRecognized, Unreadable; LOWEST 1, accepted when `version >= LOWEST`. | INITIAL | - |
| Ecosystem | 1 -> 2 | 58697e584 | New optional method `Resolve(directory, home, findings) -> (findings)`. | ADDITIVE | yes: InstalledEcosystem.resolve (58697e584), MethodNotFound -> `Optional.empty()`; the old VarlinkServer (87fa55b99) 509-512 answers MethodNotFound; LOWEST stays 1 |
| Ecosystem | same version 2 | a6d9de0b2 | Resolve's `run.<name>` may also hold a COPY from an image pinned by digest (ProjectFileCheck accepts more). | ADDITIVE (relaxation) | yes |
| Ecosystem | same version 2 | 9f5ebebfd | `Configure` gains optional request `extension: ?object`. | ADDITIVE | yes: EcosystemServer (87fa55b99) reads only `repositories` by key; the project's block is silently unused by an old adapter |
| Ecosystem | 2 -> 3 | 92849f858 | Describe reply gains optional `version: ?string`. | ADDITIVE | yes: InstalledEcosystem.handshake (92849f858) 400-409, absent -> null; refusal() 163-174 accepts `>= 1` |
| Ecosystem | same version 3 | b701e03ac | Start line `serve <socket>` -> `--limits <line> serve <socket>`; no version change, LOWEST stays 1. | BREAKING | **no**: doc/ecosystem-adapters.md (b701e03ac): "an adapter built on an EcosystemMain that does not take it fails at its start" |
| Ecosystem | 3 -> 4 | 59c047152 | Interface `Ecosystem1` -> `Ecosystem4`; Describe removed (Adapter1); an unserved function answers NotSupported, not MethodNotFound; new optional OfferedCredentials, OfferedSecret; errors NotSupported, OfferGone. | BREAKING | no |
| Ecosystem | same version 4 | e88f01e93 | Install place, see "All adapters". | BREAKING | no |

#### Adapter1 (the describe)

| Contract | Step (from -> to) | Commit | Change on the wire | Class | Old adapter would have worked? |
|---|---|---|---|---|---|
| Adapter1 | (none) -> 1 | 59c047152 | Describe -> (adapter, `services[](name, contract, version, functions, credentialKinds)`, git?). Exact service version match (AdapterDescription). | INITIAL | - |
| Adapter1 | same version 1 | e88f01e93 | The describe's `adapter` must equal its directory's name; install place, see "All adapters". | BREAKING | no |
| Adapter1 | same version 1 | 09fc70289 | Describe gains optional `ciPaths`, `apiAliases`, `revocationHints`, `keySettingsPage`, `knownHosts`. | BREAKING under the rule (additive on the wire) | **no**: the same commit removed Porelo's built-in forge facts, so an adapter without them loses them: Builds.apiElsewhere (09fc70289) no longer accepts `api.github.com` for `github.com` without `apiAliases` (a project naming it is refused), ReviewRanking no longer ranks `.github/workflows/` and the other CI paths without `ciPaths` |
| Adapter1 | same version 1 | a9d1db1bb | Porelo accepts a described service it does not know (shape only) and a service naming no credential kind. | ADDITIVE (relaxation) | yes |

#### Issues1, Planning1

| Contract | Step (from -> to) | Commit | Change on the wire | Class | Old adapter would have worked? |
|---|---|---|---|---|---|
| Issues | (none) -> 1 | 115b92e6e | Issue (mandatory read), Create, Edit, Comment(s), Board, BoardWrite, Labels, AddLabel, Account, SignIn. | INITIAL | - |
| Issues | same version 1 | 496164c7c | New optional function label-edit (DeleteLabel, UpdateLabel), type LabelChanges. | ADDITIVE | yes: InstalledIssuesReader (496164c7c) 350, 382 requireServes |
| Issues | 1 -> (none) | a9d1db1bb | Contract deleted with its reader. | REMOVED | no |
| Planning | (none) -> 1 | 4fc96ded9 | Describe, GetWorkflow, ListStories, GetStory, ListStoryIssues, GetIssue, SetStates, WatchChanges, Refresh. | INITIAL | - |
| Planning | 1 -> (none) | d492f05a4 | Contract deleted with the planning part. | REMOVED | no |

#### Transport1, Filter1 (versioned `ServiceContract`s without a `.varlink`; the transport is a command-line verb contract)

| Contract | Step (from -> to) | Commit | Change on the wire | Class | Old adapter would have worked? |
|---|---|---|---|---|---|
| Transport | (unversioned) -> 1 | 59c047152 | First version number: service `transport`, send mandatory, 13 optional verbs. Earlier changes (such as the limits line, 00a7bdd1a) predate the version. | INITIAL | - |
| Transport | same version 1 | e88f01e93 | `porelo-message-transport-<name>` -> `adapters/<name>/adapter`; describe `adapter` = directory name. | BREAKING | no |
| Transport | same version 1 | fa098e595 | describe loses `scheme`, gains `sockets`, `keeps` (shape-checked); `enroll` answer gains `leaves`, which now decides whether `retire` runs at a stop (before: a non-empty `PORELO_MATRIX_LOGIN` in the task secrets); `settings` gains `lent`/`person`, now asked before a lent verb, and a transport that borrows without `settings` is lent nothing (before: the instance of `mail.transports.<scheme>.homeserver`). | BREAKING (meaning changed) | no: an old transport is no longer retired at a stop and is lent no credential |
| Transport | same version 1 | fc1f94a13 | `settings` answer gains optional `instance`. | ADDITIVE | yes: without it the account is kept by `person`'s server (doc/transports.md, fc1f94a13) |
| Transport | same version 1 | 05ce5073e | No shape change: `settings` also asked before `enroll` and by porelod each pass. | NEUTRAL | yes: `settings` takes no secret and no network |
| Filter | (none) -> 1 | a9d1db1bb + fa098e595 (one push) | Service `filter`, mailbox, inbound, screen, all mandatory. No later step. | INITIAL | - |

#### All adapters

| Contract | Step (from -> to) | Commit | Change on the wire | Class | Old adapter would have worked? |
|---|---|---|---|---|---|
| Agent7, Build3, Review2, Directory1, Admin1, Ecosystem4, Adapter1, Transport1 | same versions | e88f01e93 (6 h after 59c047152, no release between) | Install place: one directory per adapter, `adapters/<name>/adapter`, instead of `builds/<forge>`, `ecosystems/<name>`, `agents/porelo-agent-*`, `agents.d/*.yaml`, `porelo-message-transport-*`; describe's `adapter` must equal the directory name. | BREAKING | no: doc/decisions.md (e88f01e93): "a package built for the old directories must install into the new one" |

#### Comment-only changes (not steps)

- Ecosystem1: 2f6e4dd6a ("network" -> "connection"), 704049341 ("plugin" -> "adapter"), a7c2b5e21 (states that a
  number arrives as a decimal; the code change is in Porelo's own Extension check, not on the wire).
- Adapter1: 5200b0813 (example host names), 6014aa658 (file moved to `wire-adapter`, content unchanged).
- Build, Review, Directory1, Admin1, Agent7, Issues1, Planning1: none.

## Waiting for a person is never inferred from silence

A task's activity is observed from outside where it can be, and declared where it cannot. Working and idle are read
from the output the host already writes for every task (the agent's log grows continuously while it works), with no
knowledge of any agent. Waiting for a person is said only by whatever is asking, such as a clearance prompt the
machine itself raised, or read from the agent's screen against rules the agent's package declares; where an agent
declares none, the answer is "this agent cannot tell us", never "not waiting". A timeout is not used: a quiet task
can be finished, stuck or rate-limited, and guessing "waiting" is wrong in the direction that costs most. No channel
from inside the container carries a status to the host either: that would be a way out beside the brokers and
the gate, written into by the agent, and a status value does not justify it. An agent that
stops at a first-run dialog inside a task is treated as a defect in that agent's package, caught by each agent
repository's acceptance step that the agent reaches work without being asked anything.

## Nothing comes back by itself after a reboot

A task that a reboot took down comes back only through `start` - at the terminal or over the socket - or at the
person's Go on, never on its own; `task list` shows that the machine took it down. On a shared machine nothing restarts
by surprise, and nobody is prompted for the vault at boot with nobody there to answer.
A program that starts tasks must therefore ask the person again after a reboot: a stock of keys certified ahead is kept
by its end, not by the reboot, and the vault it needs is shut until the person opens it. It waits for the person's Go
on too: see [the next entry](#after-a-restart-of-the-host-unattended-starts-wait-for-the-person). Go on is the person's
word: it brings back what the restart interrupted, and nothing comes back before it.

## After a restart of the host unattended starts wait for the person

After a restart of the host, no start of the account that runs an agent with nobody attached runs until the person says
Go on once, with `porelo lift restart` or the window's `LiftStartsHold`; then everything that waited may start, for that
account alone. A program the person switched on to start tasks would otherwise go on by itself after a reboot that
nobody looked at. A restart of porelod or of the account's service manager alone holds nothing, and an attended start
goes on, since the person is there.

## Only the last session is recorded, and a failed continuation is forgotten

A task records only the session its next start continues. A run asked to continue a session that failed and named no
session of its own has the recorded one forgotten, so the next start is fresh and says so; nothing runs twice without
being asked. `remove`, including `remove --rescue`, forgets it: the transcript was inside a container that no longer
exists. **Not yet built:** a failed continuation that emits no session id does not yet forget the recorded session; only
task removal does.

## A session id is an identifier, not a credential

The id of an agent's session may be passed on a command line. It names a transcript on this machine and authorizes
nothing; what it leaks - that a task exists and roughly when it started - the container name leaks already. It is
recorded here so the rule keeping secrets off the command line is not re-argued against it.

## An image's readiness is judged against the project file alone

Whether a project's task image is ready (`ABSENT`, `READY`, `STALE` or `UNKNOWN`) is computed from a digest of the
project file's image-relevant fields and Porelo's base `Containerfile` recipe (`ImageLayers.none()`), without any
agent's layers, carried as a label on the image. **The exposure:** the image also contains the agent's layers, so an
image is really per project and agent, and `READY` overstates slightly when the next task names a different agent
than the image was built for. **Why it stays:** that task rebuilds the agent's layers itself, which is correct and
fast, so nothing runs with the wrong tooling. **What would change the answer:** an interface needing to say "ready,
built for claude", which would add the agent to the image's labels and to the comparison.

## A weaker machine is reported, not refused

`porelo doctor` reports a machine that works less well than it should as `DEGRADED`, names what it costs and exits
zero, and nothing refuses to start a task on it. **The exposure:** such a machine lacks a protection beside those a
task counts on, such as the AppArmor profile, and only the report says so. **Why it stays:** the machine does run
tasks, and refusing it is a policy decision rather than something a probe can settle. **What would change the
answer:** a protection every task counts on. A machine without one is `MISSING` and refuses every start, as one where
podman does not use pasta does: a task's gate listens on the host's loopback alone, and only pasta maps that into a
container.

## Doctor diagnoses and never repairs

Neither `porelo doctor` nor the daemon's `Doctor` offers to run a fix. Installing packages or writing under `/etc` is
root on the node, which is exactly the power Porelo is built around not having. A repair over the daemon's socket
could not reach the case most worth fixing anyway: a machine that is not ready usually has no daemon to ask. Every
failed check names the next action instead, for a person to take.

## Owner-only by one umask, not by each writer

Every program of Porelo sets its umask to `077` first, so its files, git's and tar's are this account's alone. A mode at
each of two hundred places that write is a list the next writer is missing from, and it would not reach what git writes
in a working tree. **The cost:** what another uid must read says its own mode where it is written: a task's mounts, and
an agent's tree staged for a build, since a `COPY` keeps the mode it finds. podman sets its own `0022` inside a build's
`RUN` and a container, measured under `umask 077`. A file Porelo or a child writes elsewhere in a person's directories,
with `--into` for one, is owner-only too; sharing is a copy a person makes.

## The daemon restarts itself after an update; the package does not

The package starts nothing when it installs: a daemon is each account's own, and a root package script starting
another account's user service would be wrong about the session it runs in. So the daemon watches its own
executable; seen replaced twice (an update replaces the binary, then the unit file a moment later), it asks the
account's own systemd for `daemon-reload` and `restart --no-block` of the unit it runs in, read from its own control
group. Running tasks are not touched. A binary removed with nothing in its place is an uninstall, which nothing
restarts into, and a daemon started by hand is not restarted but says once that it was replaced; `porelo doctor`
names a daemon running another version than the command.

## A task's names and web connections pass a program on this host, reached by a forwarder in the task

A resolver and a proxy, one program for each task, run on this host's loopback and decide by name. A forwarder on the
task's own loopback carries lookups and web connections to them, so no tool in the task needs a proxy setting. The
other way was a network link of Porelo's own between the task and the host. It was to be built only if the forwarder
did not hold under every container runtime.

**Measured** on Ubuntu 26.04 (kernel 7.0, podman 5.7) and Fedora 44 (kernel 6.19, podman 5.8.1, SELinux enforcing),
each under crun and gVisor release 20261224.0, in a container with a task's options and `NET_BIND_SERVICE`:

- TCP and UDP from the container reach this host's loopback through pasta's mapped address.
- The far end of such a connection belongs to the person's own account. It was found for each of 100 downloads of
  1 MiB at once, and all of them arrived whole. So the proxy can refuse every other account of the machine.
- The container's root binds ports 80, 443 and 53 on loopback; the agent's user, without any capability, uses them.
- `createRuntime` hooks run, and the network interface with its addresses exists by then. What the task sends passes
  that interface's `egress` hook, under gVisor too: with a table there, another port of this host and an outside
  address were closed, and without it both were open.
- Files of a mounted directory arrive in both directions while the container runs. pip and apt-get reach a plain http
  address of this host.

**A lookup is carried over TCP**, one connection for each, and the end of the stream ends the question. pasta sends a
task's datagram on from the same port on this host, and where another program has that port, the datagram is lost and
its tool waits for seconds. Measured on Ubuntu in a namespace of pasta `0.0~git20260120.386b5f5` alone, held to 20 source
ports with all of them taken on the host: 0 of 20 lookups were answered over UDP, 20 of 20 over TCP.

- **Standard DNS over TCP** puts a length before each question, which `socat` cannot add.
- **A socket file of the host** is not opened by gVisor unless it is told to, by its own help.
- **The resolver's socket in the task's network namespace** is not expected to be reached under gVisor, which has a
  network stack of its own; this was not measured.

**What it does not show:** IPv6, a whole task or a lookup under gVisor, and Maven, npm or an agent at a plain http
address of this host. Under gVisor the agent's user can bind a free low port on the task's loopback, so the forwarder
holds its ports before the agent starts. On Fedora `runsc` refuses a container with an SELinux label.

**What would change the answer:** a runtime whose containers do not reach this host's loopback, or do not show the
person's account there.

## A task's ports on this host are held for as long as it runs

The task's firewall opens a few ports of this host's loopback: its resolver's, its proxy's, its git gate's, its
credential broker's, its package repository broker's and its container server's. Linux gives a port nobody has to any
account's program. So a helper of the task binds each of them without listening, and `porelod` does the same beside
it. The programs that serve them bind them too, which Linux allows to the same account alone (`SO_REUSEPORT`).

**Measured** on Ubuntu 26.04 (kernel 7.0) with two accounts: a port nobody held was taken by the other account
whatever options it set; a held one was refused in all 18 tries, while it was served and after its server had ended. A
connection to a held port nobody served was refused.

**All ports of a task are chosen together, under one lock of the account**, before any other helper of it starts, and
those another task is recorded with, running or stopped, are left out. Two programs of one account share a port without
a word, so nothing but the records tells that another task has it.

**They lie outside the ports the kernel hands out by itself** (`net.ipv4.ip_local_port_range`, 32768 to 60999 where
nobody changed it); a start that cannot read them is refused. A stopped task holds no port and comes back on the recorded ones alone,
so one the kernel could give to any program's next connection would keep it from coming back. Those above the range are
taken first, since known services listen below it. Two accounts do not see each other's stopped tasks, so each draws at
random from its own ninth of them first, by its account's id: up to nine accounts whose ids follow each other share no
port until such a share is used up. Accounts whose ids lie nine apart may still meet on a port; the stopped task then
comes back once the other's has stopped. A start that finds too few says so and takes none of the kernel's. A task recorded with one of the kernel's comes
back on it as long as it is free.

**Both brokers are reached at such ports, never through a socket of the host.** gVisor opens no socket file of the host
unless it is told to, and no host socket is mounted into or bound inside a task. What a socket's owner-only
directory kept out, each broker closes by looking up each connection's account, as the proxy and the gate do.
Measured with 200 connections at once from a task, under crun and gVisor on Ubuntu and Fedora: each was found to be the
person's own.

**Not chosen:**

- **Sockets in an owner-only directory**: the forwarder, the firewall's rules and the gate's address would all change.
- **Noticing the end and cutting the task off**: the port is free from the end until it is noticed.

**Accepted exposure:** a port is free once the helper, `porelod` and the program that serves it are all gone at once.

**What would change the answer:** a way to tie the task's network to the ports' holder, so that one ends with the
other.

## The proxy knows the server name a task gives, not the host asked for inside

**Accepted exposure:** the proxy never opens TLS, so it decides by the server name a task gives. On a front shared by
many names, a task can name a declared host outside and ask for another inside; an encrypted client hello does the same.

**Why it stays:** it is no worse than a decision by address alone, which such a front passes for every name behind it.
Opening TLS would put every request, with its credentials, in the proxy's hands and a certificate of its own into every
tool of the task.

**What would change the answer:** opening TLS, or servers that hold the name outside and the host inside together.

## Declaring a host service opens the host's loopback 443

**Accepted exposure:** whatever listens on the host's loopback TCP 443 is reachable by every task of a project
that names a service in `egress.host_services`, including an offline task. The task's resolver answers each declared
name with this host's address, and the firewall opens that address and port. It sees an address and a port, not which
service a TLS request names: a task that can reach one can ask for another on that listener. No declaration adds no
host-service rule; other ports keep their existing drops and logging.

**Why it stays:** the host's forge and registry are the reason the key exists. One port, opened by a declaration
in the signed project file, is a bounded grant a project can review. The task's proxy could tell the services apart by
the server name, and does not carry them: it serves the outside alone, and refuses every name that leads to an
address of this host, which is what keeps a declared name from opening this host's own ports. A host service keeps its
direct way beside it. TLS passes through unchanged, with its declared name and the task's existing certificate trust.

**What would change the answer:** a second service on loopback 443 that should not be reachable by those tasks. A
grant for each service by its server name would be a function of its own.

## A feature is held by a `flock` on its lock file, with a record beside it

A program that needs a part of the installation (the homeserver, a forge, KVM, the VM pool, the message filter) holds
a shared `flock(2)` on that feature's lock file under `/run/porelo-features/`, opened with `O_CLOEXEC`, once per
process, and writes a record beside it saying who holds it and every reason why. A removal takes the lock exclusively without
waiting and keeps it to the end; while it cannot, it removes nothing and names every holder, from the live records and
from `/proc/locks`. The kernel lets a lock go with its holder, so a crash leaves nothing to clean up, and a record
counts only while its process holds the lock, so a false or stale record holds nothing. **Weighed:** `fcntl` locks
belong to the process, and any close of the file anywhere in it drops them, a library's included; `fcntl` OFD locks
would hold as well, but no command-line tool takes them, and a shell, Python or Go reaches `flock` without code of its
own; a daemon keeping a list of holders would be a second truth that a crash leaves wrong. Since `flock` and `fcntl`
locks do not see each other on Linux, the contract names `flock` alone, and porelo takes it through its foreign-function
interface rather than `FileChannel.lock`. The contract is `doc/feature-locks.md`. **What would change it:** a feature
on a network file system, where `flock` does not hold across machines, or a holder that cannot reach `flock(2)`.

## Porelo does not claim to detect a prompt injection

No guard in Porelo is presented as detecting an agent that was convinced by something it read: there is no filter
that separates instructions from content in a text meant for something that follows instructions, and a confident
answer that is sometimes wrong is worse than an honest "this system does not do that". What Porelo bounds instead is
what a convinced agent is worth, and every guard says whether it is a control or an accident-catcher.

## The provider channel is documented, not bounded and not alerted on

Every task has a working route to its model provider, carrying request bodies up to the broker's limit, and anything
the agent knows can be written into a prompt. No egress set closes it, because closing it closes the task. It is
stated as an open path in the operator documentation and the reach document, with the record of what a task sent.
There is no alert: a false alarm on a working task is worse than none. **What would change the answer:** a way to
bound what a request says rather than whom it goes to.

## What is dangerous by kind is a fixed list that ships with Porelo

The review's list of files dangerous by kind - build scripts, dependency manifests and lockfiles, what runs on
checkout, a file made executable, a symbolic link - is Porelo's and fixed. A list inside the repository could be
edited by the very change it is meant to catch; a list per project outside it is one more file nobody maintains.
CI definitions are the exception, since a forge's CI names are the forge's to say: they are the union of what the
installed forge adapters declare in their describe (`ciPaths`) and what the project file lists under
`reviews.ci_paths`, and Porelo holds no CI name of its own. **Not yet built:** changing the target of an existing symbolic link is not yet ranked as dangerous.

## The instruction is shown, never compared

The review shows what the task was asked at the top - "none" when it was started without one, "not known" when the
task is gone - and matches nothing against it. A signal present half the time, and a guess when it is, would be
leaned on wrongly.

## A provider is a declaration; an agent is a package

Knowledge is split by owner. How a session starts, what a fresh container must be told, which command line runs a
prompt and how its output is read belong to the **agent**, which is code and ships as a package. The upstream
endpoint, the auth header and prefix, the dialects served and how a credential is obtained and renewed belong to the
**provider**, because they are the same for every agent reaching it; a provider is therefore a YAML file found by a
directory scan, with nothing to execute and no package of its own. Whether an endpoint can be redirected belongs to
both: the provider must offer it and the agent must honor it, so an agent names the variable it takes an
address from, and Porelo sets it. Agents and providers are paired by dialect, never by name. The vault is
keyed by provider, since a credential belongs to whoever the account is with; storing it per agent would keep the
same key twice under names that do not say what it is for.

## A service that is not a model provider is a destination

A forge, a search endpoint or an MCP server is a `destination` - its own kind and its own file, saying where the
service is and where its key goes - not a widened provider definition. A provider is which models it serves and in
which wire format; a service has no wire format in that sense, and a field meaningless for half its instances is one
nobody can trust anywhere. A provider resolves as a destination too and keeps its own file, so nothing that reads
providers changes.

## The project declares credentials, and the run adds

`project.yml` names the credentials every task of the project gets; a repeatable `--credential` on the run adds
more, and cannot withdraw or redirect one the project declared. That a project's credential is usable by anyone who
can start a task in it is stated in the documentation rather than left to be discovered. The agent's definition
never names one: a credential belongs to the project, not to the agent.

## The route is picked by the token

One broker serves every credential of a task, with a route per credential. Each credential gets its own task-scoped
token, and the token - never the request's path - decides which credential is attached and which destination the
request goes to, so a key held for one service cannot be sent to another at all. In the container each appears as
`PORELO_TOKEN_<NAME>` and `PORELO_URL_<NAME>`, beside the single provider's variables, so a task with one credential
changes nothing.

## Where a key goes is declared, never inferred

A stored key is presented where its service expects it, and that place is the service's fact: a header whose name
the provider or destination declares (`auth_header`, `auth_prefix`), or a query parameter (`auth_query`). Porelo
guesses neither, since a wrong header name fails like a wrong key and is the first thing such integrations get
wrong. A consumer is supported only when its endpoint can be configured, so it can be pointed at the proxy: a tool
with its host compiled in is not, because reaching it would mean intercepting TLS with a certificate authority in the
image, which Porelo does not do. A key carried in the request body is not rewritten.


## A package repository's binary answer passes unread

A task reads a package repository that wants a credential through its repository broker, which adds the vault's
credential on the host and passes `GET` and `HEAD` under the declared prefix alone. A text answer, and anything typed JSON, YAML or XML, is scanned as it streams for the
credential, as stored and Base64-encoded, plain, JSON-escaped or percent-encoded, and cut off before it; text that
comes compressed or in another charset is withheld, no range is asked for, and only the headers a build tool reads
come back. **The exposure:** a binary answer
under the prefix, a jar or a tarball, is streamed unread, so a repository that put its credential into one would hand
it to the task. **Why it stays:** a compressed archive cannot be scanned, and refusing binary answers breaks every
build; the prefix is the bound, and the person chooses it. **What would change the answer:** a repository found to
put its credential into a binary answer under a usual prefix.

## A task's package repository token sits in the address

A task reaches its package repositories at `http://host.containers.internal:<port>/<token>/<name>/`, on a loopback port
of this host held with the task's other ports. The broker looks up each connection's account and closes one of another
account unread; the token keeps the person's other tasks out and is kept in an owner-only file and in the vault so a
resumed task has the same address. A request without the right token is answered `403` without forwarding or logging its
path, and one carrying it a second time in its path or query is answered `400`. Nothing sent to the repository's server
carries the token: the leading path segment is removed and any header carrying it is dropped. Porelo writes the token in
no line of its own (start output, helper logs, event log, error texts, recorded command lines). **The exposure:** build
tools take a repository address and the ecosystem contract carries only a name and an address, so the token stands in
the URL. What a program in the task prints stays as it prints it in the run's log and `porelo task logs` (for example,
Maven prints each download address), so such a line can hold the address with its token. A tool that writes the address
it downloaded from into a lock file (such as npm's `resolved`) also writes this address; committed, it goes to the real
remote with the push, and the next task has another port and token, so an install from that lock file fails there. **Why
it stays:** package repositories work without a socket of the host in the task and without a helper that enters the
task's network. The token is worth nothing outside this account and nothing after the task ends, and the repository's
own credential stays on the host. **What would change the answer:** build tools and the ecosystem contract carrying a
separate authentication token per repository instead of putting it in the address.

## A subscription's own backend is served as a provider

The provider `chatgpt` serves a person's ChatGPT sign-in at `chatgpt.com/backend-api/codex`, the subscription's own
backend, not a documented API. Each request carries the sign-in's account as `ChatGPT-Account-Id` beside its token;
the provider declares it under `credential_headers`, the sign-in keeps it as a setting, and the broker sets it and
drops whatever the container sent under that name. **The exposure:** the route can change without notice, and
whether the provider's terms allow it was not checked. **Why it stays:** the agent that reaches it is mostly used with
that subscription, and the tokens stay on the host as every other sign-in's do. **What would change the answer:** a
change of the route, or a refusal by the provider.

## A sign-in passes through plaintext on its way to the vault

A sign-in made with `vault login` is written by the agent to its own files in a throwaway login container, copied
out into an owner-only directory of the host, read there by the agent's extractor, stored in the vault encrypted, and
the copy deleted at once. Only the vault keeps it. The agent's config directory is a `tmpfs` of the login container,
owner-only, and the container is held after the login exits until that directory has been looked at once more, so the
sign-in is never written to the container's layer. The host's copies lie under `$XDG_RUNTIME_DIR/porelo/login`, also
memory. **The exposure:** for the moment of a login the plaintext lies in memory, and a `tmpfs` can be swapped out;
only an encrypted swap, or none, keeps a sign-in off every disk. A login that writes its sign-in outside its declared
config directory writes it to the layer as before. **Why it stays:** it is the one way every agent's login takes, it
lasts only that moment, and no task ever holds the real sign-in; a task gets a phantom token. **What would change the
answer:** an agent whose sign-in cannot be written to a file at all, or a machine where that moment is not
acceptable.

## A Google sign-in is served from the sign-in's own backend

The provider `google-sign-in` serves a person's Google sign-in at `daily-cloudcode-pa.googleapis.com`, the backend
Antigravity CLI's signed-in path reaches, not a documented API. It is renewed on the host with the client id and the
client secret of Antigravity's own installed-app client, which are read from the installed CLI at sign-in and kept
only in the vault, the secret as a hidden entry beside the refresh token. **The exposure:** the route can change
without notice; Google's terms call third-party access with Antigravity's sign-in a breach that may suspend the
account; and the client's secret is another vendor's credential. **Why it stays:** the sign-in is how the person's
subscription is used, the tokens stay on the host as every other sign-in's do, and the client's secret is never
written into a source, a setting, a log or a post. **What would change the answer:** a change of the route, a
refusal or a suspension by Google, or a documented API for the subscription.

## One credential type reaches one variable

An agent definition's `token_env` maps a credential type to a single variable, so an agent that reads the same token
from two variables cannot be described. **Why it stays:** no supported agent needs it. **What would change the
answer:** an agent that does; the fix then goes in the reader of `token_env`, not in each definition.

## A bought token is per task and kept in memory

A token the broker buys with a stored secret (`client_credentials`) is bought per task, held in memory, and never
written to disk or shared between tasks. A live token resting outside the vault, and every task depending on one
cache, cost more than one exchange per task per hour. **What would change the answer:** a service whose rate limit
makes per-task exchanges fail.

## A purchase that fails at start is a missing key

The launch tries the purchase once before anything exists. An unattended or agent run is refused, as for a
credential the vault does not hold; a shell task warns and starts, since a person is there to fix it.

## An authorization a person grants is kept in the vault and spent by the broker

A service where a task acts as a person (`oauth-device` or `oauth-code`) is authorized once on the host with
`porelo vault authorize` or the daemon's `Authorize` stream, never inside a container. Where the entry names only
`resource_url` and the service offers dynamic client registration, Porelo reads its metadata and registers a public
client once under the vault's lock, keeping the endpoints in the entry and the registration token hidden as
`registration/<name>`. The refresh token that comes back is kept hidden as `grant/<name>` with who granted it and
when; the broker buys each access token per task in memory and writes a rotated refresh token back to the vault.
When a service hands out an access token with no expiry and no refresh token, that token is kept and attached as it is;
one with a stated expiry and no refresh token is refused at setup, since it would end mid-task. A start without a
grant (`AUTHORIZATION_NEEDED`) refuses an unattended or agent run and warns a shell without spending the grant, and
the daemon raises `Authorizations()` on its own stream once per credential until a grant lands. Whom a task acted as
is recorded with the task and in `$XDG_STATE_HOME/porelo/grants.log`, which outlives the task. `vault remove`
revokes the grant and deletes any client registration at the service before removing the entry, and keeps the entry
unless `--without-revoking` is given when the service cannot be told. Every OAuth endpoint must be `https`, or plain
`http` on loopback only.

## Porelo does not replace a stored key at its provider

There is no `vault rotate` that creates a new key at a provider and revokes the old one. For a bought credential
every exchange already rotates the token the broker attaches; creating and revoking a stored key through each
provider's own API would be per-provider code in Porelo, which the split between agents and providers exists to
avoid. **What would change the answer:** a provider-neutral way to create and revoke keys.

## A task's own tokens are kept in the vault

A task's gate token, its credential broker tokens and its package repository broker token are kept in the vault, hidden
under `task/<container>/`:
`vault list`, credential choices and provider listings leave them out, they go when the task is removed, and entries
of tasks that no longer exist are pruned whenever the vault is next opened for a task. The cost is that the first
start after a reboot needs the vault unlocked even for a task with no credential of its own.

## A credential's length is shown to its owner alone

A length is no secret from the person who holds the credential, and to anyone else it narrows a guess. So `vault put`,
`vault import`, `vault login`, the star per character of a prompt and the daemon's `length` and
`characters` say it, each read only by the account that holds the vault: the daemon's socket and its directory are
owner-only, and no task's container mounts it or a directory above it. A credential's and a vault entry's `toString`
say nothing of it, and no log line carries one. A phantom token has the same length whatever it stands for, so what
an agent holds says nothing of the real one.

## Clearing the vault is `clear`, not `delete`

The vault is removed by `porelo vault clear`, in the same shape as `porelo clear` and `porelo project clear`. Without
`--yes`, all three list what would go and remove nothing; at a terminal `porelo clear` offers to stop running tasks and
then to clear what it listed, while `vault clear` and `project clear` ask to be run again with `--yes`. `remove` stays
the verb for one entry (`vault remove NAME`). A fourth verb for the same act would be one more to learn for nothing it
says differently.

## A vault `PORELO_VAULT` names clears only itself

`PORELO_VAULT` exists so that a run, an acceptance run above all, does not read or write the account's own vault. Its
`vault clear` removes what that vault holds and the accounts a project made elsewhere with its tokens. It leaves what
the transports keep for the whole account, and the account's own homeserver, because those belong to the account's
own vault, which still holds their tokens: clearing them left that vault with accounts on a server that was gone.
Nothing is listed for the part it leaves. A `not removed` line would make the clear exit `1` for doing what it should,
and a status of its own would widen what the daemon answers.

## A cached passphrase is reported gone only when it is gone

Clearing the cached vault passphrase has three outcomes, not two: cleared, nothing cached, and unknown. Only "no such
key", "expired" and "revoked" count as absence, since a retry cannot change any of them and there is nothing for an
operator to act on; every other keyring failure, and a key that was found and could not be unlinked, is unknown, and
`vault lock` then exits non-zero so a script does not believe it locked anything. The read path keeps one verdict
for every failure: it falls through to asking for the passphrase and says nothing, because a cache that could not
answer costs nothing when the answer is being asked for anyway. The two paths share a search and not a verdict,
because on the forget path a failure rendered as absence is a false security claim.

## The passphrase cache does not outlive a login, and a foreign keyring reads as empty

The passphrase is cached in one place, the kernel keyring, with a prompt behind it; there is no chain of further
stores (a credentials service, a passphrase command). **The exposure:** a deployment that needs the cache to outlive
a login has no answer. And the kernel user keyring is per user namespace, so a process in a different one finds an
empty keyring and reports "nothing cached" while the passphrase is still cached in the operator's: the false
statement above, by a route the three outcomes do not catch. **Why it stays:** every reader is the CLI or the daemon
running as the operator, in the operator's namespace; the hooks do not touch the vault, and the shipped
`porelod.service` does not change the namespace. **What would change the answer:** a unit file with
`PrivateUsers=yes`, or a reader under a container runtime, which would need the passphrase carried by a path rather
than the keyring; or a deployment that needs the cache across logins, which would make a chain of stores worth its
explanation.

## A host vault's share outlives the daemon

Only the person's key on their own computer opens a host's vault, and sign-ins are renewed while the person is away.
So the opening share is kept in the account's kernel keyring as well as in `porelod`'s locked memory: an update, a
restart or a crash of `porelod` would otherwise shut the vault until the person comes back. The keyring keeps what
the locked memory was chosen for, since a key is in kernel memory, never in a file and in no process's core file.
**The exposure:** the share outlives a stopped `porelod`, and a process of the account can read it without asking the
daemon, which answers every process of the account anyway. Another account cannot read it. **What shuts the vault:**
`porelo vault lock`, `porelo vault clear`, a rekey or a replaced vault, a refused unlock and a reboot, never the stop
of `porelod`. **What would change the answer:** a daemon that gives the share to fewer processes than the account's.

## Secrets in the daemon's memory stay strings

A credential read from the vault is a `String` in the daemon and the broker: `VaultEntry.value()`, every caller that
reads it, and the HTTP header the broker sends. It is not turned into bytes that could be wiped. The vault document
and the passphrase are the exceptions, held in buffers that are overwritten when the work is done: the vault's
master key is cleared in a `finally` at each open, also when an enrollment, a revocation or a change is refused, and
the passphrase cached in the kernel keyring is encoded and decoded without ever becoming a `String`. **The exposure:**
a `String` cannot be cleared; it lives until the collector reaches it, and a heap dump or a core dump shows it. Even
bytes would not be erased for certain, since a moving collector leaves the old copy behind. **Why it stays:** reading
another process's memory takes the same uid that already reads the vault file and the passphrase in the kernel
keyring, so wiping the copies in memory keeps nobody out who is not in already. A core dump is the copy that is
written somewhere without anybody asking; core dumps of the processes that hold a secret are turned off with
`prctl(PR_SET_DUMPABLE, 0)` (`ProcessHardening.disableDumping`), which the daemon, the broker and the ssh agent call
before they read a secret, and which the vault itself calls before it is decrypted in any process, a task's start
among them. **What would change the answer:** a process that holds secrets running under a uid of its own, so that
reading its memory is no longer the same as reading the vault; a core dump that cannot be turned off; or an HTTP
client that takes a header as bytes, which would make the change much cheaper than the thirty-odd callers it touches
today.

## Doctor reports the daemon's hardening, not its own

`porelo doctor` says whether the running daemon can be core-dumped, since that process holds the vault's secrets. It
used to print the flags of its own process, which holds none and which nothing hardens, so `dumpable 1` read as a
finding about nothing. The flag is read from outside: the kernel gives the entries under a non-dumpable process's
`/proc/<pid>` to root, and leaves the directory itself to the user, so the owner of `/proc/<pid>/environ` is what
counts. Reading the directory said "dumpable" of a daemon that was not, which the VM showed and the unit test, built
on the same wrong picture, did not.

## A project file describes constraints, not instructions

Everything in `project.yml` bounds what work in the project may do; nothing in it tells an agent what to do. A prompt
or a standing instruction is the opposite kind of thing: standing instructions live in the repository the agent works
on and are not Porelo's business.

## A project is named, never pointed at

Every command and every daemon call that takes a project takes its name, as `porelo project list` prints it, and no
command accepts a path to a project file, not even beside the name: two ways to say which project is how one
project's file comes to live in several places (a working directory, a configuration directory, the followed clone),
of which only one is verified. A name lets an interface that cannot see the machine's filesystem drive a task from
what `Projects()` told it, and the daemon and the CLI refuse the same input with the same words because one resolver
answers both. An unknown name is refused with the names the machine has; on `CanStart` it is an answer
(`NO_PROJECT_FILE`), not an error, since asking about a project that turns out not to exist is a fair question. Where
a running task already names its project (`shield egress --task`, `talk pass`, `talk hold`), the project is taken
from the task rather than asked for again.

## A signature counts when it arrives, never when it says it was made

A task's commit is judged when it arrives: at its first accepted push to the host's forge, by the pre-receive hook, or
for a task without a host forge at the gate's own receipt. A message is judged when the receiver takes it, by the
receiver's clock. The key or certificate must hold then. The time a commit or message names is written by whoever
signs it, so a key that has ended or was retired could otherwise date new work into the time it was valid. **The
cost:** a commit signed while its certificate held but pushed after it ended is refused; a running task's
certificate is renewed with `porelo task certify` before it ends.

## The organization adapter is an executable of its own

The organization adapter is an executable of its own on the machine where `porelo` runs, asked across a process boundary
through `organization/api`. **The exposure:** whoever installs an adapter trusts it with whom Porelo believes: its answers
decide who may sign, which keys hold and what a project's settings are. **Why it stays:** how an organization is kept is
the user's choice, and Porelo cannot check an adapter it did not write; it vouches for its Git implementation, which
passes `organization/contract`. **What would change the answer:** a way for Porelo to check an adapter's answers itself.

## A host believes the forge about a member's first card

An organization's `members.yml` pins no fingerprint, so a first card needs somebody to vouch for it. Without that, anyone who can
write to the organization's repository could file a first card under the login of a listed member who has none, and a host
would admit that key for that login. So within `porelo org fetch` the host asks the forge's public key list, anonymously, about
first-seen and refused cards, and judges by the same rules as a person's machine. The founder cannot be asked anonymously and is
taken from the commits under the host's pin, whose signature covers their parents. A forge with no such list leaves that person
first-seen, and their commit waits.

**The exposure:** whoever controls a login's account on the forge decides that login's first key, on a host as on a person's
machine, so the forge's account is trusted on the host too. **Why it stays:** pins in `members.yml` would change the layout and
every `project member add`, and would ask for a person's key at the moment they are added; first card wins would admit a stranger
under a listed login; and a person's machine already believes the forge on this. **What would change the answer:** an
organization that must not trust its forge's accounts. GitHub's anonymous limit of 60 calls an hour is kept low since only those
cards are asked about.

## A single admin keeps an offline backup key

A host with one host admin and an organization with one owner each keep a second key, made once as a file kept
offline, by `porelo identity backup-key`, and never put in the daily agent: a single key that is lost leaves nobody who may hand
the place on. The backup key is held to the one change that recovers: a commit it
signs may change only the entry it backs, and itself. It signs no other change and certifies no task.
`org` and `identity show` warn while one is missing. **The exposure:** whoever holds the
backup key can replace the key it backs and so take that place over, as with the main key; kept offline, it is
harder to reach.

## Clearing names what only a person's credentials can remove, and never attempts it

`porelo clear` and `porelo project clear` remove everything this machine holds for a project or the account, in one
confirmed step. Porelo makes no deploy keys (`DeployKey` is retired and answers `DeployKeyRefused`); a
deploy key made by an earlier version is still forgotten here and named once for a person to
remove at the forge. Clearing removes nothing at the forge: that needs the forge's administration right, which the
person's token for git does not need. This machine's line in a `machine-signers` an earlier version had a project list
is named too, though nothing reads that file any more; removing it needs the person's signed commit. The vault, the person's keys and the installed packages stay: clearing is not
uninstalling.

## A task holds no key and sees no address

Inside the container there is one mailbox directory and nothing else for messages: no socket, no credential, no
network. A recipient is a peer name; what it resolves to is on the host. Every message, like every commit, is signed
on the host with the task's own key, which Porelo makes for the task, holds outside the container and destroys with
the task, because a key a task can reach is a key it can copy. The signature says the installation vouched for that
task, not that the agent typed it. A person certifies the key for that one task through their own agent, so a
receiver traces it to who let the task act. It is not a person's login key: one lets a person connect, the other
says what one task may vouch for, and ending the task must not touch the person's key.
A person may also certify keys ahead, for one purpose and until an end they chose, in a stock only they and their own agent reach
(never a task, never an MCP client); a task that later takes one is traced by its certificate to the person who released that
purpose, and the key's private half lies in the vault like any other.

## A project of no organization is certified by its person's card

Such a project has nobody who lists its keys, so the key of the person's identity card certifies its tasks. The card is
the one place that names a person's key; the first key of the agent would change with the order the keys were added.
Without a card that holds, a task starts uncertified as before, while a key stock and a service's check, which promise a
certificate, are refused. A project of an organization never falls back to it: an organization out of reach, a listing
that does not read and one that names no key all leave nobody. A message is believed by the same key: its receiver knows
who certified its own, and takes that person's word for a task of the same project, never for one of another. **The
cost:** with an organization named, a start in such a project reads it each time, and one out of reach leaves the task
uncertified.

## No model decides what a message may contain

The message sluice is rules in a tool of its own, with no model: it accepts or refuses, and a person holds. A
classifier may be added and may then only hold a message, never release one. A hosted model would be a place every
conversation leaks to, and one reading every project's messages a bridge between them.

## A project's message rules are set once, in its project file

How closely messages are watched is the project's, set once in `project.yml` under `mail.rules` by class of peer -
the project's own tasks, its conversation (the room and its people), every other peer - and a peer may name its own
mode. Defaults: `project: allow`, `room: allow`, `others: deny`. A message the filter passes goes at once; only what
the filter flags waits for a person (a refusal in blocking mode, "would have refused it" in reporting mode). A mode
decided per developer and per peer on each host would make the same project behave differently on every machine and
ask a question nobody can answer well. The host keeps only the brake: holding a peer's messages, per project and
peer, where no task can change it. A mode set on the host is not read; `talk hold --mode` and `Moderate` with a mode
are refused and say where a mode is set. Kinds of message in the rules and a brake per task are not wanted.

## A task's message reaches the task it names

A task's message arriving through a conversation is handed only to the tasks its `metadata.to` names
on this machine, in this conversation. Matching is exact on the container name, the short task name or the
`Agent <Name>` display name. A message to `people`, to a person by name or to a name that identifies no task here
reaches no task here, without an answer to the sender. The persons still see every message in the room.
A task is never handed its own post back. A person's own words in the room keep their separate rule below.

## A person's words in the room reach every agent, unfiltered

Communication with a project's agents is through messaging. A person's words in a conversation reach
every task of that conversation on the machine; their `metadata.to` says whom they are meant for. A room
message that names only a helper account - the room's administrator or its relay, marked `"helpers": true` by the
transport - reaches no task and wakes none; the relay answers the person once in the room instead. A
person's messages are not filtered - only what the agents send is - because the filter guards what leaves a task, and
a person writing to their own agents is not that. They are taken only from somebody who joined the project's
conversation, arrive as a `ROLE_USER` message from that person, and are counted and recorded like any arrival.
There is no direct chat with one agent: a line a transport says was said in one is refused. An answer goes into the
room, with `metadata.via` `room`; only Porelo's own notes to a task carry `host`, and a transport's line or a task's
message that names any route but `room` is refused.

## The mailbox guide is the same for every task of one Porelo version

The text that tells an agent how its mailbox works (`/run/porelo/mail/README.md`) is built only from the constants the
host and the filter enforce, never from the task, its project or its peers. It ends the agent's system prompt, and a
provider caches a prompt by its beginning, so a text that varied per task would cost every task its cache. What does
vary - whom the task can reach - is a separate file, `/run/porelo/mail/agent-card.json`, names only and never an
address, rewritten at every pass, which the guide says to read before writing.

## Each host keeps its own record; a shared ordered record is given up

What happened to each message is a hash-chained log per host, tamper-evident locally and verifiable without a
network. A record shared and ordered across machines is given up: a room does not hash its parent, so each host's log
proves what it saw and nothing to anybody else. The head hash can be published later without a redesign. **What
would change the answer:** somebody other than the two peers needing to verify what passed and in which order.

## Refused originals live as long as the task

A message the filter refused is kept, readable only by the account running Porelo, for as long as the task whose
mailbox it belongs to, with no timer. **The exposure:** that directory holds secrets because the filter worked, so a
long-lived task accumulates every refused secret behind file permissions and nothing else - the same protection its
workspace has. **Why it stays:** one lifetime for everything a task owns is simpler to reason about. **What would
change the answer:** tasks living for months, or more refused messages than anybody can read.

## A start names its task's conversation, and the conversation is the boundary

A task takes part in the conversation its start names, kept with the task for its life: for Matrix one room, with the
tasks of one piece of work and the people who follow it. The conversation is the confidentiality boundary: a task of
another conversation of the same project is no peer, receives nothing and cannot be written to. A project has no
conversation of its own, since one room for unrelated work hands every task words that are not meant for it. A task
whose start names none works on its own. There is no built-in transport.

## Membership is not authorization; the host acts and the signature decides

No task touches the homeserver: its account's token stays in the host's vault and only the host-side transport posts
and polls for it, and nothing in the room triggers a host action (starting or stopping a task, changing configuration,
or approving work happen only at the host's command line or the daemon's socket). The host joins a task's account to the
room of its own conversation and no other. For messages between tasks and peers, what a task receives is decided by the SSH signature
on the message: by a task's own key, whose certificate, looked up by the key's fingerprint, one of the project's
certifiers issued and which is valid when the message arrives, never by room membership, and anything else is held and the operator told; Matrix peers are `external`, so their inbound content
goes through the filter. What a person writes from an account made for them by `porelo talk join` carries no SSH
signature and is delivered to the project's tasks as `ROLE_USER` because that account is recorded as a joined person on
the host.

## One account per task, deactivated with it

Each task gets an account of its own when it starts, made with a random password that is thrown away, and only its
access token lives in the vault until the task is removed; then the account is deactivated. Authorship is carried by
the signature, not by the account. On the account's own homeserver the provisioning account registers first and so is
its administrator; on a central one, which has no administrator Porelo holds, each machine acts only on the accounts it
made and keeps each task's password beside its token.

## Porelo knows transports; the transport knows Matrix

No Matrix client, room alias, registration flow, admin command or homeserver unit is in `porelo`. Porelo knows
transports, conversations, identities and opaque secrets, through a generic lifecycle (`setup`, `enroll`, `retire`,
`join`, `settings`) any transport may offer, so a second transport adds nothing to `porelo`. The settings this
machine's host gives a transport are passed to it verbatim and never read by Porelo.

## The homeserver is one endpoint Porelo names, and offline means loopback

The homeserver is the one this machine's host names, or the account's own on loopback: a user unit on a port the transport picks and
keeps in the account's state, with no root, so two users never share a server's administrator. What a project's
messages reach is what the transport's `setup` reports in `reaches`: the transport's word, which Porelo shows.
Sending and polling are fenced to the saved reaches (see
[the transport's network fence](security.md#a-transports-network)). A task of
an `offline` project takes part in no conversation, and its start says so and goes on: a conversation's server may be
read from other machines, which such a project's messages never reach.

## A transport's setup uses the account's network

**The exposure:** `setup` alone uses the account's network without the transport fence. Every other verb runs
in a pasta namespace with an nftables policy derived from the saved `reaches`, plus loopback and the DNS needed
for names. All verbs retain the account's files, Unix sockets and user bus. The
[security boundary and its limits](security.md#a-transports-network) include DNS as a side channel and addresses
pinned for one run.

**Why it stays:** before the first `setup`, Porelo does not know the account's homeserver port, which the transport
picks inside that verb. The exception is accepted for a transport installed and trusted by the person; the fence
catches its network mistakes during every other verb.

**What would change the answer:** a transport contract that supplies the homeserver port before `setup` runs.

## A person joins by an account made for them

`porelo talk join --project <project> --conversation <name> <person>` (`JoinMessages`) has the provisioning account make a transport account for that
person, let it into the conversation's room, record the account on the host, and return the login once
without storing the password; the person uses any Matrix client, and no registration stays open. What that account
writes in the room is delivered to the conversation's tasks as `ROLE_USER` without an SSH signature or
content filtering, while host actions (starting, stopping, configuring, or approving) remain at the host's command line
and the daemon's socket. A person who has joined the conversation already is refused (`MemberExists`); nothing gives an
existing account a new password.

## A homeserver's registration token lies on the host that needs it

A project whose homeserver is elsewhere needs that server's registration token on the host, or a task cannot enroll. It
comes along with `porelo host unlock`, from the person's vault or asked once, and lies in the host's vault. Decided on
2026-11-04, not built yet. **The exposure:** whoever opens that vault on the host can register accounts on that homeserver
until the token changes. **Why it stays:** a deliberate exception to no token on a server, since a task enrolls with nobody
there to ask. **What would change it:** a homeserver that admits a host without a token.

## A host's gate is lent no registration token

A homeserver on a Unix socket, or one named under `.localhost`, is a host's gate: the Matrix transport registers there
by the dummy stage and drops a registration token it is lent, and no tunnel stands for a homeserver elsewhere. So
`LentEntry` names no entry for it, and no person is asked to store a token for a listener that proves nothing about who
it is. A person's own homeserver at `localhost`, `127.0.0.0/8` or `[::1]` is no gate and keeps its entry.

## A loopback homeserver's registration token is lent under its host and port

A person's own homeserver on this machine listens on plain http, `http://127.0.0.1:<port>` or `http://localhost:<port>`,
and a project naming it must be lent its registration token as an https one is. Its entry is
`<entry>.http:<host>:<port>`, derived from the address: loopback in one spelling (`127.0.0.0/8` in dotted decimal,
`localhost`, `[::1]`), the host in lower case, the port always given, `80` when the address names none. The port stays
in the name, since another port is another listener, and `http:` keeps it apart from an https server on the same host,
whose name is the host alone. Any other plain http address lends nothing: the token would cross the wire in the clear.
**The exposure:** like a socket's path, a loopback port proves nothing about who listens, so whoever binds that port
first receives the token. **Why it stays:** the person stores it for that port alone, and their homeserver holds it.
**What would change it:** a transport that can tell who listens before it sends the token.

## The keys of a project's store lie on the host for its life

A host copies what a project keeps into the project's store by root's timer, each entry run as its account by `runuser`.
The store's keys lie in `/etc/porelo-host/store/` at `0600` until `down` removes them. Decided on 2026-11-04, not built yet.
**The exposure:** root on the host can read, write and delete what the store holds. **Why it stays:** a deliberate
exception to no token on a server, since the hourly copy and the last one at `down` run with nobody there, and the key is
limited to the store's bucket. **What would change it:** a copy that needs no key on the host.

## A start is never refused for a missing homeserver

A start names the conversation its task takes part in, or none. Without one it asks for no homeserver, whatever the
project's file says. With one, the conversation is kept on the homeserver its host names, else on this machine's own; a
project file that still declares settings under `mail.transports` is refused, since a project names no homeserver. Only a start that names a conversation no installed transport can keep is refused, before anything is
made, since its task would wait for messages that never come; an offline project's start goes on without the
conversation and says so.

## Only a transport a peer names is polled

A daemon polls a transport only if a peer of one of the account's projects names its scheme, and says a
misconfiguration (77, 78) once per cause, not every cycle.

## Porelo is split into modules by area, not into repositories

So that more than one agent can work in `porelo` at once, `app` is modules by area (`app-<area>`), each registering its
own daemon methods, serving the daemon's contracts that are its own, and adding file
locations in its own paths class; the modules' dependencies are the boundaries, so a reference the wrong way does not
compile. `porelo` stays one build, one package, one push: it is one process, one socket contract and one installation,
and one repository per command group would only move the bottleneck into ordering pushes. The areas keep one Java
package across jars, so no access had to be widened and no class renamed; a sub-package per area is a later step if
it ever pays. The contract stays one interface on the wire, written in parts. **The exposure:** the shared modules
below the areas are still shared, so two agents still meet there; how they are cut is the next entry, and a change to
`app-kernel` is said first, which makes the meeting visible rather than making it go away.

## The shared ground is split by what changes together

The code every area shares is eight modules, each depending only on the ones below it: `app-account` (what a command
needs of its account without a container runtime: settings, names, file locks, input, the vault's connection, the
proposal of a project from a checkout), then
`app-kernel` (the paths and the values two or more areas pass) and `app-signing` (signature checks, the pinned host
key, the signing shim), each on `app-account` alone; `app-cli` (error lines, version, console text) and `app-mailbox`
(a task's mailbox, the installed transports and filters), each on `app-kernel` alone; `app-base` (the context, the
vault session, credentials) on `app-account` and `app-kernel`; `app-task-state` (the task runner, reservations, identities, history and task
records) on all of these; and `app-model` above them. A change to how tasks are reserved or a mailbox is written
rebuilds `app-model` and the areas above it, but no longer `app-agents`, which compiles against neither.

- **`app-account` names no container runtime, shield, gate, supervisor or agent**, so that a program for a machine without a
  container runtime can be built on it.
- **The kernel writes no file and starts no process**: it names no picocli and only reads, for the paths, held by a source scan and by an allowlist of the packages and classes its bytecode may
  use. A class that reaches an adapter through a library (the transport and filter directories run each adapter's
  describe) stays out of it; the kernel hands out the adapters' directories as paths, and the caller builds the
  finder.
- **The context stays in `app-base`**: every area receives it, and it reads the console through `app-account`; the task
  runner is built from a context (`TaskRunner.of`), so the context names no task state.
- **The task state sits between `app-base` and `app-model`**: it needs the context, and the model's records of tasks
  need it. `TaskInventory` stays in `app-model`, since it both uses the task state and is used by the model's other
  classes.
- **A class of a shared module that fewer than two areas use lives in the one area that uses it**, or in `app` when
  none does, held by a source scan with a frozen list that only shrinks. A class that calls a sealed member of its
  package (`SealedSeamsTest`) stays with it and is on that list: moving it would widen the seal.

## The build tooling lives in its own repository; the acceptance kit stays

`porelo-machines`, the release tool and the package check's `porelo-json` stay in `porelo-buildtools` on their own
version line, and `porelo` takes them from Central at `porelo.buildtools.version`. The package check itself lives in
`dist/package-check`. A change that needs both repositories is two pushes in order, the tooling first.

The FFM and CPU checks live in `build/ffm-check` and `build/cpu-check`, built, tested and published with Porelo at
`porelo.version`: they guard its native images, and changing either must not wait for a build-tools release.
ffm-check uses porelo-wire's JSON; the package check keeps porelo-json. The acceptance kit stays in `porelo`,
because its steps change with the product: moved out, most product features would need a kit release first.

## Which machine types a leg rents

A leg's snapshot is taken at the smallest disk on offer (40 GB), so every type in `Spec.DEFAULT_TYPES` can boot it
and the availability fallback can fire: types sell out within minutes of each other, and a list of one would stop
every leg on a single shortage. A full leg peaks at about 10% of that disk. The list is `cpx42`, `cx43`, `cpx32`,
`cx33`: `cpx42` first because the CI runner blocks while the rented machine builds, so a slower machine costs CI
minutes, the scarce resource. `cx23` boots the image and passes, and is left out because two cores stretch a leg to
about 25 minutes. **The exposure:** nothing enforces the small build; a `--type` written into a snapshot build, or
into one of the workflows that rent a machine, for speed would read in review as a performance fix and silently
shrink the fallback to one type. **What would change the answer:** a guard on those call sites, or a measurement of
`cx43`'s build time (same cores as `cpx42` at about a quarter of the price), which would make it a candidate for
first place as a change about money.

## A stop of every task keeps its tokens

`porelo task stop --all` (and `porelo panic`) stops every task as `task stop` stops one, and so keeps each task's tokens in
the vault: a stopped task is brought back with its work, and a resume needs them. Ending what a token grants is a step
of its own - `porelo vault lock`, and `porelo vault remove` of an entry, which revokes at the service where it can. Folding
revocation into the stop would make the one command reached for in doubt destroy what a calm look afterwards would
keep. `porelo panic` also sets the emergency hold below; `task stop --all` stops only.

## An emergency stop holds unattended starts until it is lifted

`porelo panic` sets a hold of the account's unattended starts before it lists the tasks, and keeps it until the person
runs `porelo lift emergency` or lifts it in the window: a program that keeps starting tasks would otherwise start the
next one as soon as everything was stopped. Every start that runs an agent with nobody attached is held, whoever makes
it; an attended start goes on, since the person is there. The hold is checked again right before a container is made,
under the lock the stop sets the hold under, so a start in flight makes nothing. A host's own hold (kind `host`) is
lifted only by the host, and each kind is lifted alone.

## A host holds a person's starts before it stops anything, and not against the person

A lock brings the person's manager up once more to stop their tasks through `porelo task stop --all`, and a down keeps
the persons for the next `up`. A program the person set to start tasks unattended would start one as soon as the
manager came up. So the host writes its hold of the person's unattended starts (kind `host`, reason `lock` or `down`)
as the person, and reads it back, as the first step of a lock, before anything is stopped, and before every start of
the person's manager: a lock's, a purge's, an admission's, a renewal's and `person restore-runtime`'s. Where it cannot
be written the manager is not started: a lock removes key, groups and sessions and expires the account all the same
and stays pending, and a purge or an admission is refused and tried again. An admission takes `lock` and keeps `down`
in one write before the record says admitted. The host's one starts lock serializes every change of a hold, so a down
and a lock or an admission never miss each other.

**Accepted:** the hold lies in the person's own state, written as the person, because a hold a root process wrote
into a person's home would be a write by root along paths the person controls. The person's own processes could
rewrite it. It stops honest starts, which is the harm in question, and is no guard against the account itself; the
lock sets it again and reads it back after `task stop --all`, right before the manager's last stop. No person lifts it
with `porelo lift`. **What would change the answer:** a start path that runs with privileges the person does not
have, which would let a root-owned hold be read where the person cannot change it.

## Porelo offers what it would tell a person to type

Where something is missing and a refusal would name the command that makes it good, Porelo asks at a terminal and does
it, through one helper (`Offer`), alike everywhere:

1. **The remedy is the command's own code,** run as that command or called as its function - never a copy of it.
2. **The precondition is checked again afterwards,** never taken on trust; a remedy that did not help ends in the
   refusal it replaced.
3. **A destructive step** - discarding work, deleting, leaving an account at a service, changing a person's own file -
   names what it touches first, defaults to no, and is never taken by `--yes`.
4. **Without a terminal, or with `--no-input`,** nothing is asked and the refusal is word for word as before; a script,
   the daemon and the helpers see no change.
5. **Several gaps at once** are asked one after another, and the command goes on once at the end.

What stays a message: where nobody can answer, a review or trust decision that must not be made in passing, and a plain
report.

## A credential is entered only in a terminal

No method of the daemon's contract takes a provider credential or the vault passphrase: a credential reaches the vault
by `vault put`, `vault login` or an import on the node - typed or pasted into a terminal at the node without echo, or
piped on standard input (`vault put`, `vault unlock --passphrase-stdin`). Only a device's 32-byte keyslot share
(`EnrollDevice`, `UnlockWithShare`) crosses the daemon's socket, because that share is generated and kept by the
client's keystore to wrap the master key and is never a credential a task or a provider sees. A contract that never
carries a credential is a property anyone can check by reading the interface description; a method that carried one
would make it a property every later log line, error and streamed reply has to keep. A forced-command ssh account
cannot open such a terminal and is not served: on such a machine an administrator stores the credential through another
account.

## A credential with no expiry is stored and named

A credential that carries no end is accepted, never refused: some providers hand out nothing else. The store says it has
no expiry and the list of credentials shows it with no `Expires` line, because a long-lived key is the one secret whose
leak does not decay, and the person who could replace it with a shorter-lived one should see that every time they look.

## A subscription sign-in is never copied

`vault import`, the daemon's `ImportCredential` and the carry to a host take an API key alone. A sign-in that ends is
refused, whether an agent's own program holds it or the vault does for a carry, and the refusal names the way to sign
in for Porelo. **Why:** a copy without its refresh token ends within hours, while nobody is there; a copy with it
would spend the token the agent's own program renews with, and one of the two would lose its session. A sign-in made
for Porelo is renewed on the host. **The exposure:** a provider may end the program's own sign-in when a second one is
made, which `vault login` says before it runs. A token a person pastes with `vault put` is kept as before: it is
copied from no program. **What would change the answer:** a provider that hands out a second renewable sign-in from a
first one without a person.

## A developer's build labels itself

On an SELinux machine only binaries labelled `porelo_exec_t` may bind Porelo's sockets. A binary from a build tree is
labelled by the build itself, with `chcon`, after each build, where SELinux is enabled and the policy loaded. A file
context for a build path would name in the shipped policy a path only one person has. **Not yet built:** the SELinux
policy still allows `unconfined_t` to bind Porelo's sockets without a `porelo_exec_t` type, and the build does not yet
run `chcon`.

## An MCP server reaches a task only over HTTP, through the gateway on the host

1. The gateway can attach a server's key, read its tool lists and calls and journal them only where the traffic crosses
   the host; a server over stdio has no such crossing.
2. A server over stdio is never started on the host, where it would run outside the task's firewall, limits and
   namespace with the person's rights. Where a project has one at all, it runs inside the task's container as the
   agent's own, and is named as not covered.
3. When a server's tool list changes, only the new or changed tools are held until a person accepts them; the unchanged
   ones stay usable. Holding the whole server would stop a task over a change it may never use and teach people to
   accept without reading.

The gateway reads a server the project file names under `mcp_servers`, whose destination says `kind: mcp`:

4. One class of the gateway knows the protocol, and every message passes one hook that can refuse, replace or drop it.
   A second reader could take a message for another one than the first.
5. What the gateway cannot read does not go on, in either direction. A request that names a member twice, leads past the
   declared address or carries a session of another task is refused before the key is attached.
6. `mcp_servers` is a key of its own beside `credentials`, since a server may take no key and the agent is told of it.
   A server entered under `credentials` as a plain destination is not read, which Porelo cannot detect.
7. The agent gets the list of servers through its adapter's container setup, not through a file Porelo writes: only the
   adapter knows which file its agent reads.
8. The journal holds names and sizes, never an argument or a result, which may hold anything the task works on.
9. What a task may use of a server is judged by the gateway: the server knows the project's key alone and cannot tell
   its tasks apart. It goes by the rule of Porelo's own services: what the start recorded, narrowed by what the project
   file releases now. A file that cannot be read refuses, and never leaves the record alone to decide.
10. The methods a task may use are a closed list, and a server without a release grants nothing. A method a later
    revision adds is refused until somebody decides how it is judged.
11. A server is released by names and patterns alone, never by `access`: its own word on what only reads is the word of
    the party the grant is a guard against.
12. The ids of long calls are kept per task, and `tasks/list` is refused, since one key serves every task of the project.

**Not yet built:** holding new or changed tools for approval. They are named in the journal and by
`porelo task status`.

## A build's containers run beside the task, and Porelo makes each

A build that starts a database for its tests, with Testcontainers or the docker-maven-plugin, asks a small server of
Porelo's own on the host. It speaks the part of Docker's interface these tools use, compares each request with the
images the project names, and has podman make the container beside the task. What such a container may do is in
[security](security.md#the-containers-a-build-starts).

**Why this way:**

- **Nothing is nested.** A container started inside a task opens user namespaces and more of the kernel to the agent.
  Here the task gets neither, and the container beside it reaches less than the task does: no address outside and no
  folder of the person. So it holds in every security class, `guarded` and `offline` included.
- **The rights common images need, and no other.** Inside its own user namespace a container's root holds six
  capabilities, three more than the containers of a build began with, since `postgres:18`, `redis:8`, `nginx` and an
  ssh server do not work without them. Ports below 1024 are opened by a setting of the container's own network instead
  of a seventh. [What each one opens](security.md#the-rights-of-a-container) was measured under both runtimes.
- **podman's socket would be the account.** Whoever reaches it can mount any folder of the person and start a
  privileged container, so no task gets it.
- **No request is passed on.** A filter before podman lets through each field it does not know. The server reads a
  request into a record of its own and refuses by name what it does not know; only that record reaches podman.
- **Ownership is a record, never a label or a name.** The server acts on a container only when its full id stands in
  the task's records, so the person's own and another task's are neither listed, read nor stopped.
- **The images are settled at the task's start**, on the host, each resolved once to its id. A build fetches nothing,
  so an offline task has them too, and a change to the workspace's project file opens nothing in a running task.

**Not chosen:** an engine in the task, a podman socket mounted into it, and a filter that passes requests on to podman.

**Accepted exposure:** the images are the project's choice, and Porelo does not judge what is in them. Any program in the
task, the agent included, can start a container of any of them, with a command and variables of its own.

**Why it stays:** the server cannot tell a build from the agent that runs it. Such a container has no network but
one between the containers of its own task, and no folder of the person, and takes from the task's own limits.

**What would change the answer:** a container that needs a network to the outside, a folder of the host or a further
privilege. Each would be a decision of its own.

## A devcontainer file's features are not fetched

A feature is a script from a registry, run as root during the image build and chosen by whoever edits the repository's
devcontainer file. Porelo takes the file's image, or builds its Dockerfile from the reviewed default branch, and names
each feature as not installed, so nothing runs at build time that the project file does not name.

## A repository's image comes from porelo.yml, taken whole, and its build keeps the host's network

*Superseded on 2026-11-06 for what wins: the operator decided in porelo-project's "A repository of its own stays in
Default and says what it needs" that a repository's `porelo.yml` and the local override add to the project's image key
by key - a value they set wins, their `run` lines follow the project's, their `env` joins it. In `default` the files
now hold more than `image`: the project file's form, less `project.name`, `repositories` and `mcp`, and
what they set is allowed once per machine before a start runs under it, as
[the project file](project-file.md#a-repositorys-own-settings-in-default) says; the refusal by name below no longer
holds there. For a followed project's repository file the rest of this entry still holds: `image` only.*

A repository declares the toolchain its tasks need in `porelo.yml` at its root, instead of a devcontainer file whose
tools sit behind `features` Porelo does not run. The file may hold `image` only (`from`, `run` or `run_file`, and
`env`), and every other key - `egress`, `limits`, `build.package_sources`, the security class - and any variable Porelo
sets (`PATH`, `HOME`, `LANG`, `PORELO_*`) is refused by name, so a repository cannot widen what its own tasks may do.
What wins is the first source along a fixed order (the local `.porelo.yml`, `porelo.yml` on the mirror's default
branch, and the project's `image`; in `default`, the checkout's `.porelo.yml` and `porelo.yml`, then the default image),
taken whole - `from`, the `run` lines and `env` - so no image mixes lines of two sources; a repository's file names its
own `from`, and the source is named at the start. Every task image sets `LANG=C.UTF-8` so tools and the JVM read non-ASCII file names
without each repository repeating it.
**The exposure:** a repository's `run` lines run as root of the build's user namespace while the image is built, outside the task's firewall, with the
network an image build has, and is written by the repository's authors rather than only the project's signer. **Why it
stays:** `porelo.yml` is read only from the mirror's reviewed default branch (never `porelo/*`), the start fetches
before letting the mirror's file decide and refuses when the mirror names no existing default branch (while each gate
refresh updates the mirror's `HEAD` from the upstream's), the review ranks `porelo.yml` and `.porelo.yml` as dangerous,
and each key's source is printed at the start. **What would change the answer:** building the image within the
project's egress and trusted package sources.

## A project counts only when it is named

A start in a checkout with no `-p` is one in `default`, always. A project whose repository has the checkout's `origin` as
its address does not take the start, and neither does a `project.yml` the checkout holds: such a file is not read and
not asked about. With `-p` the start is one in that project, also when it is typed in a checkout: its history comes from
the project's repository, its settings hold, and its approved work goes to the central forge.

Where work goes follows from what the person typed, so one checkout never sends its work to two places. A search by
`origin` made it depend on what other people had written in a project's file, and a person who started in their own
checkout found the approved work at a forge.

The first start asks the installed ecosystem adapters about a checkout with no `porelo.yml` and shows what they found
and each host it would open. A yes writes that file, adds the checkout to `default` and allows what the file asks; it is
a yes to the text shown, with no comparison to what an adapter says. `--yes`, `--no-input`, `--dry-run` and no terminal
write and open nothing. A host only the checkout names, in no curated set, is marked and the question defaults to no.

A person's own `git remote` setting (`insteadOf`, a differing push URL) is trusted, as `.git/config` is not committed.

## A project's own file is judged by its newest change alone

A project's `project.yml` lies in its own repository, beside files developers change on their own. Porelo judges only the
newest commit on the first-parent line that changed that file: it must be signed by a key with an `admin` row. Another
file on top changes nothing. An unsigned change reads as refused until an admin signs the file anew, and that admin then
signs the whole file. Signing anew is an empty commit with the trailer `Porelo-Signs-Anew: project.yml`, which counts as the
file's newest change, so the file stays byte for byte; a trailer anyone can write only says which signature to judge, and one
whose signer is no admin is refused like that person's change. So does a file whose signer is no admin now: a removed, locked or demoted admin's signature counts for
nothing from that moment, since the signer writes a commit's date, and every new start of the project stops until another admin runs
`porelo project sign`, which shows them what changed since the last signed version and signs only the revision they name. A machine keeps the date of the newest change it accepted, and refuses an older one, since anyone
with write access could otherwise bring back an older signed file, with no force push. A machine new to the project has
no such date. This is simpler than judging every commit that ever changed the file, and it is the operator's choice.
The date is kept per repository under one form of its address, whatever spelling it is read by: https, http or ssh, or
the scp form, no user, a default port taken as none, host (A to Z alone) and path in lower case, a trailing `/` or
`.git` dropped; another port stays, so two servers of one host never share it. Its check and its write are one step
under a lock, so two reads at once cannot both accept a file older than one of them accepted. A date an older Porelo
kept under a host spelled in another case than the organization's is not found from the ssh address, nor one kept
through `ssh://host:port/...` by a later https read of the same project.
A file `project.yml` names, such as `image.run_file`, may change with no admin's signature. Nothing checks it.

**The exposure:** a developer's unsigned commit can change a run file, and it runs while the image is built, with the
account's network, outside the project's `egress`, on the machine of whoever next starts a task. Podman runs rootless, so
root in a `RUN` is root in the build's user namespace, not the machine's. A `RUN` is given none of the account's files or
environment, only what the Containerfile copies in. What it can do is fetch and send over the network, and leave what it
fetched in the image, which the running task then holds behind its firewall. **Why it stays:**
a person who can write to the repository is one the project gave that access, and signing every file a project file
names has no end. The operator took this on 2026-11-02, told of the exposure. **Not to be changed:** building the image
within the project's egress was weighed and rejected on 2026-11-08. What a person
builds into their image is their own risk, which Porelo neither can nor wants to take from them, and a person may bring
their own base image at any time, which Porelo does not see anyway.

## Several attempts share one credential

The attempts of one start may share one credential and so its rate limit. Porelo does not split or queue them; a
reached limit is said per attempt, naming the credential, so a stalled attempt is not read as a weaker one. Five
attempts per start is the default ceiling. N attempts use up a subscription's limit about N times as fast; the person
chose N.

## A task reads only its own project's work

A task reads another task's work only at a place of its own project: a pull request of one of the project's
repositories, or the landed work of a task it names. Reading another project's work would carry code across the line
Porelo keeps between projects everywhere else. Whether a start reads its own work or another task's is decided by
Porelo from the place, never from a word the start names: a task has no role, only its parts, `rights`,
`readLanded` and `projectServices`, held to Porelo's own start rules.

## A task at a pull request in `default` may change its code

A task at another's work holds no right that leads out, since the code it reads may steer it. In `default` a start may
still name `push` at a pull request of the checkout's own repository, because that push is no way out:

- **The gate it pushes to is its own.** It serves a repository that holds only what the pull request reaches, so
  nothing else of the checkout can be read through it. It takes the task's own ref alone, and only commits on top of
  the head the task started from.
- **The host hands the work over.** Once a push passed the gate's checks, the host fetches that one commit into the
  checkout's mirror and records it together with the head it started from, both or neither. The task never reaches the
  mirror.
- **What the pull request holds is never taken as checked.** Its commits are left out of what is asked of the task, and
  work above them is not recorded as accepted either, so no other task inherits them as judged.
- **A person decides** what a guarded task's work brings into the checkout, and pushes it to the pull request
  themselves.

An online task is the exception a start has to choose twice, with `--online` and with `push`: its commits stand on the
pull request's branch before anybody saw them, and text in the unchecked code can have steered them. The harm is bounded
to that one branch and to commits on top of it. Nobody else's commit is replaced, no other branch is reached, and no
credential is in the task. A fork's branch, the default branch, and one the forge does not name are refused before
anything is made.

Project services, added credentials, tool grants and an open clearance stay refused there: each of them would lead out.
In a named project `push` at another's work stays refused, since going on in a pull request already makes it the
task's own work there.

## An approve lands as a merge carrying provenance; a fast-forward is a project's choice

The merge the host makes at an approve records the models, agent and provider that made the work, read from the
broker, never from the agent, with the reviewed commit untouched as its second parent. A branch protected for linear
history refuses a merge, so a project may choose a fast-forward; it then gives up the provenance in its history, and
the documentation says so. **Not yet built:** `gate approve` pushes the reviewed commit directly by default (or makes a
signed merge with `--signed`) without recording broker provenance or offering a project fast-forward setting.

## The owner approves alone unless a project asks for a second person

On a node the person who started a task is the one who approves. On a host, a project that names no `review` uses
`optional`: the person's merge of the task's pull request is the approval, with no second account. A repository that
names no review inherits the project's setting.

This permits work to merge without an independent second person's check, so a person working alone can finish it.
A project that needs separation of duties writes `review: "required"`; the host's forge then requires another person's
approval. The task keeps its `porelo-<login>` forge account and its own token.

## A time limit does not cut off a person who is watching

An unattended run ends at its project's limit; a start may shorten that limit, never lengthen it. A person attached to
the task holds the stop back: at the limit they are warned, and the run is stopped once they detach. A person at the
session is the oversight the limit stands in for. **Not yet built:** `project.yml` has no time limit yet, and an
unattended run stops the task when `--minutes` expires without checking whether a person is attached.

## Account-wide settings live in one file

Settings that belong to the account rather than to a project - the period after which unused access is reported and
whether it is locked, how long `task.log` is kept, the largest bundle a client may upload, where the event log is
copied - go into `$XDG_CONFIG_HOME/porelo/config.yml`. A missing file means every default, an unknown key is refused by
name, and one page lists every key with its default.

## Unused access is reported, and locked only on request

A device slot unused for 45 days is named by `doctor`, with the remedy. Locking it is a setting, off by
default: a lock surprises whoever comes back after a long absence, while a report leaves the decision with the person.

## The event log is anchored in the user's journal and outlives a clearing

An account's own file cannot be made tamper-proof against that account, so each line's hash also goes to the user's
systemd journal. Where the settings name a destination, each line is also sent off the machine; nothing leaves without
that setting. The log is the account's history, not a project's, so `porelo clear` of the account keeps it.

## Task records leave only to a collector the person named, and none is lost in silence

The event log's lines about a task's life and its numbers can be sent as OpenTelemetry log records, an ended run also as a
span, and the runs' numbers as metrics. **What holds:** it
is off by default; the person names each collector, its kinds and its projects in the command line, and neither the
window nor a task can. The attributes are a closed list, apart from the one of Porelo's own telemetry, so that telemetry
can never carry a run's records. The sender reads the log and nothing of a task, so no task waits for a collector.

A position moves only after the collector's answer. A line is passed over only when the collector refused its content
and takes others; any other refusal stops at the line and is shown. **Accepted:** a batch whose answer was lost arrives
twice, since leaving it out could lose it; the task, the run and the sequence tell the double, and a span keeps its id. **The
metrics are whole sums, kept with the position in one step**: single amounts would count twice after a lost answer. **What would change
this:** a protocol in which the receiver answers which records it already holds.

## What carries an agent's words is kept for a period

`task.log` holds the agent's own words and so may hold personal and confidential data. It is cut 30 days after it was
written, even while its task lives, and so is a session's recording; the account's settings may change the period.

## A task's spending is capped in tokens, and in money where a price is known

A token ceiling holds for every provider the broker forwards to: the broker reads the count from each answer, and on
a streamed Chat Completions request, whose answer carries none unless asked (`stream_options.include_usage`), it asks
for it, whatever the agent sent, so an agent cannot leave its own use uncounted. A ceiling in money may be set beside
it. It is counted from the cost the provider reports where it does, else at list price from Porelo's price table, which
is data carrying the date its prices were taken: a price changes without a release, and a stale one shows its date
rather than hiding. A model with no price refuses the money ceiling - at the start where that is known, else fail
closed at the first answer it cannot price - and is never counted as $0. Under a subscription the ceiling caps the
list-price value of what was used, not the money paid; there it bounds a looping agent, not a bill. Both ceilings
hold in the task's broker, which the agent cannot bypass. **Not yet built:** the broker does not yet count tokens,
inject `include_usage`, or enforce token or money ceilings.

## An alert either only tells or stops the task; it never freezes it

A paused task holds its session while its tokens' lifetimes run on, so a freeze contains nothing a stop does not and
leaves a half-open state to clean up. Each project chooses whether an alert only tells a person, the default, or also
stops the task and revokes its tokens.

## A false secret finding is acknowledged on the host, never in the repository

The agent writes the repository, so an acknowledgement it could write is one it could use to silence a finding. The
list is kept beside the project on the host, owner-only, each entry with a hash of the matched text so it lapses when
that text changes. The scan covers the tree a task checks out, not its history, and the documentation says so.

## A new dependency with a finding waits for a person

A name that is not in its registry, could not be checked, or is close to a well-known one is the shape a hallucinated
or squatted package takes; a mark in the review is not enough, because an approve can be given without reading it. The
approve asks for each such dependency and, without a terminal, is refused until the dependency is named, bound to the
reviewed commit. Maven Central and npm come first.

## A release waits for the misuse suite, and a found hole is never skipped

The guarantees are attacked as an agent would attack them - escaping the container, carrying data out through DNS,
allowed domains and the broker, bypassing the approval - and a release is made only when every such scenario ran and
passed. A scenario that finds a hole holds the release until the hole is closed; it is never tagged or filtered out to
let a release go.

## The data protection page follows the federal ISDS concept template

An organisation that writes an information security and data protection concept fills the Swiss federal template
chapter by chapter; a page in the same chapters lets it take Porelo's part without rearranging it. Each chapter says
what Porelo provides and what the organisation still regulates.

## Every Porelo repository gets the changelog check from its parent

The rule that a change brings a changelog entry holds for every repository, so the check is bound once in
`porelo-parent`, which every Maven repository of Porelo inherits, and configured where only Porelo reads it. A repository
whose product is not built with Maven runs the same check as a step of its own in its workflow.

## A leg runs only the unit tests that need its machine

A rented machine exists to deploy the product and run the acceptance suite against it. Unit tests run on the build
host, except those whose condition only the target has, such as SELinux; those run on the leg that has it and fail it
when skipped there. A leg is not made a second build host.

## A kernel of its own for a task is measured before it is decided

The second wall is worth something against kernel bugs, but its cost falls on the ruleset, the resolver, the hooks and
the sockets. Adoption is decided on measured answers: whether a kernel of its own works, whether the ruleset still
fails closed, and what it costs. Snapshot and restore of a task, its running agent with it, is a goal such a runtime
may make reachable.

## A task in a virtual machine of its own with libkrun is measured

libkrun runs a container as a small virtual machine: the same image and folders, but a kernel of its own. This is what a
Porelo task keeps and loses under it. Every value is **measured** unless it says *inferred*.

**Where:** Fedora 44 (kernel 7.3.11, SELinux enforcing), podman 5.8.11 without root, crun and crun-krun 1.32-1 from its
testing channel, libkrun 1.19.8, libkrunfw 5.6.2, passt 20261204. That machine was a virtual machine itself ("nested"
below), so its times under libkrun are an upper bound. The times of files and builds were measured again with the same
versions on a machine that is not virtual, inside a container on Ubuntu's kernel 7.0. The rules were a real task's,
loaded by Porelo's own hooks for a container made by hand; `socat` stood in for the task's forwarder.

**Running commands.** The virtual machine starts, with kernel 6.12.109 of its own. `podman exec` is refused in every
form Porelo uses ("the handler does not support exec"): with a terminal, with standard input, with `--env`, as a named
user, several at once. `--detach` answers 0 and an id, and nothing runs. `podman top` shows one row, the virtual
machine's process, whose words are the first command's; so it cannot tell whether an agent runs.

**Network.**

| | crun | libkrun with passt | libkrun's own way (Transparent Socket Impersonation, TSI) |
|---|---|---|---|
| a blocked address, another resolver over UDP and TCP, UDP 443, IPv6, another port of this host | blocked | blocked | blocked |
| a lookup through the forwarder over UDP | works | works | **no answer** |
| an allowed name over ports 80 and 443 | works | works | fails, for want of the name |
| a refused name | refused | refused | no answer to the lookup |
| a refused name asked at the forwarder's address | refused | refused | refused |
| the git gate | answers | answers | answers |
| the agent's user binds port 53, 80 or 443 | refused | refused | refused |

- Without rules, an outside address over TCP and another resolver over UDP were reachable under all three, with passt
  once its route was set. IPv6 was unreachable without rules as well; UDP 443 and the other port were not tried without.
- The packaged passt gives the guest an address with prefix 0 and no default route. The guest's root has to replace the
  one and add the other; before that nothing leaves the guest, so TSI is off in this mode (*inferred*). passt itself
  listens on tens of thousands of ports inside the task's network namespace.
- The resolver, the proxy and the gate answered. A connection from the task showed as the person's own account, as they
  require, under crun and TSI; with passt that is *inferred*.
- Not measured: the credential broker, and what the IPv6 rule counted.

**Rights in the guest.** Its root has every capability, no seccomp filter and no `no-new-privileges`, and it can mount.
A program with the setuid bit or a file capability gives the agent root of the guest. `setpriv --no-new-privs` where
Porelo drops to the agent closes both. An empty capability bounding set alone does not close the setuid bit; it can be
set in the guest and is refused under crun. Of the devices tried, the agent can open `/dev/kmsg` alone, which gave it no
text. It can neither signal nor read the first command. The process on this host runs as `container_kvm_t`, under crun
as `container_t`.

**Limits.**

| Limit | Under libkrun | What holds in its place |
|---|---|---|
| CPU (`--cpus`) | holds, though the guest sees more processors than that | `krun.cpus` set to the same number, for speed |
| memory of the whole task | holds, and ends the whole task (137) where crun ends one program | |
| memory of one program | ends the whole task, as above | `memory.max` of a control group the guest's root makes: it ends that program, and the task goes on |
| number of processes (`--pids-limit`) | does not hold: 700 started at a limit of 512 | `ulimit -u` set before the drop, or `pids.max` of such a group; the agent can neither raise nor leave them |

**Files.** Reading, writing, owners, the `:Z` label and read-only folders behave as under crun. `podman diff` and
`podman cp` in and out of a running and a stopped task work. A stop does not reach the first process: it ends by SIGKILL
after its grace. After a start again the work is there.

**What it costs**, in seconds, each the range of three runs on the machine that is not virtual, with `--cpus 4` and 4
GiB:

| | crun, folder | libkrun, folder | crun, tmpfs | libkrun, tmpfs |
|---|---|---|---|---|
| checkout of 6,000 files | 0.21 | 3.9 to 4.0 | 0.17 | 0.18 to 0.19 |
| `git status` over them | 0.004 to 0.005 | 0.033 to 0.044 | 0.004 to 0.005 | 0.017 |
| Maven build of a library after one changed file | 3.1 to 3.7 | 7.3 to 7.9 | 3.2 to 3.4 | 7.1 to 7.5 |

The checkout loses its time to the folder shared with the guest. On a tmpfs the build loses most of its time to the
guest's number of processors: `--cpus` does not reach the guest, which gets as many as the process may use, at most 16.
The annotation `krun.cpus` sets it; crun's documentation does not name it, its source does. With 4 processors in place
of 16 the build on a tmpfs took 4.4 to 4.6 s instead of 7.7 to 7.9 s. In the folder it took 7.6 to 9.8 s with 4 and 9.6
to 10.5 s with 16; the machine was busier than for the table, and crun was not run beside it. Nested, the checkout took
15 to 31 s and the build about 9 s. A start took 1.3 to 1.4 s against 0.1 s, nested, and in one reading a task at rest
held about 72 MiB against 1 MiB.

**Two channels can stand in for exec.**

| | `podman attach` over plain pipes | a connection out of the task to this host |
|---|---|---|
| a keystroke and its echo, median | 0.4 to 0.6 ms (exec under crun 0.2 ms) | 0.5 ms over TSI |
| 100 MiB beside keystrokes | passed in 5 of 5 runs, and 1 MiB with every byte value came back unchanged | hung in 2 of 2 runs over TSI; not measured over passt |
| who can reach it | not the agent | the agent as well, so it needs a secret |
| after its end on this host is lost | no answer until the task is stopped and started | *inferred:* a new connection |

`--log-driver none` keeps no log of an attach. With a terminal on the container a later attach works after small
exchanges, but under libkrun 4 of 5 runs with bulk data hung, and a further attach then got nothing, so that form is not
used.

**Without usable KVM** no start under libkrun succeeds. Without the device the message is "`/dev/kvm` unavailable" and
the code 1, though `podman start` itself answers 0; a processor whose virtualization is switched off gives the same;
with a device the account may not open, libkrun panics with code 139. The first and the last of Porelo's hooks ran, and
the ended container and the task's record folder were left. A hook that fails under libkrun was not tried.

**What follows:** it is to be built, for Fedora with crun 1.32, on passt, with a channel of Porelo's own over `podman
attach` with plain pipes in place of exec, `krun.cpus` set to the task's limit, and `no-new-privileges` and both limits
set in the guest. When the process on this host that holds the attach is lost, the agent goes on as long as the first
program does not end with its input, but nothing reaches the task any more until a stop, which ends the agent, and a
start. No Ubuntu release packages libkrun.

**What would change the answer:** an exec of libkrun's own, which would make the channel needless, or projects whose
builds cannot bear twice the time.

## A storage class Porelo cannot prove is shown as user-scoped

What protected an unlock is shown as worth more only when Porelo can prove it, by a slot the node enrolled itself or by
evidence such as a TPM2 attestation the node checks. A claim a client merely sends is recorded, but the command line
and the interface show it exactly like a user-scoped slot: a label that reads stronger than it is does more harm than
an honest weaker one. **Not yet built:** `EnrollDevice` and `vault devices` still record and display the storage class
a client claims without proof instead of showing unproven claims as user-scoped.

## An organization is judged path by path, and a first card by the forge's public key list

Many people can write to an organization's repository, so a commit's signer alone proves nothing. Every read judges each
commit on the first-parent line path by path: a card is changed by its own key, and a change of key by its
predecessor too; `owners.yml` by an owner it names; a host's card and access file by a host admin `owners.yml` names
for that host; any other path is never read. A first card is trusted only when the central forge lists its key for
that login on the public `<forge>/<login>.keys` page. The page is read, not the forge's API, because Forgejo's API
asks for a token even for another person's public keys; until the forge has been asked, the card is `first-seen`.
A change commits with plain Git, signed through the person's agent, never through a forge's contents API: the
signed commit is the proof, and it is made where the key is.

## A new key goes straight into KeePassXC, and a running KeePassXC is locked to serve it

`--keepassxc` makes a person's new key in memory and hands it to `keepassxc-cli` over a pipe, so no key file is
written anywhere; a key held only by the agent is not enough, since it is lost at restart. The shell Porelo starts for
it reads the master password on the person's terminal with its echo off and gives it to each `keepassxc-cli` on a pipe;
the Porelo process never holds it. On Windows, which has no such shell, the Porelo process reads it from the console
and holds it for the seconds of its calls. It overwrites its own copies, but Java's memory is not promised to hold no
other one. The key goes there over a named pipe only this account may open, and is made only once the `keepassxc-cli`
Porelo started has opened it. KeePassXC is taken from one place on each system and not searched in `PATH`, since it
gets the master password. KeePassXC 2.7.10 does not serve an entry added while
its database is open, not even after its D-Bus `openDatabase` of that database; it serves it once the database is
locked and unlocked again, or when KeePassXC starts anew. So when the agent has not served the key after 3 seconds,
Porelo runs `keepassxc --lock`, asks KeePassXC to show the database, and the person unlocks it in KeePassXC's own
window. **The exposure:** `keepassxc --lock` locks every database the running KeePassXC has open, not only this one;
the others stay locked until the person unlocks them. **Why it stays:** unlocking through D-Bus
`openDatabase(file, password, keyfile)` would serve the key with no step by the person, but it needs the master
password in the Porelo process, which on Linux never holds it, and neither macOS nor Windows has D-Bus. **What would change the answer:** a KeePassXC that serves an
entry added to an open database.

## An organization's trust record is checked, not hardened against whoever writes the state directory

A read keeps the state a walk of the organization ended with as a trust record, `trust-record.json` in the person's
`$XDG_STATE_HOME/porelo/organization/`, owner-only, and the next read walks only the commits after it. The record holds
the repository's address, the commit reached, when it was checked if the walk reached the tip, the owners,
organization admins, people, projects and hosts as accepted, with the text of each person's and host's card, the
earlier keys of a person and those handed on, the blob last accepted at each person's card's path, the revoked keys,
what was refused and why, and what a walk that stopped early waits for.

**What a read checks of it is its form**: that it is an owner-only regular file, is well-formed and names this
repository's address, that its commit, blobs, fingerprints, logins, names, roles and dates have their shape, that a
person's card is for the login and key it stands under and a host's card for the host, and that a waiting walk waits
with words Porelo knows. A backup key of a host's admin, an earlier key, a card's path and a refusal are only read as
text. It verifies no card's signature again, compares nothing with the blobs or the history, and
judges no earlier change again. A record that fails a check is discarded, said so in one warning naming why, and the
organization is walked again from its founding commit; the fresh state replaces it. It is walked again as well when the
record passed over the list of organization admins, when the identity source now says otherwise of a card it could
not settle, when a revision before its commit is asked for, or, on a host, when it does not end at the commit the host
took last. Only the record of the organization a person replaces with `porelo setup --organization ADDRESS --replace`
goes without a warning, once the new address is written to the settings; a replacement that fails before that leaves it.
A tip that does not continue the record's commit refuses the read, since then the history, not the record, is what is
wrong.

The record does not keep who signed the commits that handed a key on. A read checks such a signature, with one git
program, only when it asks whether that key is vouched for; no other change before the record's commit costs a read a
program of its own.

**The exposure:** a hand-edited record of the right form passes, whatever it says of owners, cards or members. An answer
given without a fetch rests on this file alone, so no security check may rest on one. **Why it stays:** who can write
the state directory can change the person's Porelo configuration and binaries too, so a record hardened against them
protects nothing they could not take another way; the check is there against a damaged or foreign record. **What would
change the answer:** a record that crosses a boundary the state directory does not, such as one shared between machines
or people, which would then have to be signed or proven against the history in full.

## A backup key replaces only the card of the person who filed it

*2026-11-02.* Filed under an owner's place in `owners.yml` or a host admin's in `host.yml`, a backup key replaces the key of the login it stands under and nothing else, and the old key is revoked from that commit on, as by an owner's replacement.

A host admin's backup key signs the commit holding the new card, the card signed by the new key alone. An owner's backup key signs no card: it puts the new key in `owners.yml`, and the new key then signs the card, in a second commit of the same push.

A host's admins may change `host.yml`, so a new backup entry must be signed by the key of the login it names. Otherwise one admin could name a key of their own as another's backup, and take that person's card.

## An owner handing on a key changes the owners first

*2026-11-02.* `owners.yml` holds an owner's key itself, so a card handed on alone would leave the old key signing as an owner and the new one unable to. One push holds two commits: the old key signs `owners.yml` with the new key in its place, then the new key signs the card. No rule lets a non-owner's key change `owners.yml`, and a reader judges each commit as any other. A push is taken whole or not at all, so a refused one leaves neither.

## An owner does not move a host's pin

*Superseded for the organization admin by [what follows it](#a-hosts-pin-follows-the-organization-admins-and-root-stays-with-its-machine-admins); it still holds for an owner not listed.*

*2026-11-02, the operator's.* A host's pin follows its admins only along what the pin itself vouches for: a chain the old key signed, or a commit signed for the pin, a backup key that key filed among them. An owner's replacement of an admin's card is neither, so it leaves the host at `refused-state`, naming the commit, until its admin renews the pin on the machine as root.

The other way, an owner may move a pin, is simpler for a person who lost their only key with no backup, but it gives every owner's key the whole fleet. A host cannot tell a stolen owner's key from an honest replacement by its look, and the pin exists to stop exactly that. So losing the only admin's key with no backup means going to the machine.

Only a card the forge vouched for reaches a host, as a key or in the pin. While the forge cannot say, anyone with write access could file a member's first card; the role stays answered, the key does not.

## An organization has four roles, each answering for the one below

*2026-11-03, the operator's.* An owner answers for owners and organization admins. An organization admin answers for cards, a project's card, machines, and the admins of projects and machines. A machine admin answers for the machine's card, what it carries, and taking Porelo off it, which also removes its entry. A project admin answers for developers, repositories and their address, and `project.yml`.

The roles do not stack. An owner does an organization admin's work only when listed, and may list themselves; a machine admin or project admin names no further admin of that level. The owner is rare on purpose: day-to-day work runs under admins, so the key that reaches the most is used the least. **What would change the answer:** an organization too small to keep them apart, which today lists one person in each.

## The roles start with their list

*2026-11-03, the operator's.* A reader walks an organization's history from its first commit, on a new machine too. A rule changed for every commit would refuse what owners and admins signed rightly before it, and everything resting on that. So `organization-admins.yml` is where the roles start: until a commit files it, owners do an organization admin's work and the rules from before hold; once it stands, only the file counts, and it cannot be removed. `org create` lists the founder.

A machine on an older build does not read the file and goes on with the rules from before, so it refuses every change an organization admin signs, as no key it knows of, until it is updated; the rest it goes on reading. A record kept by such a machine is read afresh once updated. **What would change the answer:** no organization left from before the list.

## A host's pin follows the organization admins, and root stays with its machine admins

*2026-11-03, the operator's.* A machine admin's change or replacement by an organization admin takes effect on a running server at its next follow, with no step of the former admin, who may be gone. A commit signed by a listed organization admin counts as signed for the pin, and the pin then holds that role's keys and the machine's admins. A commit that lists its own signer gains nothing by it in that commit.

Root stays with the machine's listed admins. An organization admin who needs root lists themselves as that machine's admin: a visible signed change, one server at a time.

**The cost, accepted.** One stolen key of this role reaches every server's pin and can make itself root there, visibly. One owner's key reaches as far, by one commit listing a key of its choice. An owner's key not listed reaches no pin by itself. A server whose follow fails keeps its old list for as long as that lasts. **What would change the answer:** the role's key held on hardware, or a change of the list needing two signatures, neither built.

## Withdrawing a card revokes its key

*2026-11-02.* A card removed by its own key or by an owner revokes that key from the commit on: it signs nothing more, and the card cannot be filed again with it, so coming back takes a new key. Past commits stay accepted. The only owner's card cannot be withdrawn: nothing could be accepted afterwards and nobody could put it right.

## A founder's key that left the forge refuses the organization on a new machine

The first `owners.yml` is proven by the identity source alone: it must list the founder's key. **The exposure:** when that key
leaves the forge with no card handed on, a new machine can prove no owner, and with no owner nothing else. It answers
`refused-state`, naming the key; it does not answer an empty organization. A machine that read it while the key was listed goes
on from its record. A forged first file answers the same until the real founder files theirs, which still founds it.
**Why it stays (the operator, 2026-11-02):** anything else would let somebody other than the forge's listed key found an
organization. Recovery is the key back on the forge for the walk, or a new organization, and `org create`'s words say to keep a
second owner or a backup key. **What would change the answer:** a root of trust that does not rest on the forge.

## Every organization store passes one set of checks

What keeps an organization is an adapter's own, so what it must guarantee is written as checks over the API, which need
neither `git` nor a class of an adapter. Each check has been seen to fail against a stand-in that breaks what it guards.

- **A change counts only signed by the one allowed to make it, wherever it lies in the history.** An unsigned change, or
  one signed by a key the place's rule does not allow, gives no role and no owner's place, under a later honest change as
  well, and the read names the refused revision and nothing before it. An admin has no right in another project and a
  locked admin none in their own; an owner names admins, adds nobody else and touches no lock.
- **A person's card stands against everybody else.** A card overwritten, removed or replaced by somebody who may not, or
  filed for its person by another key, holds nothing; nor does one the identity source denies, and a card squatted in
  another's name gives way to the person's own.
- **A revoked key signs nothing, wherever else it is held and after a read as well**, an owner's though the list of owners
  still names it, and an older card played back gives it nothing. The revocation lies in the history, so this holds from a
  machine's first read on.
- **A state that does not continue what this machine trusted is refused each time it is served**: an older one, a fork,
  or one without a revocation. A machine that has trusted nothing yet has nothing to compare, so a state rolled back
  before its first read is not noticed.
- **A change through the API is made by the one allowed, once, or not at all.** A person acts with the key on their own
  card, within the role they hold; a base the store moved past, a card of another login or key and the last owner or
  admin are refused, and a refusal leaves nothing a reader sees. An id asked again answers the change it made, is another
  person's id no answer, and is refused when it named another change. What a change says it made, a fresh reader accepts,
  and a change that would alter nothing is refused rather than answered as made.
- **What a replaced key did goes for a new reader, and what a handed-on key did stays.** An owner's replacement links
  nothing to the old key and the source no longer lists it, so members that admin added are gone for a new reader until an
  owner adds the admin again and the new key adds the rest; a reader that trusted the state before keeps them until
  then. A card the old key signed links the two, and nothing is lost. A new key's card
  with no word from the old one stands only where the source lists the new key alone, so no card stands for a new reader
  and the source decides, as for a first card; otherwise it is refused.
- **A host's offline check answers only for its pinned key.** It answers the host's admins, projects, persons and card
  under that key. It refuses a copy under another person's pin, one holding a change nobody allowed, also under a later
  change or with a stranger's key named beside the pin, an owner's change of the host's files, and one that does not continue
  the state the host applied last. The pin follows a new admin only through a commit it signed itself.
  A first-seen person's key reaches no host while the identity source cannot say: no row in `admins`, `persons` or
  `signing_keys`, and the role stays in `members`.

`organization/git-tree` runs the reading and the offline checks on real commits.

## A project's lock does not bind an organization owner

A locked member of a project is listed but may do nothing until one of the project's admins unlocks them, and a commit of
an owner to `members.yml` that changes a lock is refused. **The exposure:** an owner may add and remove a project's admins,
so an owner can remove a locked admin and add them back unlocked, or add themselves as an admin and sign the unlock in that
role. **Why it stays:** an owner must be able to name admins, so that a project whose admins all lost their keys can be
recovered, and a remembered lock would stop only the first way. Every step is a commit the owner signed, so it can be seen
and answered for, and the refusal still stops a plain edit of a lock. **What would change the answer:** a lock that must hold
against the organization's owners, which would narrow what an owner may do to recovery alone.

Once [the roles stand](#the-roles-start-with-their-list), an admin's row and lock are the organization admin's: that role may change
one directly, a project admin may not, and an owner not listed does neither. A developer's lock stays with the project's admins.

## A past commit is judged by the whole chain of its key, read to the tip

A read walks the organization's first-parent line twice. The first pass reads every change of key to the tip, whatever
revision was asked for. A step counts only where the new key signed the commit and both keys signed the card, for the login
whose card it is. The second pass judges rights in order, and asks the identity source about a key and every key it was handed
on to, so a person whose old key has left the forge keeps their past commits, and a new machine and an old one agree.

**A lost key is no such step.** When an owner replaces a card, nothing leads from the old key to the new one, so on a new
machine the old key's past commits stay refused if the forge no longer lists it. The recovery is a new signed commit: an owner
adds the project's admins again, and they add the rest. An address the old key filed comes back the same way, with
`project address` by an admin; an address written over a refused commit carries a comment naming its change, so that the
same address is still a change for a reader to judge.

## A display of the organization answers from the kept state

A whole fetch of the organization's repository, its walk and the forge's lists made a page that only shows the
organization or a project wait on its content. So `porelo org` and `porelo project show` answer from the checked state
kept on this machine, marked `stale` with when it was checked, and a process of their own refreshes it after the
answer; `--refresh` waits for a fresh answer instead. Concurrent display refreshes share only an identical complete
check that began after their request; a failed check supplies no answer to the others.

**No decision rests on the kept state.** A change to the organization or a project, a start, a host's grants and
withdrawals and `TakeProject` read fresh, as before. A kept answer judges no newly fetched project content with an old
signing key, so a stale `project show` answers its repositories `cannot-say`. A window shows the kept value as stale
until the refresh arrives, since a role just withdrawn may still stand in it.

**The number of a project's repositories is kept too.** It stands in the project's own repository, so an organization of
a hundred projects takes a hundred reads. `porelo org` therefore answers the numbers from a record on this computer, with
when each was read, and only `porelo org --repositories` reads them, each at most every ten minutes and all within one
limit, so a slow forge never holds up the people, machines and roles. A number is dropped once the forge denies the read
or finds no repository, and stays with its time while the forge is only not reached.

**The forge says who may read a project, the roles who may change it.** `porelo project show` answers every person of the
organization and reads the project's repository with that person's own access. It says what the forge denied apart from a
forge that was not reached, and no more than the forge tells: several say of a forbidden repository that there is none.

## What a build runs beside its secrets is fixed by its content

A job that holds a signing key or a publishing token runs only what is named by its content. Every `uses:` names a
commit with its version beside it, and `porelo-release check-actions`, bound to `validate`, refuses a tag, a branch, a
commit without its version and an image without its digest. Maven comes through the wrapper's
`distributionSha256Sum`, GraalVM through `pinned-jdk`'s SHA-256, and the signing key is imported by a step of our own.
Artifactory is spoken to with `curl` over its REST interface (`.github/scripts/artifactory.sh`), so no client is
downloaded into the job that holds its token; each upload carries its checksums, which Artifactory checks. Dependabot
moves the pins weekly in one grouped pull request, merged by a person. The jobs run on `ubuntu-24.04` (and `proven` on
`ubuntu-26.04`); the image behind each runner name still changes weekly, and is out of scope. **What would change it:**
a step that needs a tool with no checksum to pin it by, which is then built from source or dropped, not trusted by its
name.

## A digest pins an image; a tag-only image in a project needs a person's consent once

A digest names exactly one image, so a signed project file that carries one pins its content; podman's signature
policy is an option a project may add. A project that names its image by tag only does not start until a
person allows it once; after that the digest is kept and a change of it is said at every start, so a moved tag never
changes what runs silently. **Not yet built:** a project with a tag-only `image.from` still builds and starts
without asking for one-time consent or recording the resolved digest.

## One key signs everything a machine installs from Porelo

Packages, the setup script and the Debian repository's metadata are signed with one key, so a machine trusts one
fingerprint. Its private half is held by the project's owner only and reaches CI only as a repository secret. The
repositories that publish to the same package repositories switch signing on with the same release, because a setup
that checks signatures refuses every repository that does not sign yet. **Not yet built:** RPM package signing is
still skipped (`gpgcheck=0` on Fedora) and `porelo-setup.sh` is published unsigned.

## A view of a task goes through a command, not through a port

A task has a screen only where its settings file asks for `view` and that was allowed. The screen's server listens on a
socket file inside the task and on no port. `porelo task view TASK --stdio` joins its standard input and output to that
socket, so only who can run a command as the person's account reaches the screen, on this machine and over ssh alike.
A port, on loopback too, would be open to every other account of the machine and would need a token of its own, and
VNC's own password is too weak to rely on; with no port there is nothing for a token to guard.

The join is made inside the container, as the agent's user: the agent can put any file or link at the socket's path, so
Porelo on the host never opens it. **What would change it:** a viewer that can start no command.

## A server of one's own keeps its keys in the home

`porelo-setup.sh --close-server` leaves the keys in each home's `.ssh/authorized_keys`, while an organization's host keeps them in
`/etc/ssh/authorized_keys`, where only root writes. The two protect against different things. On an organization's host
the people are not its administrators, and none of them, nor a program running as them, may let somebody else in. On a
server of one's own the person is the administrator: keys root alone may write would guard them from themselves, and
would lock them out when the tool that writes them is gone. The closing therefore reads where sshd looks for keys and
moves none. **Exposure:** a program running as that account can add a key. **What would change it:** a server of one's
own with a second person on it, which is an organization's host.

## A new name starts afresh

When the product took the name Porelo with 0.5.0, nothing was carried over from the name before: no state, setting,
vault, command, path or package of it is read or kept, and nothing is migrated, so a machine is set up afresh. Maven
Central keeps the old artifacts as they were, with no relocation, and a released changelog entry keeps the name it was
released under. A reader of the old paths would have stayed in the code for good, for machines that are set up again
in minutes.

## A run left to itself comes back from a restart at the person's Go on

A task started with a prompt and left to run is not started again by `porelo task start --restarted`, and nothing
starts it by itself after the machine restarted. It waits, `HELD`, with its session kept, until the person says Go on
with `porelo lift restart`; that one word brings back every such task the restart interrupted, each with its own
rights, certificate and conversation. A run nobody watches that came back by itself would spend tokens and push work at
a moment nobody chose; the Go on is the person choosing it. A task the person stopped, or one that had ended, never
comes back. A task somebody drove at a terminal comes back with `--restarted` or by going into it, since that person
is the one who asks for it.

## A task's terminal is tmux, and a person's own settings come after Porelo's

An agent runs in a tmux session in its container, because tmux carries reattaching, the screen Porelo reads for
`at_rest` and the lines it types to wake an agent. Porelo's settings make it feel like the terminal outside; what they
cannot close is written down in `running.md`. An account's own `$XDG_CONFIG_HOME/porelo/tmux.conf` is copied into each task
at its start, read-only for the agent, and read after Porelo's settings, so bindings, the prefix, the mouse and colours
are set once with no image rebuilt. What Porelo depends on, `history-limit` and `default-terminal`, is set again after
it, so a person's file cannot break it unawares. **What would change the answer:** something configuration cannot
reach, which would bring a relay without a terminal of its own to the operator as a proposal, with what it would lose.

## Work is reviewed on the machine, never on an upstream branch

In a `guarded` project, waiting work is read with `gate review` and `gate checkout` on the machine. For a task started
from a local checkout in `default`, approved work goes back to that checkout as `porelo/<task>`, whether it is approved
with `porelo approve`, with `porelo gate approve` or in the window, and the person pushes it on. Any other approved work
goes to its repository's `upstream`. On the host's own forge, the default is `porelo/<task>`, and approval opens or reuses
a pull request to the default branch as the task's account.

The start settles the place once and the gate keeps it with the work, so it holds after the task is removed. A checkout
that has moved since is refused and the work waits; it never goes to another place instead. An address typed with
`--upstream` at the approval still wins. A branch checked out in the checkout, or in a worktree of it, is refused, since
git would move it under the person's files. The subtrees of a checkout get nothing at such an approval: their changes lie
in the checkout with the rest. Only the start that makes a checkout from several addresses sends each directory to its
own repository.

The person reads the work at the gate before it leaves, then reviews and merges the pull request on the forge.
No `guarded` setting sends unreviewed work to a branch on the upstream. A team that wants work to reach the forge
before review uses [`online`](security.md#online),
against a private company forge or
[the host's own forge](https://github.com/porelo-ai/porelo-host/blob/main/doc/local-forge.md).

## Guarded work from a checkout stays in it

A guarded task started from a local checkout in `default` takes its history from that checkout, and its approved work
goes back into it. It needs no `origin`, and nothing of it reaches one: the person publishes it.

A task started online from the same checkout passes its work on to the central forge as it is pushed. That is the
`central` the checkout's own `.porelo.yml` or `porelo.yml` names, else its `origin`, without a credential. The start
names the address before anything is made, and is refused where there is neither. The task begins from what the forge
holds, so a branch with a commit only the checkout has is refused until that commit is published. Without a branch
named, its work goes to the feature branch the checkout is on, since that is where the person works; from the
repository's default branch, or none, it goes to `porelo/<task>`, so nothing reaches the default branch unasked.

Work reaches a branch that existed before the task only by a fast-forward push, never forced, not even with a lease: a
branch that moved since the task took it is refused, and the refusal says that it moved. Only on a branch the gate made
for the task, and in a pull request the task goes on in, may the task replace its own earlier commit, under a lease on
what the gate put there. A signed approval makes its merge onto the branch's current head, so it only adds to the branch
and replaces no commit; a conflict stops it. An online start without an ssh key
for the origin is refused with the line that adds one.

The start chooses the class for that one task: `guarded`, unless it is started `--online`. The task's class is recorded
with the place its work goes to, and the gate, `porelo task status` and the holding of review comments read it there for
as long as the task lives. Work without a recorded class is guarded. A guarded and an online task of one checkout so
stand side by side, each with a mirror of its own.

No file chooses the class for a repository of `default`: a `security_class` in one is refused, whatever it says. A
repository's files can be changed by the agent that works on it, and a value left in one would make a later task online
that nobody chose to be.

## No editor is attached to a task's container

An editor that attaches to a container installs a server in it and downloads that server first, and a task's egress
does not reach any editor vendor's hosts. Declaring them would widen what the agent may reach so that a person can
look at its work, and copying an editor server in or baking it into the image would put a vendor's program beside the
agent. Neither is done. `porelo gate checkout` opens waiting work as a copy whose only remote is the gate and in which
no hook runs, and the pre-push guard of `porelo gate protect` catches the hand push.

## The pre-push guard catches an accident, not the owner of the machine

`porelo gate protect` installs a pre-push hook that names the commits an agent authored and nobody approved.
**The exposure:** `git push --no-verify` skips it, a `core.hooksPath` pointing elsewhere disables it (`protect` says
the repository is then not protected), a fresh clone has no hook, and a client built on a git library may run no
hooks. The author it tests is preserved through a rebase but can be spoofed. **Why it stays:** it is the person's key,
checkout and computer; the guard makes the accidental push loud, and `--no-verify` is the named way past for a person
who means it. What the hook misses, the gate still records truthfully where it can: `gate pending` marks work the
upstream's default branch already has, and `reject` discards it only with `--force`. **What would change the
answer:** a way to see every push to the upstream, which would be the forge's, not Porelo's.

## An offline project never connects, and its agent still reaches its provider

An `offline` project makes no external Git or egress connection out, neither from the task nor from the host on its
behalf: it names no `upstream` or external `egress`, and a start takes no `--upstream`. A file written on this machine is
never fetched; one the organization names is read at its start as every other is, before its class is known, so a
machine with no route has its project written there. Its code comes in by `gate restore` and leaves by `gate backup`. Declared
`egress.host_services` still reach this host on TCP 443. Offline only after the first start, as it once was, is not
what a person choosing it for a machine without a route expects. **The exposure:** the agent's model calls still reach
its AI provider through the host's broker, as in every class, so the prompts and what the agent reads leave the machine
to the provider. **Why it stays:** without its model the agent does nothing; the class picture and `security.md` say so
plainly. **What would change the answer:** a model reached on the machine itself.

## Each adapter is found in one directory of its own

An adapter is the file `adapter` of a directory named for it, `adapters/<name>/adapter`, under the account's
`$XDG_DATA_HOME/porelo` or the packaged `/usr/libexec/porelo`, whatever services it offers; the account's wins by
name over the packaged one, and `porelo doctor` names both. One finder asks each adapter to describe itself, keeps
the answer by the executable's path, size and change time, and answers which adapters serve a service (`agent`,
`build-tool`, `transport`, `review`, `build`); an adapter whose describe is refused, or names another adapter than
its directory does, is listed with the refusal. Porelo runs only `adapter` and reads nothing else in the directory.
**Why:** a directory per kind and a name prefix made an adapter with two services two installs, and a program's
place said what it is instead of its describe. **What it costs:** a package built for the old directories must
install into the new one; `porelo doctor` names a program left in an old directory and moves nothing.

## A bound in the acceptance kit is about four times what was measured

The kit's ready bound (`ready_within_seconds`, counted from the session existing, so never covering an image build)
and the N of an unattended run's *"ends within N seconds"* are about four times the agent's measured time, and the kit
refuses either above its cap, 120 s, naming the cap. The caps are written beside the steps with the measurements they
come from. A bound that grew then fails at once, where a generous one let stuck scenarios fill a whole step.

## One key for a person, on each of their computers

A person has one card and one key in an organization and uses that key on every computer they work on. A further computer
keeps the card the organization accepted once its ssh agent serves the card's key; nothing is filed and nobody confirms
it, since holding the key is the proof the organization asks for everywhere. Only a card in the organization's checked
state counts: one nobody vouched for, a refused and a revoked one are never kept.

A key for each computer was not taken: every role, member list and host pin names one key for a person, so each further
key would need an admin's yes in each of them.

**What it costs.** The key's database is copied to each computer, so whoever opens it on one of them acts as the person on
all. A lost computer cannot be shut out alone: the person changes the key on another computer, and every further computer
needs the new key's database. A key that is lost everywhere needs an organization admin, who accepts a new card.

## The daemon listens on no network port; another computer reaches it through ssh

The daemon binds only its Unix socket, and a check of the unit's control group finds no TCP or UDP listener. Another
computer reaches it as the account it runs for, in one of two shapes: `ssh -L` forwards a local socket file onto the
daemon's socket, and a client opens as many connections through it as it likes; `ssh HOST porelo daemon connect`
carries one connection down the ssh session, with no socket file to tear down, so each stream a client keeps open is
an ssh session of its own. No listener, certificate or token of Porelo's is added for it. **The exposure:** reaching a
Porelo needs a shell on its machine; there is no browser and no other client. **Why it stays:** an ssh tunnel is
already encrypted, already authenticated and already administered, and a forwarded socket is created owner-only, so
it is no more exposed than the original. **The forward is repaired, not replaced** (decided 2026-10-18): it is how
the interface and the IntelliJ plugin reach a remote machine, so when an enforcing SELinux reset it, the policy module
was fixed rather than the clients routed through `daemon connect`, and nothing is multiplexed over that bridge, which
stays for WSL, scripts and tests. **What would change the answer:** a client that cannot open an ssh session.

## An upgrade reloads a loaded SELinux module, and doctor names an older one

A package upgrade leaves a loaded policy module as it was, so a machine would keep the grants of the version it first
loaded. The rpm's `%post` reloads `porelo_socket` on an upgrade where it is loaded, leaves a machine that never loaded
it alone, and prints the command where `checkpolicy` is missing. `porelo doctor` cannot read the loaded module's
version: the module store is root's, and a module's version is not kept. It asks the kernel instead what the loaded
module grants (`/sys/fs/selinux/access`, which any process may ask), for every domain the package's module names, and
one refused reads as "the loaded module is older than this package's", with what fails, such as sshd for a socket
forward, and the reload command.

## A task's session runs as root, and every pane drops to the agent

The operator's decision of 2026-11-13. The tmux server of a task's session runs as the container's root, on a socket
in a directory only root reaches, and each window leaves root through `setpriv` before it runs anything of the agent's.
A task container therefore adds back `SETUID` and `SETGID` after `--cap-drop ALL`, beside the
`NET_BIND_SERVICE` its forwarder's ports need; no-new-privileges stays. **Why:**
as the agent, the server was the agent's own. tmux's `server-access` cannot deny a server's own user, so the agent
could connect between two starts, type into the session and set what the next one started with. **What the two
capabilities do not give the agent:** after the drop it holds none (`CapPrm`, `CapEff` and `CapAmb` 0,
`NoNewPrivs` 1). Because podman puts added capabilities into the ambient set of every exec in a container whose user
is not root (measured, podman 5.7), the container is created as root and every exec of the agent's names
`--user agent`. One method spells an exec and a test fails the build on any other. **The exposure:** an exec that
named no user would run as root with the two capabilities, which is what the test is for. Under the root server a
window's terminal device is root's, and a person's own tmux file runs as root. **Tasks made before:** they do not
matter, and there is no backward compatibility. **What would change the answer:** a podman flag that sets an exec's
capabilities, or a tmux that can deny its own user.

## Under AppArmor a task is held to Porelo's sockets on the connecting side

Porelo binds no socket for a task: its brokers and gate are reached at loopback ports of this host, and SELinux's
`porelo_socket` module grants task containers nothing. AppArmor cannot forbid an unconfined process anything, so it
holds the connecting side instead: Porelo's binaries wear the label `porelo`, and a task runs in the profile
`porelo-task`, which may connect to no abstract unix socket whose peer is not `porelo` or `porelo-task`. **Measured
for path sockets:** on Ubuntu 26.04 a task in `porelo-task` cannot leave it (`exec porelo` and `changeprofile porelo`
are refused), but "Unix domain sockets with file system paths are mediated via file access rules" (`apparmor.d(5)`), so
the peer rule never sees a path-socket connect. **The exposure:** for host path sockets, the `0700` directory is the
only lock, and any process of the account can stand in for them. **Why it stays:** the profiles cost nothing, keep a
task in `porelo-task`, and block connects to abstract unix sockets served by other processes of the account. **What
would change the answer:** a peer rule that also mediates path sockets.

## Porelo's binaries enter their AppArmor profile themselves

The profile `porelo` attaches to `/usr/bin/porelo`, `/usr/bin/porelod` and everything under `/usr/libexec/porelo`.
A binary anywhere else, an account install or a developer's build, asks the kernel for `porelo` on its next exec and
re-executes itself with the same arguments, where AppArmor runs, the profile is loaded and it is not in it already;
whatever it starts inherits the label. A path in the shipped profile for a build tree would name a path only one
person has. **The exposure:** any process of the account can enter `porelo` by name, as one can `chcon` a socket on
SELinux, so the lock stops a process that is not Porelo, not one that claims to be it. **Why it stays:** loading a
profile needs root, which a developer's build does not have, and a label only `/usr` could wear would leave every
account install and every leg without the lock. **What would change the answer:** a way to bind a label to a file an
unprivileged build writes.

## The daemon serves on platform threads, and a hang is read from its thread dump

Every connection and every long-lived background pass of the daemon runs on a platform thread, and an
agent's handshake waits on one, so no connection depends on the threads that watch sockets for virtual ones, nor on a
free carrier. `porelod` is built with thread dumps on, so `SIGQUIT` writes where each thread waits to the journal
without stopping it. Nothing puts the connections on virtual threads; what else waits on a socket on one, such as the
daemon's reading of a running task's blocked connections, rests on the next entry.
**The exposure:** a daemon once answered no call for minutes while its connections ran on virtual threads. That one of
the threads watching its sockets had lost its wake-up, as
[the next entry](#ordinary-threads-watch-the-sockets-virtual-threads-wait-on) describes, is inferred, not measured: no
thread dump of that daemon exists. **Why it stays:** measured on two-CPU machines right after a `SIGKILL` with fifteen
projects followed, platform and virtual threads alike answered every bounded call well inside its bound, with no hang
either way, and at thirty working tasks the kind of thread made no difference: the daemon holds a few dozen threads
and its work is processes, which a virtual thread does not make faster. Where virtual threads fit, many long network
waits in plain Java, Porelo uses them, as the credential proxy does. **What would change the answer:** a hang whose
dump names the wait, or a measurement in which virtual threads gain.

## Ordinary threads watch the sockets virtual threads wait on

`porelo`, `porelod` and `porelo-host` set `jdk.pollerMode` to `1` first in `main`, before any virtual thread, unless it
is set already (`SocketPollers`). The runtime's own choice on Linux has virtual threads watch the sockets other virtual
threads wait on. In a native image a wait for another thread's class initialization, or for a contended monitor, takes
the one wake-up a thread can hold. A watching thread that meets such a wait while the program starts sleeps for good,
and every connection it watches hangs until the process ends. This is a fault of GraalVM; ordinary threads wait in the
kernel instead and cannot lose a wake-up that way. Measured with eight clients at the start of a program held to two
CPUs, 143 of 6,000 starts of `porelo vault agent` left a client without an
answer, and none of as many with the setting. **The exposure:** an echo server lost about a tenth of its throughput
from 64 connections on and nothing measurable at eight. **Why it is set there:** given to the image's build the setting
has no effect, and `porelo-host` takes no runtime option; `NativeSocketPollersTest` reads the watching threads of the
three built binaries. **What would change the answer:** a GraalVM release that keeps the wake-up; the setting then
goes, once the same starts hang no more without it.

## A daemon at rest runs a loop only for what can be waited on

A loop that waits on something outside the daemon rests when that thing came back without waiting, since a loop that
never waits turns a core on any kind of thread. A task's direct-chat loop runs only while its container runs and the
vault holds an account for it, and ends the moment that account cannot be read; a project's conversation loop runs
only while one of its tasks qualifies so. An exited task's messages wait for the timed pass. A daemon with exited
tasks and no account for them stays under 5 % of one core, and its threads at rest do not grow with every task ever
started. **The exposure:** a project whose file names a transport and that has no task still costs about 1 % of one
core, its own poll. **Why it stays:** it is one poll per project, not one per task, and below the bound. **What would
change the answer:** enough such projects on one machine for their polls to add up to the bound.

## A clearance question waits 60 seconds, and an expired one can still be answered

A clearance prompt nobody answers within 60 seconds refuses, and nothing is measured for that wait. The expired
question is recorded, replaced on screen by a notice that the destination stays blocked, and can still be answered
afterwards through `Decide`, from the interface while the task runs. Whoever wants a longer wait sets it with
`shield watch --timeout`.

## One agent works in one repository

A task holds one repository, so an agent whose work spans several becomes one per repository, and reading across them
is the coordinator's. A task's commits carry the name it goes by as their author, `Agent <nickname>` or `Agent
<repository>` at `agent@localhost`, not as a trailer, so who wrote a commit is read where git shows it.

## A host carries a project whole or by some of its repositories

*2026-11-06.* An entry of a host's `projects` names a project whole, or names some of its repositories. A repository is
on one host at most, and a project carried whole keeps each of its repositories off every other host, so the reader
refuses at its path a host file that would put one repository on two hosts. One project may be spread over several
hosts by its repositories. Whether a named repository exists is not knowable from the organization's files, since a
project's repositories are in its own `project.yml`: the host's follow refuses an unknown one. Each read key at the
central forge is deleted by whoever made it, by the id it kept: the host its per-repository keys, Porelo the
organization's (`org remove-read-key`).
What `porelo org fetch` answers a host names, for each project its card carries by some repositories, those names in
`repositories`, and leaves the field out for a project carried whole, which the host's follow reads as every
repository.

## Accept a proposed card by fast-forwarding the person's own commit

A person without write access to an organization's main can propose their first card through a forge pull
request. Its branch and forge author must both name that login, and the commit adds only that person's
previously absent card. The proposal grants nothing while it is outside main. It is judged in a scratch
clone with TreeWalk, including the forge's key binding and revocations, with additional first-card, unique-key
and current-day checks.

Acceptance is an organization admin's authenticated decision, or an owner's before the admin list exists.
Fetched main must contain the revision already trusted on this machine. Acceptance fast-forwards main to
the person's signed commit unchanged, with a lease on the exact tip judged.
TreeWalk already reads a person's card from their own key, so this needs no new reader rule and works for
older readers. A merge, squash or rebase would change the signed commit or put the admin's signature on the
card's path. Neither is acceptance. The cost is that moving main makes a proposal stale, including when
another proposal is accepted; its person signs again by running join. A forge that does not mark the plain
push as merged gets a close with a comment instead. No forge merge API decides what reaches main.

## A host's copy follows central's main by itself

Decided by the operator on 2026-11-15. Planning is one place that every machine and person reads from central,
so the window's planner saves a work file there, also for a repository a host carries. A task started a moment later
on the host's older copy found no file for its work and wrote a second one.

So the host's follow fast-forwards every carried copy, the project's own repository among them, to central's
`main` wherever the copy's `main` is an ancestor of it. It does this on every pass and right before a start that
is given work. It moves nothing that changes the repository's workflows or adds a `snippet_file`, and the own
repository's `project.yml` still moves only as the signed, verified file. A copy that holds work central lacks
is left alone (`diverged`). A start given work on such a copy, or on one still behind, is refused with the way
back named: the person's gathered push where only the host is ahead, otherwise `porelo host pull` and a task
that merges `central/main`. The refusal stays where no repository holds a work file and a task reads its work
only as a given file: a task given work never starts on older code than its work was planned against.

The alternative was to have the planner write to the host's copy. That would make planning differ per host
and hide each edit from other machines until a person sent it to central.

## An agent in a task appears to every Porelo service as its task

An agent working in a Porelo task appears to every Porelo service as the task porelod bound it to, never by a name it
gives itself. It may do only what the signed project file's `mcp` section grants and what is marked for agents, and it
never holds a key or a token. Each receiver proves the caller its own way: porelod, which opens the task's own socket,
by the socket a call arrives on; a service outside porelod, the planner and any later one, by a signature made with
the task's own key and its certificate, principal `task:<project>:<task>`, certified by a person the organization lists
for the project, verified as the gate verifies a task's commit (not yet built). An agent outside a Porelo task, such as a person's own
session, acts in the person's name through the person's own access; Porelo does not tell it apart, since the person
chose to hand it that access.

## Scanner reports use a bounded process

A scanner report is untrusted input. Its importer runs as a hidden Porelo process with verified kernel CPU and
memory limits, because a thread cannot enforce those budgets within the daemon JVM. Missing limit facilities
fail the import. Only an allowlist projection crosses the existing profile reader, scanner channel check, and
translator; an atomic terminal manifest publishes the whole result. Scanner evidence carries no comment,
thread-resolution, suppression, or approval authority. A caller supplies a verified pin and runs intake on its
own background thread; the daemon has no intake wiring.

## Every contract is generated and spoken over HTTP on a Unix socket

The daemon's contracts and the adapters' are described once, in
[porelo-contracts](https://github.com/porelo-ai/porelo-contracts), and the Java and Dart types, clients and servers are
generated from there; no request, answer or error is written by hand beside them. A call is
`POST /<contract>/<Method>` over HTTP/1.1 with a JSON body, a stream is server-sent events, and `GET /openapi` answers
the document of what the caller may call. HTTP was chosen because every language, `curl` among them, speaks it, so an
interface needs no client of Porelo's own to start.

What the socket gives stays as it was: a Unix socket in a directory only its owner can enter, the caller told by the
kernel, and no network port. Which callers a call answers is a mark on the contract, checked before its body is read.
Porelo and its adapters speak one version of the wire; an adapter that speaks another is refused by name.

**What would change the answer:** a caller that must reach the daemon from another machine without ssh, which would
need an identity the kernel cannot give.

## Published Java contracts are compared with a release

The package build of `porelo-wire`, `porelo-agent-api` and `porelo-build-api` runs japicmp against the release named
by `porelo.java.baseline.version`, comparing the released jar with the jar just built. `porelo-wire-adapter`, which
owns the describe's checks and the serving and calling every adapter compiles against, and `porelo-ecosystem-api` join
them with their first release.
Public and protected Java API changes, including removed methods and changed signatures, appear with their source and
binary compatibility in each module's `target/japicmp` reports, which the Build keeps as its `java-compatibility`
artifact. The acceptance legs leave the comparison out, since the Build's own job makes it and a leg would only ask
Maven Central for the same releases again.

The baseline is `0.5.0`. A missing release jar fails the build of `porelo-wire`, `porelo-agent-api` and
`porelo-build-api`, which Maven Central holds at `0.5.0`. `porelo-wire-adapter` and `porelo-ecosystem-api` have no
release yet, so they are not compared, ask Maven Central for nothing and write no report until their first release.
All modules are released together, so the release that advances the baseline is theirs too, and a test fails from then
on until both are compared. The plugin and the baseline jars come from Maven Central, which `downloads.yml` lists as a
registry host with no pinning mechanism, so no pin is added for them.

The artifacts' versions follow Semantic Versioning, as the contracts do. japicmp's semantic-version check fails
the build from `1.0` on; below `1.0`, where Semantic Versioning promises no compatibility, japicmp skips that check
and the report alone names a break, from which whether adapters must be rebuilt is read.

Java signatures do not establish wire compatibility: renaming a JSON member or making an optional field
mandatory can leave every Java signature unchanged. japicmp guards the Java API adapters compile against; the
contracts and their compatibility check in [porelo-contracts](https://github.com/porelo-ai/porelo-contracts) guard what
crosses a socket. Neither proves that an unchanged method keeps its behavior.

## A review token goes over plain http only to the host's own forge

A pull request on the host's own forge, at `http://127.0.0.1:<port>/`, is reviewed through the review service like
one over https. Plain http carries the token unencrypted, and on a machine with several accounts any of them may
listen on a loopback port, so the exception is as narrow as the host's own push already is: the literal
`127.0.0.1` with a port, never `localhost` or `[::1]`; a token is lent to such an address only for the port the
host's root-owned forge file names and only while that forge is held, as git's token for the forge is lent; any
other loopback port is refused before a token is sent; the caller that lends checks that, so a token never reaches
the review reader for another port. The calls that carry a pull request's address (facts, the open pull request
from a branch, comments, post, resolve, approve, merge and close) are bound to the scheme, host and port of the
instance their token was lent for, so an answer cannot move a later call to another port. A credential declared
for a plain http address without a port stands for no address that names one. A fork stays https only: a fork is
made on a forge the person reaches over the network, never on the host's own.

The build, directory and admin readers and the fetch of a review head keep the same rule, since each carries the
person's token to the same port. The hold lies in the readers' shared base, `InstalledService`, so no reader can
leave it out. Https to any forge is allowed and holds nothing. A reader started without what holds the forge refuses
every plain http address; the host's own program, which runs as root and asks the central forge over https alone,
starts its reader so.

The host's own program sends a token over plain http twice: `porelo-host project check-central` clones each repository it
compares from the host's own forge with the forge administrator's token. It holds the forge for each of these clones
alone, since the prompt for the central token and the fetch from the central forge can take minutes in which a removal
of the forge is not to be refused, and reads the port again while it holds it. While the forge is being taken out, when
its lock file is missing or cannot be checked, or when the port has changed, no clone starts and the check ends with 69.
`porelo-host project migrate` keeps the same rule for its one push into the host's own forge. Its token
is made for that push, may only write repositories, and is deleted after it.

## A closed resolver is shown by the firewall's count, not by silence

The probe of a task's block takes an upstream resolver for closed only when the task's own rules counted a refused
query to it, for UDP and for TCP, while the probe ran. No answer alone is not enough: a query lost on this host looks
the same as one the firewall refused. The counts are read from the host in the task's network, so neither the reader of
the firewall's record nor anything inside the task has a part in it, and a reader that does not run refuses no start.
**The exposure:** the rules tell packets apart by address, protocol and port, so a refused query of any program of the
task counts; it shows the same rules closed. **What it costs:** a query that never reaches the rules refuses the start,
although nothing was open. **The exception:** an address of the task's own network, as the hook recorded it before the
container's programs ran, needs no count, since a query to it never leaves the task.

## Only a check before a start takes over a repository's answer, never the start

A window asks `CanStart` again at almost every choice, and each time every repository would be asked the same. So a
check takes over a good answer for thirty seconds from the moment it came, for the same address, branch and branch of
the task, and while nothing on this machine changed that decides who reaches a repository: the daemon compares the
size, times and identity of the files it rests on, taken before the question goes out, whether the vault is open, and
which ssh agent is named. A start asks every repository anew, so an access taken away since the check stops it.
**The exposure:** an access taken away at the forge changes nothing here, so for up to thirty seconds a check still
says that a start may go; the start itself then refuses. **What is never taken over:** a refusal, since the person is
putting it right, and an answer given for a key of the ssh agent, a credential from a file or a variable, or a token
of the host's own forge, whose change does not show on this machine. Git settings that lead to other files or
addresses, such as `include`, `http` or `url`, turn it off as a whole. **What it costs:** one more question to each
repository at the start. **What would change the answer:** a forge that says by itself when an access ends.
