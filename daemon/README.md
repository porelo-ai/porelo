# daemon

`porelod`, the daemon an interface talks to over its socket; each area answers its calls here through its `<Area>Methods`, which implement the server interfaces generated from the daemon's contracts in [porelo-contracts](https://github.com/porelo-ai/porelo-contracts). It serves them as `POST /<contract>/<call>` over HTTP/1.1 on its Unix socket, and `GET /openapi` answers the document that names them. Built natively into `target/porelod`.
