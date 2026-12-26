# containers

The server that answers a build's Docker calls: it starts the containers a project names beside the task, and nothing
else. It serves a small part of the Docker API, reads each request into a record of its own and hands only that record
to podman; no request is passed on.

- A container is this task's because its id stands in the task's records, never because of a name or a label.
- The images come from a file the task's start wrote; the project file in the workspace is never read here.
- A container has no network but one its build made for it, and that one leads nowhere outside. Each connection to one
  of its ports is carried by a program that runs in the container for that connection alone.
- Under gVisor, and in a network, a container joins the network of a holder: a second container that only sleeps and
  that no answer to the build ever names. The rule that keeps a network's containers from this host is loaded and read
  back between the start of the holder and that of the container, and without it nothing starts.
- A connection of the task comes as two sockets, one for each direction, which the server joins: the end of the client's
  bytes never ends or shortens an answer, and a client that has gone away shows at the answer's own socket.
- It depends on [supervisor](../supervisor/README.md) for the request head and for whose connections are taken, and on no
  module under `apps/`, which wire it into a task.
