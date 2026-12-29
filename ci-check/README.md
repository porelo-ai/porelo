# ci-check - `porelo-ci-check`

Tests of what the CI workflows and their helper scripts do, read from the tree's `.github` folder, and of how the
tool modules are placed in the reactor. It holds no main code, is not published, and is built only with `-Ptools`.

- **`PublishPackagesTest`** runs the scripts that upload the packages against a stand-in for the channel: both
  architectures in one version, a release that broke off finished with what is missing, and the wait for the indexes.
- **`PublishTokenTest`** runs the publishing helper's login, upload and REST call against a stand-in for `curl` and
  checks that the token reaches `curl` and nothing else.
- **`MayPublishTest`** runs the rule that stands before every upload: each check a push or a release waits for, failed,
  skipped, cancelled or missing, refuses it.
- **`TestPartsTest`** runs `UnitTestParts`, which shares the unit tests out over the CI's parts from the list
  [`test-parts`](test-parts), and fails when a module or a class of App would run in none or in two.
- **`WholeSuiteProfileTest`** fails when the profile `whole` no longer runs the tests tagged `slow`, another class is
  tagged, or a module chooses tests by tag of its own.
- **`ToolModulesTest`** fails when a tool module (`acceptance/legs`, `dist/package-check`, this one) is in the
  standard reactor or missing from the `tools` profile.
