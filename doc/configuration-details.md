# Account settings in detail

Technical specification for `$XDG_CONFIG_HOME/porelo/config.yml` and `/etc/porelo-host/host.yml`.

## Reading and reload behavior

- **Place**: `$XDG_CONFIG_HOME/porelo/config.yml` on Linux and macOS, `%APPDATA%\porelo\config.yml` on Windows.
- **Missing file**: every setting takes its default.
- **`porelod`**: reads the file once at startup so every limit it keeps stays fixed while it runs. A change
  takes effect for the daemon and the tasks and helpers it starts after `systemctl --user restart porelod`.
- **`porelo` CLI**: reads the file anew each time a command runs.

## Validation and refusal rules

- **Unknown keys and bad values**: an unknown key, a key written twice, or a bad value stops `porelod` at
  startup—and stops any command that reads the setting—naming the key.
- **Time-limit factors**: decimals from 0.1 to 100 with at most two digits after the dot. See
  [Time limits](limits.md) for what each factor scales and how it travels to every program and client.
- **Day counts**: whole numbers from 1 to 3650 representing a person's decision; no time-limit factor
  multiplies them.
- **Host certificate cap**: a task started on a host is certified for `task.certificate_days` only up to that
  host's own [`certificate_days`](#the-hosts-settings); a longer certificate is refused there.
- **Plain decimal numbers**: every number must be written as a plain decimal, such as `30` or `1.5`. YAML's
  other numeric forms—such as `010`, `0x1E`, `1_0`, or `1:30`—are refused by their key.

## Sign-in clients

`porelo credentials sign-in` signs in at a forge instance as an app that is registered there. At github.com Porelo's
adapter ships an app of its own; at any other instance an administrator registers an app once. A client id entered
here, keyed by the instance's address with its closing `/`, is the one signed in as, at github.com too, where it
takes the place of the shipped app (`"https://github.com/"`):

```yaml
sign_in:
  clients:
    "https://git.example.org/": the-registered-client-id
```

| Key | Default | What it sets |
|---|---|---|
| `sign_in.clients` | none | The client id of the app registered at each instance, by its address |

An address that is no instance address, a client id that holds a space or a control character, or an address written
twice stops the command that reads it, naming the key.

## Checkouts made by Porelo

`checkouts.dir` is an absolute path. A start with `--source` and `--checkout NAME`, or the same from the window, makes
the checkout there unless it names a folder of its own. The default folder is made when it is first needed; another
one has to be there.

## The host's settings

A host running `porelo-host` has its own settings in `/etc/porelo-host/host.yml`, owned by root and readable
by everyone. The host's Ansible collection writes the file from its inventory on every setup and removes it
when the host is taken down. Both `porelo-host` and the host's check of a task certificate read it; a person's
account file never reaches them.

```yaml
limits: services=1.0,machines=1.0,polling=1.0,retries=1.0
certificate_days: 7
lent_token_days: 1
fetch_gigabytes: 10
```

| Key | Default | What it sets |
|---|---|---|
| `limits` | all four 1.0 | The host's four factors as one [limits line](limits.md#the-limits-line) |
| `certificate_days` | 7 | The longest a task certificate may hold on this host; a person's `task.certificate_days` above it is refused at start, and a task started uncertified holds as long |
| `lent_token_days` | 1 | How long `porelo-host` keeps a forge token it lent |
| `fetch_gigabytes` | 10 | The most GB (1,000,000,000 bytes each) one fetch of one repository from the central forge may bring; a larger one is ended |

- **Defaults**: a missing file or an omitted key uses its default.
- **The size of a fetch**: it holds for every fetch and clone from the central forge, each repository for itself: a
  landing, a follow, the look for unpushed commits before a repository is taken off or a project removed,
  `porelo-host project check-central`, and the copy the project file is read from. Git keeps what it receives in one
  pack; the pack and its index may each grow to the size. A fetch that meets it is ended, what it brought is deleted,
  and the refusal (69) names the repository, the size and the key. With a larger value the next try takes the
  repository.
- **The refs of a fetch**: a host takes at most 500,000 refs from one repository at the central forge. A landing counts
  branches and tags, the looks for unpushed commits count every ref. One with more is refused (69) by name before
  anything is made of it, and no setting changes the number.
- **Validation and refusal**: a number of days is whole, from 1 to 3650, and the GB of a fetch are whole, from 1 to
  1000, each written as a plain decimal. Any other
  value (including YAML forms such as `010`, `0x1E`, `1_0`, or `1:30`), an unknown key, a key written twice,
  or a file that is not a YAML mapping stops `porelo-host` with exit code 69, naming the file and the key,
  before it does anything.
