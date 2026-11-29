# Why build this rather than use the project that inspired it?

The acknowledgment is in the [README](https://github.com/porelo-ai/porelo/blob/main/README.md); this is the
rest of the answer.

## Language and packaging

- **Written in Java:** the maintainer works in Java rather than Python, making fixes and enhancements easier
  to build and maintain.
- **No Python runtime:** each host role ships as one signed native binary. The package contains only files, so
  nothing has to be installed on the host before Porelo runs.
- **APT/DNF packaging:** Porelo installs with `apt` or `dnf`, under whatever policy your machines already use.

## Architecture and performance

- **Easy to add an agent:** an agent is its own binary and its own package, discovered at runtime. Nothing in
  Porelo names an agent or depends on it, and the build fails if anything starts to. Adding one—including a
  proprietary agent that will never be upstreamed—means adding a directory rather than patching Porelo.
- **Pinned, verifiable installs:** an agent CLI is fetched from a pinned URL and checked against a SHA-256
  before it is allowed to run. There is no `curl | bash` in the middle of a tool whose job is containment.
- **Fast startup:** native binaries have a 1–2 ms cold start, compared with roughly 10 ms for equivalent
  Python. Those numbers are small, but the OCI hooks fire twice per container start, so startup time sits on a
  path you notice.
