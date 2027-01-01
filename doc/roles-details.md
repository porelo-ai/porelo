# Who may do what in an organization in detail

An organization is one Git repository. Write access to that repository says nothing: a fresh check walks its history and judges each file a commit changes by the key that signed the commit. Concurrent display refreshes may share an identical complete check that began after they asked; decisions still check for themselves. A change signed by the wrong key is refused on that path, and what the reader answers stays as it was.

## Role evaluation

- **Non-stacking:** roles do not stack; nobody does another role's work unless listed for it too. An owner may list themselves as an organization admin, and an organization admin who needs root on a machine lists themselves as its machine admin.
- **Trusted, unrevoked key:** a person holds a right only with the key on their card, while that card is trusted and its key is not revoked.
- **Forge vouching:** a key whose card the forge has not yet vouched for neither passes nor fails; the reader waits for the forge's word.
- **Locked project admins:** a project admin who is locked holds no admin's right in that project.
- **Client enforcement is not the boundary:** every write command in [The commands](commands.md) signs with the acting key through the ssh-agent, so a command outside the caller's roles is refused by the history rules even if the command let it through.

## Before the list

The roles start with `organization-admins.yml`:

- While `organization-admins.yml` is absent:
  - An organization's owners do an organization admin's work.
  - A machine admin or project admin may also change that level's admins.
  - An owner moves no machine pin.
- `porelo org create` files `organization-admins.yml`, naming the founder.
- `porelo org admin add` files it in an organization from before.
- Once `organization-admins.yml` stands, only the file counts, and it cannot be removed.

See [why](decisions.md#the-roles-start-with-their-list).

## The files

Each path is judged alone. A path not listed here is never read.

| File | Who may change it | What else holds |
|---|---|---|
| `owners.yml` | An owner | The first one names its signer, whom the forge must say owns the organization. It cannot be removed. An owner's backup key may only put one new key in place of the one it backs. |
| `organization-admins.yml` | An owner | A founding commit may list its founder alone. It may stand empty, and then nobody does that work until an owner lists someone. |
| `people/<login>.card` | The card's own key; an organization admin in place of a refused card or a lost key's | A change of key is handed on by the old key, or made by an organization admin or a backup that login filed, which revokes the old key. Removing a card, by its own key or an organization admin, revokes its key too. |
| `projects/<project>/card` | An organization admin | Adds the project with its first admin, names another, or removes the project, which also leaves its host. |
| `projects/<project>/members.yml` | A project admin for its developers, an organization admin for its admins | The card's admin writes the first one, naming themselves the one unlocked admin. It goes only with its project. |
| `projects/<project>/repository.yml` | A project admin | The project's address. It goes only with its project. |
| `hosts/<host>/host.yml` | An organization admin adds it, and changes its admins; a machine admin changes what it carries and their own backup key; either removes it | A new machine holds one admin and nothing else. An entry of `projects` is a project's name, the whole project, or `{name: P, repositories: [a, b]}`, some of its repositories. |
| `hosts/<host>/card` | A machine admin | An organization admin may remove it only together with `host.yml`. |

## Joining with a proposed card

### Filing or proposing

- `porelo org join` uses the card kept by `porelo identity create` and signs its commit through that person's ssh-agent.
- A person who may push `main` files the card directly.
- Otherwise Porelo tries branch `porelo-card-<login>` in the organization's repository, and forks into the person's forge account only if that branch push is refused.
- The person must be able to read the organization; a private repository gives no other way in.

### Proposal validation

A proposal is one commit adding only `people/<login>.card`, from branch `porelo-card-<login>` and opened by forge user `<login>`. It grants no person, role, project, or host: readers walk `main` alone.

`porelo org person proposals` judges each proposal through the same TreeWalk as an ordinary write:

- The card must be a first card, valid today, with no predecessor and no key held by another login.
- Both its own signature and the commit's signature must hold.
- The forge must vouch for its key.

### Accepting, declining, and staleness

- An organization admin accepts or declines; an owner does this while `organization-admins.yml` is absent.
- Both commands check the role and the acting login's trusted, unrevoked agent key on a fresh read before pushing or closing anything.
- Acceptance fast-forwards `main` to the person's unchanged commit, conditioned on the exact `main` tip judged. It adds no reader rule.
- A proposal whose parent is no longer `main`'s tip is stale; its person runs `porelo org join` again to sign on the new tip. Every acceptance makes other open proposals stale.
- Declining or withdrawing closes the pull request with a comment. Acceptance also closes it with a comment if the forge has not marked it merged.

## A project's own file

### `project.yml`

`project.yml` does not stand in the organization. It stands in the project's own repository, which the organization's address names, and only a machine reading that repository judges it:

- The newest commit that changed the file must be signed by the key of a project admin who is one now and is not locked, within their card's days.
- Another signature there, or none, leaves the file refused until an admin signs it anew with `porelo project sign`.

See [how the file reaches a machine](project-file.md#how-the-file-reaches-a-machine).

### `porelo.yml`

A repository's `porelo.yml` may be signed anew by a project admin or developer:

- **With a taken project:** `porelo project sign-repository-file PROJECT REPOSITORY` checks that the acting key is valid today among the project's keys taken on this machine. Without `--yes` the command shows [what changed since the last signed version](commands-details.md#what-is-shown-before-signing); signing needs `--yes --base REVISION`.
- **From local checkouts:** from the checkouts a person keeps of the organization's, the project's, and that repository's repositories, `porelo project sign-repository-file -C PATH --yes --base REVISION` signs the checkout's `main`, while it stands at the revision read, with no project taken; the key is checked against the signers the organization's checkout names.

## On a machine

A machine takes the organization at each follow against a pin of keys it holds:

- A commit on its files must be signed for that pin by one of its admins or a listed organization admin, and the pin then follows both. Replacing a machine admin therefore takes effect at the next follow with no step of theirs.
- An owner who is not listed moves no pin; such a change leaves the machine at `refused-state`.
- One stolen organization admin's key reaches every machine's pin, an accepted cost; [why](decisions.md#a-hosts-pin-follows-the-organization-admins-and-root-stays-with-its-machine-admins) says what it does not reach.
- Root on a machine goes to its machine admins' keys alone. How a project's member comes to an account there is `porelo-host`'s, and its `doc/ssh.md` says how.

## Who signs for a task

A project's task is certified by the key of one of the project's members, a developer as well as an admin. See [a task's own key](commands.md#task).

## Leaving an organization

### Commit order and refusals

- `porelo org leave` withdraws the caller's own card and revokes its key.
- An owner also removes their own owner entry and, when listed, their Organization Admin entry. The admin removal is signed while the person is still an owner, and the card is removed last; all commits land in one push against the state read, or none do.
- The last owner cannot leave: the refusal names other Organization Admins as possible successors, else people holding trusted cards.

### Entries left behind

- Leave does not rewrite host admins or project members, whose admin entries belong to an Organization Admin's work.
- An Organization Admin who is not an owner cannot remove their own organization-admin entry either.
- These entries stay written and grant nothing once the card's key is revoked. The answer names each remaining entry's file and role under `stillListed`, so an Organization Admin can remove it.

### Local cleanup and recovery

After the push stands, leave forgets:

- The organization's address, the kept own card, public key and card id, and the checkout settings.
- The organization's trust record, refresh files, project-file and repository-settings trust memories, cached project clones and records, host-reader cache, and identity operation receipts.

The local leave receipt survives an interruption and is removed when forgetting finishes; setup refuses changes until then. Checkouts the person keeps themselves, account-wide credentials and revocations, and the host service's own configuration stay where they are.
