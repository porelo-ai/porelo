# What each agent can and cannot do

Porelo runs five agents, each as its own package. They do not all behave alike, and some limits hold harder than others. This page records what each agent does inside a task at the version listed below.

| | [Claude Code](https://github.com/porelo-ai/porelo-claude-code) | [Oh My Pi](https://github.com/porelo-ai/porelo-omp) | [Pi](https://github.com/porelo-ai/porelo-pi) | [Codex CLI](https://github.com/porelo-ai/porelo-codex) | [Antigravity CLI](https://github.com/porelo-ai/porelo-agy) |
|---|---|---|---|---|---|
| Name in `--agent` | `claude` | `omp` | `pi` | `codex` | `agy` |
| Version | 2.1.311 | 18.14.2 | 1.4.0 | 0.163.0 | 1.4.5 |

## How to read a cell

Each cell is marked by how its behavior was established; a later version of an agent can change any of them, and each agent's own repository holds the recorded runs:

- **S** — covered by a scenario in the agent's acceptance suite.
- **M** — run by hand and observed, often once and on the CLI alone rather than through Porelo, at the column's version unless the cell names another one.
- **R** — read from the agent's definition, help, or source, with no run recorded here.

## Soft bounds

A soft bound is a limit the agent could get around inside the container:

- Every agent in a task has a shell, so it can start another copy of its own CLI from that shell and read any file it can see.
- A row below that says "off" means the agent's own feature is switched off, not that the action is impossible.
- Porelo controls what leaves the container; the hard limits that hold regardless of what the agent does are on [what a task can reach](reach.md).

## Signing in

These rows come from each agent's definition; each agent's own page states which paths have been run.

| | Claude Code | Oh My Pi | Pi | Codex CLI | Antigravity CLI |
|---|---|---|---|---|---|
| Default provider | `anthropic` | `openrouter` | `openrouter` | `chatgpt` | `google-sign-in` |
| Signing in with a subscription | Claude, by a pasted code | GitHub Copilot, by a device code, not on an Enterprise host | GitHub Copilot, by a device code | ChatGPT, by a device code | Google, by a pasted code |
| Using an API key | Anthropic, or OpenRouter | OpenRouter | OpenRouter | OpenAI, with `--provider openai` | Google, with the `google` provider |

## Running a task

| | Claude Code | Oh My Pi | Pi | Codex CLI | Antigravity CLI |
|---|---|---|---|---|---|
| Porelo's guide to the task (R) | Appended to the system prompt | Appended to the system prompt | Appended to the system prompt | **Not handed over:** the definition names no way | Linked as its `GEMINI.md` |
| Limit on turns when unattended (R) | Yes, `--max-turns` | No | No | No | No |
| Continuing a session after a stop | Yes (S) | Yes (S). **Stopped within seconds of a first answer, it may have none to continue** (M, 18.11.0) | Yes (S) | Yes (M) | Yes (R) |
| Woken at rest by a message | Yes (S) | Yes (S) | **No:** it finds a message when it looks, since nothing on its screen tells waiting from done (S) | Yes (S) | Yes (S) |
| Porelo can tell it is waiting for you | Yes, on its screen (M, 2.1.267) | Yes, on its screen (M, 18.4.1); not at its model picker or `/login` | **No:** Porelo says it cannot say (M, 0.85.0) | For workspace trust and a selection (R) and the model picker (M); not shown for every tool question | For workspace trust and a selection (R) |

## Subagents, workflows and skills

A task allows no subagents unless `limits.subagents` or `--subagents` says otherwise (see [the project file](project-file.md#limits)). Porelo's aim is no skills and no workflows in a task at any number; the table below shows how far each agent gets there, and Antigravity CLI does not.

| | Claude Code | Oh My Pi | Pi | Codex CLI | Antigravity CLI |
|---|---|---|---|---|---|
| No subagent allowed, the default | Off: its tools are denied (S) | Off: its tool is gone (S), and `agent()` in eval refused (M) | Off: there is no such tool (S, 1.10.0) | Off: a hook blocks the start (S) | Off: a hook denies the tools (S) |
| What shows that in a scenario | The tool calls and the session's record | The tool calls | The tool calls in the task's log | The count of session files, **and no workflow runs it** | The tool calls in the task's log, and the hook's reason in the session's record |
| Subagents allowed | At 1, of three asked at once one ran and two were refused (M); no higher number run | At 1, none was refused, and each waited as the agent reports it (M, 18.12.1); no higher number run | At most the number at once: at 2, of four asked at once never more than two ran, and the others waited their turn (S, 1.10.0: scenario "a task that allows two subagents never runs three at the same time") | At 1, of three asked at once two were refused (M); no higher number run, and whether it counts a subagent's own is open | At most the number at once: at 2, of four asked at once never more than two ran (S, 1.6.0: scenario "a task that allows two subagents never runs three at the same time"); a start above the number is denied with the reason, and the agent can start it again later (M, 1.6.0) |
| A subagent starting its own | Porelo sets a depth of 1, which holds on the CLI (M); not run again through the adapter | Porelo sets a depth of 1 (R); not run through the adapter | Not through the tool: a subagent does not have it (M, 1.10.0) | **Not stopped:** no setting measured holds (M) | Denied by the hook (R) |
| Workflows | Off: the tool is denied (M) | Not looked for by name; asked for a second way to a subagent, it found none (M) | None named in its help (R) | Not looked for by name; asked for a second way to a subagent, it found none (M) | Not offered unattended (M), and the hook names it; not asked at a terminal |
| Skills | Off: the tool is denied (M) | Off: `skills.enabled: false` (M, one run, no scenario) | Off: `--no-skills` (M, one run, no scenario) | **Hidden only:** left out of its instructions (M, one run, no scenario) | **Not off:** nothing measured switches them off or hides them (M) |
| Reading a skill's file anyway | Possible | Possible | Possible | Possible | Possible, and it is told of them |
| Another way to a model | `claude -p` from its shell (M) | Its shell (R); `completion()` and `judge()` in eval (M) | Another `pi` from its shell (R), which is not counted | Its shell (R) | Its shell (R), which is not counted; whether `schedule` starts an agent later is open (M) |

## Web search

A search that runs at the provider works although the task's network is blocked; [what a task can reach](reach.md#web-search-runs-at-the-provider) says what that means for protection. Porelo leaves each agent's search as the agent ships it.

| | Claude Code | Oh My Pi | Pi | Codex CLI | Antigravity CLI |
|---|---|---|---|---|---|
| Where the search runs | At the provider, with `anthropic` (R) | At the provider, with `openrouter` (R, 18.12.6). It also knows search services with hosts of their own, which the block stops unless they are declared (R, 18.12.6) | It has no search of its own (R, 0.85.1) | At the provider (R) | **Open:** it has a search tool (R), and where that runs is not established |
| Switching it off | `WebSearch` under `permissions.deny` in its settings (R) | `web_search.enabled: false` in its settings (R, 18.12.6) | Nothing to switch off | `web_search = "disabled"` in its `config.toml` (R) | **Open:** no setting found |

## What is not on this page

- **Allowed and refused hosts:** run `porelo agents --verbose` for the hosts an installed agent version needs and those it is refused.
- **Repository-supplied hooks, extensions, and settings:** whether a repository can bring its own into a task has not been compared across the five agents.
