package org.fuin.porelo.core.project.file;

import java.util.List;
import org.fuin.porelo.core.project.Builds;
import org.fuin.porelo.core.project.Limits;
import org.fuin.porelo.core.project.Mail;
import org.fuin.porelo.core.project.McpEndpoint;
import org.fuin.porelo.core.project.Project;
import org.fuin.porelo.core.project.ProjectKey;
import org.fuin.porelo.core.project.TaskRuntime;

/**
 * Every key a project file may hold, described for an editor a person new to Porelo can fill.
 *
 * <p>Which keys there are is the file model's to say ({@link ProjectFileReader#sections()}), and a
 * test holds the two to the same set. Two places are open by design: the names under {@code
 * credentials} and {@code repositories} are the project's own, and what is under {@code
 * mail.transports.<scheme>} is the transport's, handed to it as it is written - the transport
 * refuses what it does not know. A block under {@code extensions} is likewise its ecosystem
 * adapter's.
 */
final class ProjectSchema {

    /** The modes a message rule takes, in the order they are offered. */
    private static final List<String> MODES = List.of(Mail.PROMPT, Mail.ALLOW, Mail.DENY, Mail.OFF);

    /** How far a repository can be built on, from just hatched to kept only for those on it. */
    static final List<String> MATURITIES =
            List.of("crazy-chicken", "early-bird", "stable", "deprecated");

