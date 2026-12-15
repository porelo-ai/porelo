# app-task-state

What a task is while it lives, in its own package `org.fuin.porelo.app.taskstate`: the runner that acts on a task's
container (`TaskRunner`, `StartSpec`), the reservations and their claim files (`TaskReservations`, `ClaimFile`,
`ReservationQueries`, `StateScan`), the identities and the history (`TaskIdentities`, `TaskHistory`) and the text a
review shows (`ReviewText`).

- Depends on `app-base`, `app-cli`, `app-signing`, `app-mailbox` and `app-kernel` among the app modules; only the
  areas that act on tasks depend on it.
