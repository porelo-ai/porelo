# Credentials

Porelo keeps credentials in a vault on the host. A credential is a key or sign-in used to reach a service.

- **Model providers** serve the models your agent uses.
- **Git remotes** receive the work you approve or let an online task send.
- **Other services** can use credentials you add to the project or task.

In detail: [Credentials in detail](credentials-details.md).

## What a container gets instead

You want an agent to use a service without holding its real key. Store the key on the host with
`porelo vault put provider-a`. Porelo says what uses that entry.

The task gets a **phantom token**, a stand-in that works through Porelo's proxy. The proxy sends requests
with the real credential from the host.

### What the proxy withholds

You want to understand an answer the proxy stopped. Read the provider status named in the answer,
then use the [response filtering rules](credentials-details.md#what-the-proxy-withholds) to check it.

### What usage the proxy records

You want to see what a task used. Read `$XDG_STATE_HOME/porelo/usage/<container>.jsonl` on the host.
It lists models, token counts, tool call counts, and any reported cost.

See [usage fields and counting rules](credentials-details.md#what-usage-the-proxy-records).

## Model providers

You want to choose a model service for an agent.

1. Run `porelo agents --verbose`. It shows which providers each agent can use and its default.
   For this example, choose a provider listed for `stub`.
2. Choose one with `porelo task start --agent stub --provider <name>`.
3. Run `porelo task list` to find the task's name, then `porelo task status TASK`.
   It names the provider the task uses.

A provider describes the service's address and request format. See
[provider files](credentials-details.md#model-providers) to add one.

### The providers installed with the agent side

You want to find the credential for your chosen provider. Run `porelo agents --verbose` to see the
available pairs. The [provider table](credentials-details.md#the-providers-installed-with-the-agent-side) lists the
service addresses, credential kinds, and storage commands.

## Getting a credential in

You want to give Porelo a key or sign-in. Run these commands on the host:

- **Type or pipe a key:** `porelo vault put <name>` stores it and says what uses it.
- **Sign in:** `porelo vault login` opens the agent's login and stores its result.
- **Copy an API key:** `porelo vault import` stores the key an installed agent holds. A subscription sign-in is not copied.
- **Authorize a service:** `porelo vault authorize <name>` opens a device-code or browser flow.

For example, run `porelo vault put provider-a` and type the key at its prompt. The terminal does not
echo it. Porelo reports the stored entry and what reads it.

To store an SSH key from a file, run `porelo vault put forge-key < <your-key-file>`.
See [entry handling](credentials-details.md#getting-a-credential-in) for automation and sign-in behavior.

### A subscription granted once: GitHub Copilot

You want to use your Copilot subscription.

1. Run `porelo vault authorize github-copilot`.
2. Open the page and approve the device code shown in the terminal.
3. When starting with an agent that lists Copilot, select `--provider github-copilot` and
   `--model <a model the agent lists for Copilot>`.

Porelo stores the grant on the host. See [Copilot details](credentials-details.md#a-subscription-granted-once-github-copilot)
for the application choice and revocation.

### A service that publishes its own endpoints

You want to authorize a service that publishes its OAuth settings. OAuth is a sign-in protocol that
lets a service grant access without handing over your password.

1. Store its address with the entry:

   ```
   porelo vault put forge --type oauth-device --setting resource_url=https://mcp.example.com/mcp \
       --setting scopes="repo offline_access"
   porelo vault authorize forge
   ```

2. Complete the sign-in shown by `vault authorize`. Porelo keeps the grant in the vault.

See [endpoint discovery and registration](credentials-details.md#a-service-that-publishes-its-own-endpoints).

## A credential nothing ends

You want to find keys that have no expiry. Run `porelo vault list`.
Each such entry is a section without an `Expires` line.

If the provider gives an expiry, store it with `porelo vault put <name> --setting expires_at=<instant>`.
Use an ISO-8601 instant. See [expiry settings](credentials-details.md#a-credential-nothing-ends).

## A sign-in that ends, renewed on the host

You want to check whether Porelo renews a sign-in.

1. Run `porelo vault renew <name>`.
2. Start a new task. Its proxy renews the sign-in on the first request.
3. Run `porelo vault list`. Its `Expires` line shows the new date.

See [renewal rules](credentials-details.md#a-sign-in-that-ends-renewed-on-the-host).

## More than one credential in a task

You want a task to use another service, such as a search API.

1. Describe the service in `$XDG_DATA_HOME/porelo/destinations/<name>.yaml`:

   ```
   name: brave-search
   upstream: https://api.search.brave.com
   auth_header: X-Subscription-Token   # where the key goes
   auth_prefix: ""                     # text before it, for example "Bearer "
   # auth_query: key                   # or in the URL instead, for a service that wants ?key=
   ```

2. Run `porelo vault put search` to store the key.
3. Add `search: brave-search` under `credentials:` in the [project file](project-file.md).

The start names the credential, its host, and the task's variables. Inside the task, use them like this:

```
curl -H "X-Subscription-Token: $PORELO_TOKEN_SEARCH" "$PORELO_URL_SEARCH/res/v1/web/search?q=porelo"
```

See [destinations and task tokens](credentials-details.md#more-than-one-credential-in-a-task).

### Your forge sign-in, for reading

You want a task's agent to read at your forge, such as a ticket, with the sign-in you already have.

1. Sign in once: `porelo credentials sign-in --instance github@https://github.com/`.
2. Start the task with `--credential forge=github@https://github.com/`.

The task reads with `$PORELO_TOKEN_FORGE` at `$PORELO_URL_FORGE`; every request that would write is refused on the
host. **The task can read whatever your sign-in may read at the forge, not one ticket alone.** See
[what is lent](credentials-details.md#lending-a-signed-in-credential-for-reading).

### An MCP server outside of Porelo

You want a task's agent to use a vendor's MCP server.

1. Describe the server in `$XDG_DATA_HOME/porelo/destinations/<name>.yaml`:

   ```
   name: vendor-docs
   kind: mcp
   upstream: https://mcp.example.com/mcp   # its whole address
   auth_header: Authorization              # leave out all auth_ lines for a server without a key
   auth_prefix: "Bearer "
   ```

2. Where the server takes a key, run `porelo vault put docs` to store it.
3. Add `docs: vendor-docs` under `mcp_servers:` in the [project file](project-file.md).
4. Release what a task may call of it, by name or by pattern. Without this a task sees no tool:

   ```
   tools:
     docs:
       tools: [search]
       patterns: ["read_.*"]
   ```

The agent finds the server in its own settings, under the name `docs`. `porelo task status` names each tool the server
changed while the task ran.

**Under `credentials:`, or over stdio, a server's tools and calls are not read.** See
[what the gateway reads](credentials-details.md#an-mcp-server-outside-of-porelo).

## A credential that buys its token

You want to use a service that hands out access tokens for a client ID and secret.
Store the secret with these settings:

```
porelo vault put orders-api --type client-credentials \
  --setting token_url=https://auth.example.com/token \
  --setting client_id=porelo-ci \
  --setting scopes=orders.read
# optionally: --setting audience=https://orders.example.com
```

Name the entry with a destination as above. Porelo obtains the access token on the host.
See [token purchases](credentials-details.md#a-credential-that-buys-its-token).

## What this machine connects out with

You want the host to use a particular SSH key when it connects to a git remote.

1. Run `porelo credentials keys`. It lists key files and public identities in your SSH agent.
2. Declare the identity with
   `porelo credentials declare --id forge-agent --instance git@ssh://forge.example/ --holder PERSON --kind ssh-key --source agent --location SHA256:PUBLIC_FINGERPRINT`.
   The instance is asked whose the key is; one that cannot say leaves the record `not confirmed`.
3. Run `porelo credentials check git@forge.example:acme/x.git`. It shows which credential would be used
   and whether it can read the repository.

See [credential selection](credentials-details.md#what-this-machine-connects-out-with) for other sources
and for trying a push before keeping the choice.

### Signing in at a forge instead of pasting a token

You want the host to act as you at a forge without making a token in the forge's page and pasting it.
Run `porelo credentials sign-in --instance forge@https://forge.example/`. Porelo shows a code and an address, or
only an address: you decide in any browser, and the token goes into the vault as your credential, confirmed by the
instance itself. Give `--id` to name it; without it the credential is called `<login>-<host>`.

An adapter that does not serve a sign-in is refused by name, and the way left is the paste of
`porelo credentials declare`. See [A credential made by signing in](credentials-details.md#a-credential-made-by-signing-in).

### A program reading a private repository

You want a program to clone a private HTTPS repository with this account's credential.
Give git the address through Porelo's credential helper:

```
GIT_TERMINAL_PROMPT=0 git -c credential.useHttpPath=true \
    -c 'credential.https://forge.example/acme/p.git.helper=!/usr/bin/porelo vault credential --for https://forge.example/acme/p.git' \
    clone https://forge.example/acme/p.git
```

Git receives the token through its pipe and clones the repository. See
[helper scope and failures](credentials-details.md#a-program-reading-a-private-repository).

### A private package repository

You want a build in a task to read your company's package repository. Record the credential at the address of
its manager, `porelo credentials declare --id corp-nexus --instance packages@https://nexus.corp.example/
--holder PERSON --kind basic --account builder`, with the password on standard input. One credential
without a path answers every repository below that address, and a longer path wins. List the repositories
in the project's `tool_repositories`; a task reads each through its repository broker, which adds the
credential on the host.

See [package repository credentials](credentials-details.md#a-package-repositorys-credential-is-a-record-at-its-address-and-path).

## An authority of your own

You want Porelo to trust certificates signed by your organization's certificate authority.

1. Put the authority's public PEM certificates in `$XDG_CONFIG_HOME/porelo/ca-certificates.pem`.
   Porelo's host clients and git use them alongside their built-in authorities.
2. To give tasks that trust too, put the public certificates in
   `$XDG_CONFIG_HOME/porelo/task-ca-certificates.pem`.
3. Run `chmod 600 $XDG_CONFIG_HOME/porelo/task-ca-certificates.pem`, then create a new task.
   It gets its own copy of the certificates.

See [certificate validation and task trust](credentials-details.md#an-authority-of-your-own).

## Working from another machine

You want to store a credential while connected from another computer.

1. Connect to the host over SSH.
2. Store the key at the host's terminal prompt:

```
ssh node
porelo vault put provider-a     # asks at the terminal, and does not echo
```

The terminal does not echo the key. Porelo stores it in that host's vault.

A vault you opened with `porelo host unlock` stays open when Porelo is updated or its daemon restarts there. It shuts
when you run `porelo vault lock` or `porelo vault clear` on the host, or when the host reboots.

See [remote access and safe review](credentials-details.md#working-from-another-machine).

### A login from a laptop

You want to authorize a service using your laptop's browser.

1. Run `porelo vault authorize <name>` on the host. It prints the authorization URL.
2. For a login that redirects to a local port, open the printed forward:
   `ssh -L <port>:127.0.0.1:<port> <this machine>`.
3. Open the URL in your browser and approve the sign-in. The token goes straight to the host.

See [forwarding details](credentials-details.md#a-login-from-a-laptop).

## The vault's keyslots

You want to see which devices can open the vault. Run `porelo vault devices`.
It lists each slot and the protection its device declares:

```
ID                                     KIND         NAME                 WHAT IT IS WORTH
passphrase                             passphrase   passphrase           typed by a person, stored nowhere
b0ab092b-2d16-4f3d-8343-6bf8f9821cb4   device       the GUI laptop       any process running as you can ask for it

Remove one with: porelo vault revoke <id>
```

Use `porelo vault revoke <id>` to remove a device's access.
See [keyslot protection](credentials-details.md#the-vaults-keyslots).

### How a host share is derived

You want to check that another client derives the same host share as Porelo.
Compare its result with this vector. The key belongs only to this example.

```
key seed       000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f
public blob    0000000b7373682d656432353531390000002003a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b8
host           SHA256:uNiVztksCsDhcc0u9e8BujQXVUpKZIDTMczCvj3tD2s
login          builder
signed data    5353485349470000000c706f72656c6f2d7661756c7400000000000000067368613531320000004036cf1f788a6a3b380949fa3701cee14fd226413ff3e67937acc3ef65b730ea44a8ded47c8f49cbc18bd770cc0ec615d8bd73bacd56a92cc96faf2602671a7d95
signature blob 53534853494700000001000000330000000b7373682d656432353531390000002003a107bff3ce10be1d70dd18e74bc09967e4d6309ba50d5f1ddc8664125531b80000000c706f72656c6f2d7661756c740000000000000006736861353132000000530000000b7373682d65643235353139000000404727d4497aa83f483deec835366b10e242bb4cf6a83f47e1a6fde736bedfb8a2477fc0ace6b453af545df15b2d9ecc1d302b2c018d5756ac61acb27cad5fa80a
share          f894c8fd19308ab206813eb64af1b821653623f006e6a4b95e3bd3d5d8843828
```

The [derivation and host protocol](credentials-details.md#how-a-host-share-is-derived) define each field.

## Choose a credential for a project's reviews

You want one project's reviews to use a particular credential. Set `reviews.adapter` and `reviews.address`
in its project file, and set `reviews.credential` to the declared credential id. Porelo checks that credential
against the operation, instance, holder and account before reading its secret. Leave the id out to let the need
choose; a missing credential or an equally narrow pair is refused by name.

See [credential selection](credentials-details.md#a-credential-is-found-by-what-a-use-needs).
