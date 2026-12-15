package org.fuin.porelo.app.kernel;

import java.nio.file.Path;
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
