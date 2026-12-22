package org.fuin.porelo.daemon;

import org.fuin.porelo.contracts.daemon.taskcontrol.AgentsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentsRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsRequest;
import org.fuin.porelo.contracts.http.Call;

/** The projects and the agents for a test that asks for neither. */
final class NoListings {

    /** Refuses both calls. */
    static final TaskListings NONE =
            new TaskListings() {
                @Override
                public ProjectsAnswer projects(final Call<ProjectsRequest> call) {
                    throw new UnsupportedOperationException("this test asks for no projects");
                }

                @Override
                public AgentsAnswer agents(final Call<AgentsRequest> call) {
                    throw new UnsupportedOperationException("this test asks for no agents");
                }
            };

    private NoListings() {}
}