    private static final List<ProjectKey> KEYS =
            List.of(
                    key(
                            "",
                            "project",
                            "Who the project is and how far its agents are trusted.",
                            "map",
                            "",
                            true),
                    key("", "image", "What a task's container is built from.", "map", "", true),
                    key(
                            "",
                            "egress",
                            "What a task may reach beyond what its agent needs; nothing else"
                                    + " resolves at all.",
                            "map",
                            "",
                            false),
                    key(
                            "",
                            "base_branch",
                            "Starting branch when no caller checkout or explicit --from is given.",
                            "string",
                            "",
                            false),
                    key("", "limits", "What one task may consume.", "map", "", false),
                    key(
                            "",
                            "branch",
                            "How a task's branch at the forge is named and which names the forge"
                                    + " accepts; without it, porelo/<task>.",
                            "map",
                            "",
                            false),
                    key(
                            "branch",
                            "template",
                            "The branch name, with {task}, {project}, {repository} and the task's"
                                    + " values in braces; needs a pattern.",
                            "string",
                            "porelo/{task}",
                            false),
                    key(
                            "branch",
                            "pattern",
                            "A regular expression of the branch names the forge accepts; the gate"
                                    + " keeps every branch it matches from the tasks.",
                            "string",
                            "^porelo/.+$",
                            false),
                    key(
                            "",
                            "mail",
                            "Whom the project's tasks may write to, and over which transports.",
                            "map",
                            "",
                            false),
                    key(
                            "",
                            "repositories",
                            "The other repositories the work happens in, each by the name a task"
                                    + " start takes; the project's own is always there.",
                            "map",
                            "",
                            false),
                    key(
                            "",
                            "credentials",
                            "Vault entries every task holds, each named with the destination it is"
                                    + " for; only names, never values.",
                            "map",
                            "",
                            false),
                    key(
                            "",
                            "mcp_servers",
                            "MCP servers outside of Porelo a task's agent reaches through the"
                                    + " gateway, each named with its destination, which is of kind"
                                    + " mcp. The name is the vault entry where the server takes a"
                                    + " key, and the name the agent knows the server by. Never a"
                                    + " command to start.",
                            "map",
                            "",
                            false),
                    key(
                            "",
                            "parameters",
                            "The values a task of the project may be started with, by name; not"
                                    + " secrets.",
                            "map",
                            "",
                            false),
                    key(
                            "parameters.<parameter>",
                            "description",
                            "For people: what the value is for.",
                            "string",
                            "",
                            false),
                    key(
                            "parameters.<parameter>",
                            "list",
                            "Whether it takes 1 to 16 values, each once, rather than exactly one; the"
                                    + " task sees them in one variable, joined by a newline.",
                            "boolean",
                            "false",
                            false),
                    key(
                            "parameters.<parameter>",
                            "values",
                            "The values allowed; not with pattern.",
                            "list",
                            "",
                            false),
                    key(
                            "parameters.<parameter>",
                            "pattern",
                            "A regular expression the whole value must match; not with values.",
                            "string",
                            "",
                            false),
                    key(
                            "parameters.<parameter>",
                            "default",
                            "The value when a start gives none; for a list parameter, a list of 1 to"
                                    + " 16 values.",
                            "string",
                            "",
                            false),
                    key(
                            "parameters.<parameter>",
                            "required",
                            "Whether a start without a value is refused.",
                            "boolean",
                            "false",
                            false),
                    key(
                            "parameters.<parameter>",
                            "env",
                            "The variable the task sees it in, and a shell is read from;"
                                    + " PORELO_PARAM_<NAME> by default, none keeps it out of the task.",
                            "string",
                            "",
                            false),
                    key("", "commits", "What every commit of a task carries.", "map", "", false),
                    key(
                            "commits",
                            "trailers",
                            "A trailer's name to a template naming declared parameters, {task},"
                                    + " {project} and {repository}, at most one list parameter; a"
                                    + " push is refused for a commit without the filled line, any"
                                    + " one value of a list being accepted. At most 16.",
                            "map",
                            "",
                            false),
                    key(
                            "",
                            "builds",
                            "An online project's tasks learn what the build of their own push did.",
                            "map",
                            "",
                            false),
                    key(
                            "builds",
                            "adapter",
                            "The adapter that reads the builds, by the name 'porelo forge list'"
                                    + " shows.",
                            "string",
                            "",
                            true),
                    key(
                            "builds",
                            "address",
                            "The forge instance's https://host[:port]/ address, or http:// on this"
                                    + " machine's loopback, ending in '/'.",
                            "string",
                            "",
                            true),
                    key(
                            "builds",
                            "credential",
                            "The id of the credential that reads the builds, where a person settled"
                                    + " the choice; it never enters a task.",
                            "string",
                            "",
                            false),
                    key(
                            "builds",
                            "api",
                            "The forge API's https:// address, or"
                                    + " http://127.0.0.1:<port>/ for this host's own forge, without"
                                    + " user information;"
                                    + " unset is the forge's own public one.",
                            "string",
                            "",
                            false),
                    new ProjectKey(
                            "builds",
                            "logs",
                            "Which jobs' logs reach the task: 'failure', each failed one, or 'all',"
                                    + " every one once the build is finished.",
                            "string",
                            List.of(Builds.FAILURE, Builds.ALL),
                            Builds.FAILURE,
                            false),
                    key(
                            "",
                            "git",
                            "The adapter instance the repositories are fetched and pushed at;"
                                    + " unset, the one whose adapter hosts git at their upstream.",
                            "map",
                            "",
                            false),
                    key(
                            "git",
                            "adapter",
                            "The adapter, by the name 'porelo forge list' shows.",
                            "string",
                            "",
                            true),
                    key(
                            "git",
                            "address",
                            "The instance's https://host[:port]/ address, or http:// on this"
                                    + " machine's loopback, ending in '/'.",
                            "string",
                            "",
                            true),
                    key(
                            "",
                            "reviews",
                            "The adapter instance the pull requests are reviewed at; unset, the one"
                                    + " whose adapter hosts git at their upstream.",
                            "map",
                            "",
                            false),
                    key(
                            "reviews",
                            "adapter",
                            "The adapter, by the name 'porelo forge list' shows.",
                            "string",
                            "",
                            true),
                    key(
                            "reviews",
                            "address",
                            "The instance's https://host[:port]/ address, or http:// on this"
                                    + " machine's loopback, ending in '/'.",
                            "string",
                            "",
                            true),
                    key(
                            "reviews",
                            "credential",
                            "The id of the credential that answers the review service, where a"
                                    + " person settled the choice; unset, the need chooses it.",
                            "string",
                            "",
                            false),
                    key(
                            "reviews",
                            "ci_paths",
                            "Repository paths of CI definitions beyond those the forge's adapter"
                                    + " declares, ranked dangerous at review: a directory ends in"
                                    + " '/', any other entry is a file name matched in every"
                                    + " directory.",
                            "list",
                            "[]",
                            false),
                    key(
                            "reviews",
                            "comments",
                            "How this project's review comments are read: trusted or extended.",
                            "string",
                            "extended",
                            false),
                    new ProjectKey(
                            "project",
                            "secrets",
                            "What a start does about a line of the workspace that looks like a"
                                    + " credential: warn says it and goes on, refuse ends the"
                                    + " start with exit 65. A false finding is acknowledged on the"
                                    + " machine with 'porelo project secret-known'.",
                            "string",
                            List.of(Project.SECRETS_WARN, Project.SECRETS_REFUSE),
                            Project.SECRETS_WARN,
                            false),
                    new ProjectKey(
                            "project",
                            "runtime",
                            "Whose kernel the project's tasks run on: standard is the machine's"
                                    + " own, gvisor is gVisor's, one for each task. gvisor needs"
                                    + " the class offline and gVisor installed on the machine.",
                            "string",
                            List.of(TaskRuntime.STANDARD.word(), TaskRuntime.GVISOR.word()),
                            TaskRuntime.STANDARD.word(),
                            false),
                    key(
                            "project",
                            "short",
                            "Optional container spelling: lowercase letters, digits and hyphens,"
                                    + " starting with a letter; at most 16 characters and no porelo-"
                                    + " prefix.",
                            "string",
                            "",
                            false),
                    key(
                            "project",
                            "name",
                            "The project's name: lower-case letters, digits and hyphens, at most 63"
                                    + " characters, and not 'default'.",
                            "string",
                            "",
                            true),
                    key(
                            "project",
                            "description",
                            "For people: shown wherever the project is listed.",
                            "string",
                            "",
                            false),
                    new ProjectKey(
                            "project",
                            "security_class",
                            "How far the agent is trusted: offline reaches only declared host"
                                    + " services, guarded pushes to Porelo's gate and holds no"
                                    + " credential for the upstream, online pushes to the upstream"
                                    + " itself.",
                            "string",
                            List.of("offline", "guarded", "online"),
                            "",
                            true),
                    key(
                            "project",
                            "central",
                            "The project's own repository at its central forge, where approved"
                                    + " work on it goes; required for online.",
                            "string",
                            "",
                            false),
                    key(
                            "project",
                            "upstream",
                            "The old name of 'central', read alike; rename it to 'central'.",
                            "string",
                            "",
                            false),
                    key(
                            "project",
                            "review",
                            "Whether a merge in the project's own repository needs another"
                                    + " person's approval: optional by default, or required.",
                            "string",
                            "",
                            false),
                    key(
                            "project",
                            "nickname",
                            "The name the agent of the project's own repository goes by, as"
                                    + " Agent <nickname>, with the rules of a repository's"
                                    + " nickname; without one, Agent and the project's name with"
                                    + " its first letter capitalized.",
                            "string",
                            "",
                            false),
                    key(
                            "image",
                            "from",
                            "The image a task's container is built from; any with apt, apk or dnf.",
                            "string",
                            "",
                            true),
                    key(
                            "image",
                            "env",
                            "Variables set in the image, each a name and its value; a repository's"
                                    + " porelo.yml names an image of its own, taken whole.",
                            "map",
                            "",
                            false),
                    key(
                            "image",
                            "run",
                            "Extra Containerfile lines, run as root while the image is built: RUN,"
                                    + " ARG and ENV, and COPY only from an image pinned by"
                                    + " its digest.",
                            "string",
                            "",
                            false),
                    key(
                            "image",
                            "run_file",
                            "The same as run, in a file of the repository; not both.",
                            "string",
                            "",
                            false),
                    key("", "build", "What the image build itself fetches from.", "map", "", false),
                    key(
                            "build",
                            "package_sources",
                            "Where apt fetches from while the image is built.",
                            "list",
                            "[\"http://azure.archive.ubuntu.com/ubuntu/\"]",
                            false),
                    key(
                            "",
                            "containers",
                            "The containers a build in a task may start.",
                            "map",
                            "",
                            false),
                    key(
                            "containers",
                            "images",
                            "The images a build in a task may start containers from, each once and"
                                    + " by its full reference with a tag, a digest or both, such"
                                    + " as postgres:16; no pattern. A repository's own file adds"
                                    + " to them.",
                            "list",
                            "[]",
                            false),
                    key(
                            "",
                            "view",
                            "A virtual screen in each task, for a program with a window; only the"
                                    + " person's own account reaches it. 'view: {}' asks for one"
                                    + " without a browser, and without the key a task has none.",
                            "map",
                            "",
                            false),
                    key(
                            "view",
                            "browser",
                            "Whether the task's image holds a browser for the screen.",
                            "boolean",
                            "false",
                            false),
                    key(
                            "egress",
                            "sets",
                            "Curated sets of destinations by name; 'porelo shield sets' lists this"
                                    + " machine's.",
                            "list",
                            "[]",
                            false),
                    key(
                            "egress",
                            "domains",
                            "Any other name a task may reach, on ports 80 and 443.",
                            "list",
                            "[]",
                            false),
                    key(
                            "egress",
                            "host_services",
                            "Names of services on this host, on TCP 443, including offline.",
                            "list",
                            "[]",
                            false),
                    key(
                            "egress",
                            "refused",
                            "Names that must not resolve, whatever allows them.",
                            "list",
                            "[]",
                            false),
                    key(
                            "limits",
                            "memory",
                            "The most memory a task may use, as podman takes it; \"none\" opts"
                                    + " out.",
                            "string",
                            "8g",
                            false),
                    key(
                            "limits",
                            "pids",
                            "The most processes a task may run, which is what stops a fork bomb.",
                            "integer",
                            "2048",
                            false),
                    key(
                            "limits",
                            "cpus",
                            "The most CPUs a task may use, as podman takes it; \"none\" opts out.",
                            "string",
                            Limits.DEFAULT_CPUS,
                            false),
                    key(
                            "limits",
                            "hand_in",
                            "The largest file 'porelo task give' may hand to a running task, such"
                                    + " as 64m; fixed when the task starts.",
                            "string",
                            "64m",
                            false),
                    key(
                            "limits",
                            "take_out",
                            "The largest file 'porelo task take-out' may take out of a task, such"
                                    + " as 64m; fixed when the task is made.",
                            "string",
                            "64m",
                            false),
                    key(
                            "limits",
                            "subagents",
                            "The most subagents a task's agent may run at the same time; 0 for"
                                    + " none. '--subagents' wins; an agent that cannot enforce it is"
                                    + " refused.",
                            "integer",
                            "0",
                            false),
                    key(
                            "limits",
                            "pass_on",
                            "How long an online task's gate waits for the forge to take a push it"
                                    + " passes on, such as 90s, 2m or 1h, from 10s to 1h; then the"
                                    + " agent is told the forge did not answer and pushes again."
                                    + " Fixed when the task starts.",
                            "string",
                            "2m",
                            false),
                    key(
                            "limits",
                            "reports",
                            "The most reports one task may hand back with Report over its own"
                                    + " socket, at most 100; 0 for none. Read at each report.",
                            "integer",
                            "0",
                            false),
                    key(
                            "limits",
                            "shown",
                            "The most pictures Porelo keeps of one task's Show over its own socket,"
                                    + " at most 100; past it the oldest is pushed out. 0 for none. Read"
                                    + " at each Show.",
                            "integer",
                            "0",
                            false),
                    key(
                            "limits",
                            "shown_bytes",
                            "The largest picture a task may show, such as 8m, at most 32m. Read"
                                    + " at each Show.",
                            "string",
                            "8m",
                            false),
                    key(
                            "mail",
                            "peers",
                            "The names tasks may write to, each with where it is reached.",
                            "map",
                            "",
                            false),
                    new ProjectKey(
                            "mail",
                            "outgoing_filter",
                            "Whether the filter refuses what it finds in a task's outgoing message,"
                                    + " the default, or only reports it; a person can still read a"
                                    + " refused message and deliver it.",
                            "string",
                            List.of("blocking", "reporting"),
                            "blocking",
                            false),
                    key(
                            "mail",
                            Mail.RULES,
                            "How closely a message is watched, set once for every task: a mode for"
                                    + " the project's own tasks, for its conversation and for everyone"
                                    + " else.",
                            "map",
                            "",
                            false),
                    new ProjectKey(
                            "mail.rules",
                            "project",
                            "The mode for a message to another task of the project.",
                            "string",
                            MODES,
                            Mail.ALLOW,
                            false),
                    new ProjectKey(
                            "mail.rules",
                            "room",
                            "The mode for a message to the project's conversation: allow where"
                                    + " unread work may leave this machine, prompt otherwise.",
                            "string",
                            MODES,
                            "",
                            false),
                    new ProjectKey(
                            "mail.rules",
                            "others",
                            "The mode for a message to any other peer.",
                            "string",
                            MODES,
                            Mail.DENY,
                            false),
                    key(
                            "mail",
                            "transports",
                            "Each transport's settings, by its scheme; the transport says what they"
                                    + " mean.",
                            "map",
                            "",
                            false),
                    key(
                            "mail.peers.<peer>",
                            "address",
                            "Where the peer is reached: <transport>:<the transport's own"
                                    + " address>.",
                            "string",
                            "",
                            true),
                    new ProjectKey(
                            "mail.peers.<peer>",
                            "trust",
                            "Whether what arrives from the peer is checked again here: vouched for"
                                    + " one of your own machines, external for anybody else.",
                            "string",
                            List.of(Mail.Peer.VOUCHED, Mail.Peer.EXTERNAL),
                            Mail.Peer.EXTERNAL,
                            false),
                    key(
                            "mail.peers.<peer>",
                            "per_day",
                            "How many messages a day a task may exchange with the peer, each"
                                    + " way.",
                            "integer",
                            String.valueOf(Mail.Peer.DEFAULT_PER_DAY),
                            false),
                    new ProjectKey(
                            "mail.peers.<peer>",
                            "mode",
                            "The mode for a message to this peer, over its class's" + " rule.",
                            "string",
                            MODES,
                            "",
                            false),
                    key(
                            "repositories.<repository>",
                            "review",
                            "Whether a merge on the host's forge needs another person's"
                                    + " approval: required or optional; inherits the project's review when unset.",
                            "string",
                            "",
                            false),
                    key(
                            "repositories.<repository>",
                            "central",
                            "The repository at its central forge: where approved work on it goes,"
                                    + " and where a host takes it from. Without one, work stays on"
                                    + " this machine.",
                            "string",
                            "",
                            false),
                    key(
                            "repositories.<repository>",
                            "upstream",
                            "The old name of 'central', read alike for where approved work"
                                    + " goes; rename it to 'central'.",
                            "string",
                            "",
                            false),
                    key(
                            "repositories.<repository>",
                            "description",
                            "For people: shown wherever the repository is listed.",
                            "string",
                            "",
                            false),
                    key(
                            "repositories.<repository>",
                            "branch",
                            "How a task's branch at this repository's forge is named, replacing the"
                                    + " project's; template and pattern as in 'branch'.",
                            "map",
                            "",
                            false),
                    key(
                            "repositories.<repository>",
                            "agent",
                            "The agent this repository is worked with, as 'porelo agents' lists it;"
                                    + " a task start without --agent takes it.",
                            "string",
                            "",
                            false),
                    key(
                            "repositories.<repository>",
                            "nickname",
                            "The name its agent goes by, as Agent <nickname>, in a conversation"
                                    + " and on its commits: words of ASCII letters, digits and"
                                    + " hyphens separated by single spaces, a letter first, at"
                                    + " most 32 characters; without one, Agent and the"
                                    + " repository's name with its first letter capitalized. No"
                                    + " two go by one name, whatever the case or the spaces, nor"
                                    + " one by another's followed by a space and more.",
                            "string",
                            "",
                            false),
                    new ProjectKey(
                            "repositories.<repository>",
                            "maturity",
                            "How far others can build on it: crazy-chicken, early-bird, stable or"
                                    + " deprecated; Porelo only checks the word.",
                            "string",
                            MATURITIES,
                            "",
                            false),
                    key(
                            "",
                            "mcp",
                            "Allows each task of the project an MCP endpoint, through which it"
                                    + " starts, lists and stops tasks within these limits; without it a"
                                    + " task gets none. The limits bind a task's own starts only; a"
                                    + " person's start takes mcp.minutes as its default and is never"
                                    + " refused by one.",
                            "map",
                            "",
                            false),
                    key(
                            "mcp",
                            "methods",
                            "The daemon's methods the endpoint carries, by name without the"
                                    + " interface, such as Start; one never offered to MCP, or one"
                                    + " the daemon lacks, is refused. It is the project's bound:"
                                    + " Start, Stop, Done and Report are carried only for a task"
                                    + " whose recorded rights hold start, stop, done and report.",
                            "list",
                            "",
                            true),
                    key(
                            "mcp",
                            "agents",
                            "The agents a task started through it may use, each to the models it"
                                    + " may be asked for; an agent with nothing under it takes any"
                                    + " model, one with a list must be given one of them. It binds"
                                    + " a task's own starts only, never a person's.",
                            "map",
                            "",
                            true),
                    key(
                            "mcp",
                            "tasks",
                            "The most tasks one task may have running through it at once.",
                            "integer",
                            String.valueOf(McpEndpoint.DEFAULT_TASKS),
                            false),
                    key(
                            "mcp",
                            "minutes",
                            "The longest run a task's own start may be given, in minutes, and the"
                                    + " default for a person's start that names none; a person may"
                                    + " always give another.",
                            "integer",
                            String.valueOf(McpEndpoint.DEFAULT_MINUTES),
                            false),
                    key(
                            "",
                            "signed",
                            "The services a task's requests are signed for: the daemon signs a"
                                    + " call the task's porelo-mcp sends a listed service with the"
                                    + " task's certificate, so that service knows which task wrote."
                                    + " Independent of 'mcp': a file with this key and no 'mcp'"
                                    + " gives a task the signing method alone. Each name is"
                                    + " [a-z][a-z0-9-]*, at most 32 characters, once; a service not"
                                    + " listed gets no signature, and without the key a task has no"
                                    + " such method.",
                            "list",
                            "",
                            false),
                    key(
                            "",
                            "tools",
                            "What of each service under 'signed' and each server under 'mcp_servers' a task may be granted, by the name it has there. One without an entry releases nothing. It is judged at each call, so a pattern also covers what the service offers later.",
                            "map",
                            "",
                            false),
                    key(
                            "tools.<service>",
                            "tools",
                            "The tools released by their exact names.",
                            "list",
                            "",
                            false),
                    key(
                            "tools.<service>",
                            "patterns",
                            "Regular expressions for tools; each has to match the whole name.",
                            "list",
                            "",
                            false),
                    key(
                            "tools.<service>",
                            "access",
                            "Releases every tool the service itself gives this access, read or write; write covers read. A start may grant a tool by name only where 'tools' or 'patterns' releases the name. Refused for a server under 'mcp_servers'.",
                            "string",
                            "",
                            false),
                    key(
                            "tools.<service>",
                            "resources",
                            "The service's resources, by their address.",
                            "map",
                            "",
                            false),
                    key("tools.<service>", "prompts", "The service's prompts.", "map", "", false),
                    key(
                            "tools.<service>",
                            "sampling",
                            "Whether the service may ask the task's model for an answer; without it, no.",
                            "boolean",
                            "",
                            false),
                    key(
                            "tools.<service>.<kind>",
                            "names",
                            "The resources or prompts released by their exact names.",
                            "list",
                            "",
                            false),
                    key(
                            "tools.<service>.<kind>",
                            "patterns",
                            "Regular expressions for them; each has to match the whole name.",
                            "list",
                            "",
                            false),
                    key(
                            "",
                            "providers",
                            "The model a task runs on for each provider, by the name 'porelo"
                                    + " providers' lists, unless its start names another; without"
                                    + " one the agent's own default.",
                            "map",
                            "",
                            false),
                    key(
                            "providers.<provider>",
                            "model",
                            "The model's id, one word, as the provider names it; a repository's"
                                    + " porelo.yml may name its own.",
                            "string",
                            "",
                            true),
                    key(
                            "providers.<provider>",
                            "label",
                            "What a person is shown for the model, one line.",
                            "string",
                            "",
                            false),
                    key(
                            "",
                            "tool_repositories",
                            "The repositories a build tool in a task reaches, each written into the"
                                    + " tool's settings by its ecosystem adapter at the start; the"
                                    + " egress names each host. An offline project declares none.",
                            "list",
                            "",
                            false),
                    key(
                            "tool_repositories[]",
                            "ecosystem",
                            "The adapter that writes the tool's settings, as 'porelo ecosystems'"
                                    + " lists it.",
                            "string",
                            "",
                            true),
                    key(
                            "tool_repositories[]",
                            "name",
                            "The repository's name: letters, digits, '_' and '-', each name once.",
                            "string",
                            "",
                            true),
                    key(
                            "tool_repositories[]",
                            "url",
                            "Its https URL, as a task reaches it; plain http only on 127.0.0.1 or"
                                    + " [::1]. With a credential, the prefix the task's repository"
                                    + " broker reads under: https, no query, no fragment.",
                            "string",
                            "",
                            true),
                    key(
                            "tool_repositories[]",
                            "credential",
                            "The id of the credential that settles which one reads the"
                                    + " repository, where more than one could. Without it the"
                                    + " credential recorded at the manager's address and the path"
                                    + " below it answers, the longest path winning. A repository a"
                                    + " credential reads is read through the task's repository"
                                    + " broker, which adds it to each GET and HEAD under the URL;"
                                    + " the task holds no credential. A repository naming one needs"
                                    + " no egress line for its host.",
                            "string",
                            "",
                            false),
                    key(
                            "",
                            "extensions",
                            "Settings for one ecosystem adapter alone, by its name, which Porelo"
                                    + " passes to it unread; they widen nothing a task reaches.",
                            "map",
                            "",
                            false));

    private ProjectSchema() {}

    private static ProjectKey key(
            String section,
            String name,
            String describe,
            String type,
            String defaultValue,
            boolean required) {
        return new ProjectKey(section, name, describe, type, List.of(), defaultValue, required);
    }

    /**
     * Returns every key described, in the order a first project file is written in.
     *
     * @return The keys.
     */
    static List<ProjectKey> keys() {
        return KEYS;
    }

    /**
     * Returns a section as the keys here name it: a name the file chooses is {@code <repository>},
     * {@code <peer>} or {@code <parameter>}, where the file model says {@code <name>}.
     *
     * @param section The section as the file model names it.
     * @return It as the keys name it.
     */
    static String placeholder(String section) {
        return switch (section) {
            case "repositories.<name>" -> "repositories.<repository>";
            case "mail.peers.<name>" -> "mail.peers.<peer>";
            case "parameters.<name>" -> "parameters.<parameter>";
            case "providers.<name>" -> "providers.<provider>";
            case Sections.TOOLS -> "tools.<service>";
            case Sections.TOOL_NAMES -> "tools.<service>.<kind>";
            default -> section;
        };
    }
}
