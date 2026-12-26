# dist-client

Builds the `porelo-client` `.deb` and `.rpm`: the program of [`client`](../../client/README.md), its bill of materials
and the notices of the code compiled into it, which that module makes beside the program. It builds no executable
itself. Porelo's own packages require this one in the same version.

- Built with `-Pdist`; both packages land in `target/`. See [building](../../doc/build.md).
