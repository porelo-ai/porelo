# app-base

The shared ground of the command line's and the daemon's areas: the context and the records every area uses, in its
own package `org.fuin.porelo.app.base`. It holds no area of its own.

- Depends on no area, only on `app-kernel`, which holds the paths (`PoreloPaths`), and `app-account`; every area
  depends on it. Its contract part is `10-common`.
