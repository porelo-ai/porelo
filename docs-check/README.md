# docs-check - `porelo-docs-check`

The tests that read this tree's pages - `doc/`, the READMEs, `AGENTS.md` - and hold them to what the code says. It
holds no main code, is not published, and runs in every build; `./mvnw -B -s settings.xml -pl docs-check -am test`
runs it alone, and the profile `documents` skips every other module's tests.

- **`PagesReadHereTest`** fails when a test source outside this module names a page of the tree and is not listed
  there with the reason it may - most name a file of a repository the test makes for itself.
- The others each read one page: the commands, the decisions, reach, rights, the drawings, the project file's
  examples, the review profile, the Maven executions the documents name, the task and mailbox guides, the OpenSSH
  floor and the package key's fingerprint.
