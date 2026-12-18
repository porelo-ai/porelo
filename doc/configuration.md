# Account settings

Settings that belong to your user account rather than to a single project live in
`$XDG_CONFIG_HOME/porelo/config.yml`. Without that file, Porelo uses every default value.

In detail: [Account settings in detail](configuration-details.md).

## Changing a setting for your account

You want to adjust timeouts or lifetimes for your account—for example, giving slow networks more time or
keeping recorded sessions longer.

Here is `$XDG_CONFIG_HOME/porelo/config.yml` with all default values:

```yaml
limits:
  services: 1.0
  machines: 1.0
  polling: 1.0
  retries: 1.0
task:
  certificate_days: 7
identity:
  card_days: 30
  renew_notice_days: 7
messages:
  asked_about_days: 7
records:
  kept_days: 30
checkouts:
  dir: /home/you/porelo-checkouts
```

To apply a change:

1. Create or edit `$XDG_CONFIG_HOME/porelo/config.yml` and set the keys you want to change. You can leave out
   any key whose default you want to keep.
2. Restart the daemon (`porelod`) so it—and the tasks and helpers it starts—picks up the new values:

    ```sh
    systemctl --user restart porelod
    ```

3. Run `porelo` commands as usual. Each `porelo` command reads the file automatically every time it runs.

## What each setting controls

You want to choose which key to change.

- **Slow network or slow machine:** raise the factors under `limits:` (decimals from 0.1 to 100). See
  [Time limits](limits.md) for what each factor scales.
- **Task and card lifetimes:** set `task.certificate_days`, `identity.card_days`, or
  `identity.renew_notice_days` to a whole number of days (from 1 to 3650).
- **Messages and terminal recordings:** set `messages.asked_about_days` or `records.kept_days` to a whole
  number of days (from 1 to 3650).

| Key | Default | What it sets |
|---|---|---|
| `limits.services` | 1.0 | Factor for limits that wait for an answer from outside |
| `limits.machines` | 1.0 | Factor for limits that wait for a program, container, or machine |
| `limits.polling` | 1.0 | Factor for how long until something is looked at again |
| `limits.retries` | 1.0 | Factor for how often and after what pause a failed step is tried again |
| `task.certificate_days` | 7 | How long your certification of a task holds (capped by a host's own limit) |
| `identity.card_days` | 30 | How long a card holds from the day it is made |
| `identity.renew_notice_days` | 7 | How many days before its end a card is shown as due |
| `messages.asked_about_days` | 7 | How long a sent message is asked about |
| `records.kept_days` | 30 | How many days a task's recorded terminal session is read back; older ones count as gone |
| `checkouts.dir` | `porelo-checkouts` in your home | The folder a new checkout of several repositories is made in when its start names none |
| `sign_in.clients` | none | The client id of the app registered at a forge instance, by the instance's address, for `porelo credentials sign-in` |
