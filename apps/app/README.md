# app

The hidden scanner worker entry runs before normal context initialization and emits only bounded profile documents.

The `porelo` command line: it assembles every area into one executable, and holds `doctor`, `setup` and the daemon
methods of the machine itself (`MachineMethods`, contract part `50-machine`). The areas' own commands live in their
modules.

- Built natively into `target/porelo`, which the packages ship.
- Its tests are those of the command line and its areas; the helpers they share are in
  [app-test-support](../app-test-support/README.md), a rule over more than one module is in
  [architecture-tests](../../architecture-tests/README.md), and a test that reads a page in
  [docs-check](../../docs-check/README.md).
