# app-signing

The signature checks the areas share, in its own package `org.fuin.porelo.app.signing`: the allowed signers, the
revocations, a commit's signer, the pinned host key and the signing shim a task's commits go through.

- Depends on `app-kernel` only among the app modules; the areas that check a signature depend on it.
