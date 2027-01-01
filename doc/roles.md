# Who may do what in an organization

An organization is a shared Git repository where every member holds a signed identity card and a signing key. Write access to that repository does not grant permission by itself: Porelo checks who signed each commit and ignores any change signed by the wrong key.

In detail: [Who may do what in an organization in detail](roles-details.md).

## The roles

You want to see what each role in an organization can do.

| Role | Where it is written | What it answers for |
|---|---|---|
| Owner | `owners.yml` | Owners and organization admins. |
| Organization admin | `organization-admins.yml` | Cards, a project's card, machines, and the admins of projects and machines. |
| Machine admin | `hosts/<host>/host.yml`, `admins` | One machine: its card, what it carries, taking Porelo off it. |
| Project admin | `projects/<project>/members.yml`, role `admin` | One project: its developers, its repositories and their address, its `project.yml`. |
| Developer | `projects/<project>/members.yml`, role `developer` | Works in one project. |

Three everyday rules hold for every role:

- **Roles do not stack.** Holding one role never grants another role's rights unless you are listed for that role too. For example, an owner lists themselves as an organization admin to manage cards or projects, and an organization admin lists themselves as a machine admin to get root on a machine.
- **Your trusted card key acts for you.** You hold a role only while your card is trusted, its key is not revoked, and the forge vouches for it.
- **Locked project admins cannot act as admins.** A locked project admin holds no admin rights in that project.

## Joining an organization

You want to add your identity card to an organization.

1. Create your identity card if you do not have one yet with `porelo identity create`.
2. Run `porelo org join`:

```text
$ porelo org join
proposed
https://forge.example.org/acme/org/pull/1
```

If you can push directly to the organization's `main` branch, Porelo files your card right away and prints `filed`. Otherwise it opens a pull request for an organization admin to review.

You want to review and accept someone's join request as an organization admin.

1. List the open card proposals:

```text
$ porelo org person proposals
alice: ready https://forge.example.org/acme/org/pull/1
```

2. Accept a ready proposal, or decline it:

```text
$ porelo org person accept alice
accepted
https://forge.example.org/acme/org/pull/1
```

Use `porelo org person decline LOGIN` to decline a proposal instead, or `porelo org join --withdraw` to withdraw your own.

## Use a further computer

You want to work on another computer as the same person. You use one key on all of your computers.

1. Copy the KeePassXC database that holds your key to the new computer, and open it there with its SSH agent integration
   switched on.
2. Point Porelo at the organization:

```text
$ porelo setup --organization git@example.org:acme/organization.git
This machine's organization: acme
Acting here as alice
```

Nobody has to confirm it, and your first computer keeps everything. If it says that no key in your agent has a card
there, open the database and run the command again.

A card you renew on one computer is taken over on the others by `porelo identity show`.
In detail: [`identity create`](commands-details.md#identity-create).

## A computer is lost

You want to keep whoever has your computer from acting as you.

- **You still have your key on another computer:** change it there with
  `porelo identity rotate --keepassxc DATABASE`. From then on the old key counts for nothing new. On each further
  computer, open the database of the new key and run `porelo setup --organization ADDRESS` again.
- **Your key is gone for good:** on a computer pointed at the organization, run
  `porelo identity revoke --lost --login LOGIN --keepassxc DATABASE`. It makes a card with a new key, which counts once an
  organization admin accepts it. The command says who may, and in which order to go on.

In detail: [`identity revoke`](commands-details.md#identity-revoke).

## Signing a project or repository file

You want to sign a project's `project.yml` again after another edit left it refused. Only a current, unlocked project admin can sign `project.yml`.

1. Read what changed in the file since it was last signed:

```text
$ porelo project sign demo
Project: demo
Revision: <revision>
State: refused: ...
Signed by: ...
Compared with the last signed version, <signed revision>:
@@ line 12 @@
   egress:
     domains:
       - registry.example.org
-      - old.example.org
+      - new.example.org
Having read it: porelo project sign demo --yes --base <revision>
```

- A line with `-` was taken out, a line with `+` was added. A terminal shows them in red and green.
- A character you could not see is shown by its number, such as `<U+200B>`.
- To read the whole file, add `--full`. Where no signed version is there to compare with, you get the whole file at once.

2. After reading it, run the printed command with `--yes --base REVISION` to sign it. You sign the whole file.

You want to sign a repository's `porelo.yml` as a project admin or developer.

- **From a project taken on this machine:** run `porelo project sign-repository-file PROJECT REPOSITORY` to read what changed, then add `--yes --base REVISION` to sign it.
- **From your own checkouts:** run `porelo project sign-repository-file -C PATH` to read what changed, then add `--yes --base REVISION` to sign the checkout's `main`.

In detail: [`project sign`](commands-details.md#project-sign).

## Leaving an organization

You want to leave an organization and remove it from your machine.

```text
$ porelo org leave
Left https://forge.example.org/acme/org as alice; organization forgotten on this machine.
Still listed: projects/demo/members.yml (developer); ask an organization admin to remove the entry.
```

What leaving does:

- **Withdraws your card and revokes its key.** If you are an owner, it also removes your owner entry and your organization admin entry when you are listed.
- **Leaves host and project lists untouched.** Any host admin, project admin, developer, or non-owner organization admin entries stay in the files, grant nothing once your key is revoked, and are printed so an organization admin can clean them up.
- **Forgets the organization on this machine.** Your own checkouts, account-wide credentials and revocations, and any host service configuration stay where they are.

## Tasks, machines, and commands

You want to know who signs for a task, who gets root on a machine, and which command makes each change.

- **Certifying a task:** any project member — a developer as well as an admin — certifies a task with their key. See [a task's own key](commands.md#task).
- **Root on a machine:** only a machine's listed machine admins get root access on it. How a project member gets an account on a machine is in `porelo-host`'s `doc/ssh.md`.
- **Every write command:** [The commands](commands.md) list who may run each write command. Every command signs with your key through your ssh-agent, so any change outside your roles is refused.
