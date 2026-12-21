package org.fuin.porelo.app.egress;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.fuin.porelo.runtime.container.ProbeResult;
import org.fuin.porelo.runtime.container.RunMark;
import org.fuin.porelo.runtime.container.TaskNetwork;
import org.fuin.porelo.shield.Destination;
import org.fuin.porelo.shield.EgressEnforcement;
import org.fuin.porelo.shield.EgressRules;
import org.fuin.porelo.shield.Enforced;
import org.fuin.porelo.shield.recording.RecordingEnforcement;

/** A fake live address set alongside the enforcement's call record. */
record LiveEnforcement(RecordingEnforcement recorded, Set<String> live)
        implements EgressEnforcement {
    LiveEnforcement(RecordingEnforcement recorded) {
        this(recorded, ConcurrentHashMap.newKeySet());
    }

    @Override
    public List<Requirement> requirements() {
        return recorded.requirements();
    }

    @Override
    public Prepared prepare(Path state, EgressRules rules) throws IOException {
        return recorded.prepare(state, rules);
    }

    @Override
    public Optional<Enforced> enforced(String container, RunMark run) {
        return tracked(recorded.enforced(container, run));
    }

    @Override
    public Optional<Enforced> enforced(String container) {
        return tracked(recorded.enforced(container));
    }

    private Optional<Enforced> tracked(Optional<Enforced> found) {
        return found.map(
                handle ->
                        new Enforced() {
                            @Override
                            public String container() {
                                return handle.container();
                            }

                            @Override
                            public void allow(Destination destination) {
                                handle.allow(destination);
                                live.add(destination.address());
                            }

                            @Override
                            public void withdraw(Destination destination) {
                                handle.withdraw(destination);
                                live.remove(destination.address());
                            }

                            @Override
                            public List<String> verify(EgressRules rules) {
                                return handle.verify(rules);
                            }

                            @Override
                            public List<String> verify(Path recordedRules) {
                                return handle.verify(recordedRules);
                            }
                        });
    }

    @Override
    public Path blocked(String container) {
        return recorded.blocked(container);
    }

    @Override
    public ProbeResult probe(
            String container, TaskNetwork.Target target, TaskNetwork.Listening listening) {
        return recorded.probe(container, target, listening);
    }

    @Override
    public Duration deadline() {
        return recorded.deadline();
    }
}
