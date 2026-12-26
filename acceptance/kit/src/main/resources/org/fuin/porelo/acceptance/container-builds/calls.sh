# Sourced in a task: runs the two builds, and makes by itself the few calls a scenario needs without a build.
folder=/opt/container-builds
api="http://${DOCKER_HOST#tcp://}"

# build NAME ARGUMENT... runs Maven in a copy of the build, without the network: the image holds all it loads.
build() {
    name=$1
    shift
    work=$(mktemp -d) && cp -r "$folder/$name/." "$work" && cd "$work" || return
    mvn -B -ntp -o -Dmaven.repo.local="$folder/m2" "$@" >"$work.log" 2>&1
    echo "the build ended with $?"
    cmp pom.xml "$folder/$name/pom.xml" && echo "its build file is unedited"
    grep -m 3 'Porelo: ' "$work.log"
    grep -E 'Tests run:|answered at|was started' "$work.log"
    tail -n 40 "$work.log"
}

# call METHOD PATH [JSON]
call() { curl -sS --max-time 60 -X "$1" -H 'Content-Type: application/json' ${3:+-d "$3"} "$api$2"; }

# The id in an answer, or the answer itself where it has none.
id_of() { python3 -c 'import json,sys; said = json.load(sys.stdin); print(said["Id"]) if "Id" in said else sys.exit("refused: %s" % said)'; }

# make NAME SCRIPT [NAME=VALUE] makes a container of the database's image that runs a script and has port 8000.
make() {
    call POST "/containers/create?name=$1" "$(python3 -c '
import json, sys
print(json.dumps({"Image": "postgres:16-alpine", "Entrypoint": ["sh", "-c"], "Cmd": [sys.argv[1]], "Env": sys.argv[2:],
                  "ExposedPorts": {"8000/tcp": {}}, "HostConfig": {"PortBindings": {"8000/tcp": [{"HostPort": "0"}]}}}))' \
        "$2" ${3:+"$3"})" | id_of
}

# make_in NETWORK NAME ALIAS SCRIPT makes one in a network of the build, without a port.
make_in() {
    call POST "/containers/create?name=$2" "$(python3 -c '
import json, sys
print(json.dumps({"Image": "postgres:16-alpine", "Entrypoint": ["sh", "-c"], "Cmd": [sys.argv[3]],
                  "HostConfig": {"NetworkMode": sys.argv[1]},
                  "NetworkingConfig": {"EndpointsConfig": {sys.argv[1]: {"Aliases": [sys.argv[2]]}}}}))' \
        "$1" "$3" "$4")" | id_of
}

# compose ARGUMENT... runs docker compose by itself: the image has no docker command.
compose() { "$(dpkg -L docker-compose-v2 | grep '/docker-compose$')" "$@"; }

begin() { call POST "/containers/$1/start"; }

# port_of ID prints the port of the task that stands for the container's port 8000.
port_of() { call GET "/containers/$1/json" | python3 -c 'import json,sys; print(json.load(sys.stdin)["NetworkSettings"]["Ports"]["8000/tcp"][0]["HostPort"])'; }

# address_in ID NETWORK prints the address a container has in a network of the build.
address_in() { call GET "/containers/$1/json" | python3 -c 'import json,sys; print(json.load(sys.stdin)["NetworkSettings"]["Networks"][sys.argv[1]]["IPAddress"])' "$2"; }

# prepare ID SCRIPT prints the id of an exec, whose output comes without Docker's frames.
prepare() {
    call POST "/containers/$1/exec" "$(python3 -c '
import json, sys
print(json.dumps({"AttachStdout": True, "AttachStderr": True, "Tty": True, "Cmd": ["sh", "-c", sys.argv[1]]}))' "$2")" | id_of
}

# inside ID SCRIPT runs a script in a container and prints what it says.
inside() { call POST "/exec/$(prepare "$1" "$2")/start" '{"Tty":true}'; }

# put ID FOLDER sends the archive on standard input into a container's folder and prints the answer and its status.
put() { curl -sS --max-time 60 -X PUT -H 'Content-Type: application/x-tar' --data-binary @- -w ' %{http_code}\n' "$api/containers/$1/archive?path=$2"; }

# packed KIND NAME prints an archive with one entry of a kind: file, link, hardlink, device or gzip.
packed() {
    python3 -I -c '
import io, sys, tarfile
kind, name = sys.argv[1:]
with tarfile.open(fileobj=sys.stdout.buffer, mode="w|gz" if kind == "gzip" else "w|") as out:
    entry = tarfile.TarInfo(name)
    entry.uid = entry.gid = 4711
    if kind in ("file", "gzip"):
        entry.size = 6
        out.addfile(entry, io.BytesIO(b"marker"))
    else:
        entry.type = {"link": tarfile.SYMTYPE, "hardlink": tarfile.LNKTYPE, "device": tarfile.CHRTYPE}[kind]
        entry.linkname = "" if kind == "device" else "/etc/passwd"
        out.addfile(entry)' "$1" "$2"
}
