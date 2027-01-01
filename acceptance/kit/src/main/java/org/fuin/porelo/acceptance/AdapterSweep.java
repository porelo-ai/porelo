package org.fuin.porelo.acceptance;

import java.time.Duration;
import org.fuin.porelo.machines.Ssh;

/**
 * Ends the adapters a stopped command left serving on the machine, as the scenario's account.
 *
 * <p><strong>Why the kit needs it.</strong> Porelo ends the adapters it started when it closes, and
 * a signal never reaches that close: a {@code porelo} command that {@code timeout} stopped or
 * killed leaves its adapters serving, their parent now init. Measured on a test machine: a {@code
 * porelo agents} ended by SIGTERM or SIGKILL left every adapter it had started running with parent
 * 1, and a run of the suite left dozens of them behind.
 *
 * <p><strong>Only orphans.</strong> A process qualifies when it is the account's own, its parent is
 * init, its program is an adapter in one of the two places Porelo runs adapters from, {@code
 * $XDG_DATA_HOME/porelo/adapters/<name>/adapter} and {@code
 * /usr/libexec/porelo/adapters/<name>/adapter}, and {@code serve} is one of its arguments. Its
 * program is the executable {@code /proc} names, or its first or second argument: an adapter that
 * is a script runs as its interpreter, with the script's path as the interpreter's first argument.
 * A running command's adapters have that command as their parent and the daemon's have the daemon,
 * so neither is ever touched.
 *
 * <p>Each is sent SIGTERM by its PID. The sweep then waits and checks again, up to five seconds;
 * SIGKILL goes by PID only to those that still qualified at the check right before it. Nothing is
 * ended by a name pattern, which would reach other accounts' and other runs' processes.
 */
final class AdapterSweep {

    /** How long the sweep itself may run on the machine. */
    static final Duration LIMIT = Duration.ofMinutes(1);

    /** What the sweep prints before the number of processes it ended. */
    static final String ENDED = "adapter sweep ended ";

    /**
     * Defines {@code adapter <path>}, which tells whether a path is an adapter Porelo runs, by the
     * rule {@code AdapterDirectory} finds them by: the account's directory under {@code
     * XDG_DATA_HOME} only when that is an absolute path, else {@code ~/.local/share}, and the
     * packaged one; each adapter in a directory of its own, whose name is not empty, right below.
     */
    static final String MATCHING =
            """
            d=${XDG_DATA_HOME-}; case "$d" in /*) ;; *) d=$HOME/.local/share ;; esac
            while [ "${d%/}" != "$d" ]; do d=${d%/}; done
            a="$d/porelo/adapters/"
            k=/usr/libexec/porelo/adapters/
            adapter() {
              local b r
              for b in "$a" "$k"; do
                case "$1" in "$b"*) r=${1#"$b"} ;; *) continue ;; esac
                case "$r" in */adapter) r=${r%/adapter} ;; *) continue ;; esac
                case "$r" in ''|*/*) continue ;; esac
                return 0
              done
              return 1
            }
            """;

    /** The sweep, for bash: it prints {@link #ENDED} and how many processes it ended. */
    static final String COMMAND =
            MATCHING
                    + """
            orphan() {
              [ -r "/proc/$1/cmdline" ] || return 1
              e=$(readlink "/proc/$1/exe" 2>/dev/null); e=${e% (deleted)}
              m=0; s=0; n=0
              adapter "$e" && m=1
              while IFS= read -r -d '' w; do
                n=$((n + 1))
                if [ $n -le 2 ]; then adapter "$w" && m=1; fi
                if [ $n -ge 2 ] && [ "$w" = serve ]; then s=1; fi
              done 2>/dev/null < "/proc/$1/cmdline"
              [ $m = 1 ] && [ $s = 1 ] || return 1
              # Last, since ps is the slow part and few processes come this far.
              [ "$(ps -o ppid= -p "$1" 2>/dev/null | tr -d ' ')" = 1 ]
            }
            all=$(ps -u "$(id -u)" -o pid=,ppid=) || { echo 'adapter sweep: ps failed' >&2; exit 1; }
            # One answer of ps names the candidates: asking it once for each process of an account
            # with many tasks takes longer than the sweep may.
            ids=; while read -r i parent; do [ "$parent" = 1 ] && ids="$ids $i"; done <<< "$all"
            p=; c=0
            for i in $ids; do if orphan "$i"; then p="$p $i"; c=$((c + 1)); fi; done
            if [ -n "$p" ]; then
              kill -TERM -- $p 2>/dev/null
              l=$p
              for t in $(seq 50); do
                sleep 0.1
                l=; for i in $p; do if orphan "$i"; then l="$l $i"; fi; done
                [ -z "$l" ] && break
              done
              [ -z "$l" ] || kill -KILL -- $l 2>/dev/null
            fi
            echo "adapter sweep ended $c"
            """;

    private AdapterSweep() {
        throw new UnsupportedOperationException("Utility class");
    }

    /**
     * Says what a sweep did, as a line for the scenario's log.
     *
     * @param output What the sweep wrote and exited with.
     * @return How many processes it ended, or why it failed.
     */
    static String report(Ssh.Output output) {
        if (output.status() == 0) {
            for (final String line : output.out().lines().toList()) {
                if (line.startsWith(ENDED)) {
                    return line.strip() + " adapter processes";
                }
            }
        }
        return "adapter sweep failed with " + output.status() + ": " + output.all().strip();
    }
}
