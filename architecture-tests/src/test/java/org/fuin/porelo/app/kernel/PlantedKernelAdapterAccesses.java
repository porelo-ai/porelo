package org.fuin.porelo.app.kernel;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import org.fuin.porelo.agent.api.AgentDirectory;
import org.fuin.porelo.wire.adapter.AdapterDirectory;

/** Independent bytecode probes for the packaged-path exception; imported, never executed. */
public final class PlantedKernelAdapterAccesses {

    private PlantedKernelAdapterAccesses() {}

    /** Reads only the shared packaged path. */
    public static final class PackagedRead {

        private PackagedRead() {}

        /** Returns the packaged adapters' location. */
        public static Path path() {
            return AdapterDirectory.PACKAGED;
        }
    }

    /** Asks where the packaged adapters lie. */
    public static final class PackagedCall {

        private PackagedCall() {}

        /** Returns the packaged adapters' location. */
        public static Path path() {
            return AdapterDirectory.packaged();
        }
    }

    /** Asks where the account's own adapters lie. */
    public static final class OwnCall {

        private OwnCall() {}

        /** Returns their location. */
        public static Path path(final Path dataHome) {
            return AdapterDirectory.own(dataHome);
        }
    }

    /** Looks for adapters, which starts what it finds. */
    public static final class Discovery {

        private Discovery() {}

        /** Returns what it found. */
        public static List<?> found(final Path dataHome) {
            return AdapterDirectory.standard(dataHome).all(Duration.ofSeconds(1));
        }
    }

    /** Uses the directory's type as well as reading the permitted field. */
    public static final class TypeUse {

        private TypeUse() {}

        /** Returns the directory's type. */
        public static Class<?> type() {
            return AdapterDirectory.class;
        }

        /** A permitted read must not exempt another dependency of this class. */
        public static Path path() {
            return AdapterDirectory.PACKAGED;
        }
    }

    /** Constructs a finder. */
    public static final class Construction {

        private Construction() {}

        /** Returns a newly constructed finder without declaring its type. */
        public static Object directory() {
            return new AdapterDirectory(List.of());
        }
    }

    /** Calls a finder factory. */
    public static final class Call {

        private Call() {}

        /** Returns a finder without declaring its type. */
        public static Object directory(final Path dataHome) {
            return AdapterDirectory.standard(dataHome);
        }
    }

    /** Names the agent API's wrapper around the adapter finder. */
    public static final class AgentTypeUse {

        private AgentTypeUse() {}

        /** Returns the wrapper's type. */
        public static Class<?> type() {
            return AgentDirectory.class;
        }
    }
}
