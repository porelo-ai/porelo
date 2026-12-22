package org.fuin.porelo.daemon;

import java.io.IOException;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.AgentsRequest;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsAnswer;
import org.fuin.porelo.contracts.daemon.taskcontrol.ProjectsRequest;
import org.fuin.porelo.contracts.http.Call;

/**
 * The two calls of the TaskControl contract that other areas answer: the projects and the agents
 * this machine knows.
 */
interface TaskListings {

    /**
     * Answers {@code Projects}.
     *
     * @param call The call.
     * @return Every project this machine knows.
     * @throws IOException When it cannot be read.
     */
    ProjectsAnswer projects(Call<ProjectsRequest> call) throws IOException;

    /**
     * Answers {@code Agents}.
     *
     * @param call The call.
     * @return The agents installed on this machine.
     * @throws IOException When it cannot be read.
     */
    AgentsAnswer agents(Call<AgentsRequest> call) throws IOException;
}
