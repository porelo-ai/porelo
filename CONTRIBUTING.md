# Contributing

Changes to Porelo follow the project's guide: how an issue is written, how a change is proposed and reviewed, and what
a commit carries. It is one page for every Porelo repository:
[Contributing to Porelo](https://porelo-ai.github.io/porelo-project/contributing/).

## In this repository

- **Building and testing:** [doc/build.md](doc/build.md). It needs JDK 25, the pinned GraalVM.
  `./mvnw -B -Pwhole,tools verify` builds the whole reactor with every module's unit tests (without `-Pwhole` the tests
  tagged `slow` are left out; without `-Ptools` the build helpers are left out), the local full run before a hand-over,
  and `./mvnw -B -pl docs-check -am test` checks the documents.
- **The acceptance suite** runs from here against a machine with rootless podman, reached over ssh: a local VM, or a
  machine the Build rents for each leg. See [acceptance/README.md](acceptance/README.md).
- **Requirements** are in the repository's [GitHub Issues](https://github.com/porelo-ai/porelo/issues).
