# dist-setup

The two scripts that prepare a machine, run as root where there is no Porelo and no Java yet. The setup script is kept
in parts, one for each subject, in `parts/`; the build joins them in the order of their numbers into
`target/porelo-setup.sh`, the one POSIX `sh` file that both `porelo` packages carry and Publish uploads.

- A part holds functions and their constants alone. `parts/99-main.sh` calls them, in its last line, so nothing runs
  before the whole script is read.
- What reads the script reads the joined file, never a part.
- `porelo-gvisor.sh` installs the pinned gVisor runtime and ships beside it as it is.
