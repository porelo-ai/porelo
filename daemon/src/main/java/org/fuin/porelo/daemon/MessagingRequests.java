package org.fuin.porelo.daemon;

import java.util.List;
import org.fuin.porelo.app.messaging.AdmitMachineRequest;
import org.fuin.porelo.app.messaging.DismissMachineRequest;
import org.fuin.porelo.app.messaging.HeldRequest;
import org.fuin.porelo.app.messaging.JoinMessagesRequest;
import org.fuin.porelo.app.messaging.MessageMembersRequest;
import org.fuin.porelo.app.messaging.ModerateRequest;
import org.fuin.porelo.app.messaging.PeersRequest;
import org.fuin.porelo.app.messaging.ReadHeldRequest;
import org.fuin.porelo.app.messaging.ReleaseRequest;
import org.fuin.porelo.app.messaging.RemoveMessageMemberRequest;
import org.fuin.porelo.app.messaging.RoomMembersPageRequest;
import org.fuin.porelo.app.messaging.RoomMembersRequest;
import org.fuin.porelo.app.messaging.SayRequest;
import org.fuin.porelo.app.messaging.SetUpMessagesRequest;
import org.fuin.porelo.app.messaging.TellRequest;
import org.fuin.porelo.daemon.TypedMethods.RequestType;

/** The requests of the contract part 45-messaging, each with its record and reading. */
final class MessagingRequests {

    static final RequestType<NoRequest> MESSAGE_KEY = NoRequest.type("MessageKey");
    static final RequestType<PeersRequest> PEERS =
            new RequestType<>("Peers", PeersRequest.class, PeersRequest::from);
    static final RequestType<NoRequest> TALK = NoRequest.type("Talk");
    static final RequestType<HeldRequest> HELD =
            new RequestType<>("Held", HeldRequest.class, HeldRequest::from);
    static final RequestType<SayRequest> SAY =
            new RequestType<>("Say", SayRequest.class, SayRequest::from);
    static final RequestType<TellRequest> TELL =
            new RequestType<>("Tell", TellRequest.class, TellRequest::from);
    static final RequestType<ReadHeldRequest> READ_HELD =
            new RequestType<>("ReadHeld", ReadHeldRequest.class, ReadHeldRequest::from);
    static final RequestType<ReleaseRequest> RELEASE =
            new RequestType<>("Release", ReleaseRequest.class, ReleaseRequest::from);
    static final RequestType<ModerateRequest> MODERATE =
            new RequestType<>("Moderate", ModerateRequest.class, ModerateRequest::from);
    static final RequestType<SetUpMessagesRequest> SET_UP_MESSAGES =
            new RequestType<>(
                    "SetUpMessages", SetUpMessagesRequest.class, SetUpMessagesRequest::from);
    static final RequestType<JoinMessagesRequest> JOIN_MESSAGES =
            new RequestType<>("JoinMessages", JoinMessagesRequest.class, JoinMessagesRequest::from);
    static final RequestType<AdmitMachineRequest> ADMIT_MACHINE =
            new RequestType<>("AdmitMachine", AdmitMachineRequest.class, AdmitMachineRequest::from);
    static final RequestType<DismissMachineRequest> DISMISS_MACHINE =
            new RequestType<>(
                    "DismissMachine", DismissMachineRequest.class, DismissMachineRequest::from);
    static final RequestType<MessageMembersRequest> MESSAGE_MEMBERS =
            new RequestType<>(
                    "MessageMembers", MessageMembersRequest.class, MessageMembersRequest::from);
    static final RequestType<RoomMembersRequest> ROOM_MEMBERS =
            new RequestType<>("RoomMembers", RoomMembersRequest.class, RoomMembersRequest::from);
    static final RequestType<RoomMembersPageRequest> ROOM_MEMBERS_PAGE =
            new RequestType<>(
                    "RoomMembersPage", RoomMembersPageRequest.class, RoomMembersPageRequest::from);
    static final RequestType<RemoveMessageMemberRequest> REMOVE_MESSAGE_MEMBER =
            new RequestType<>(
                    "RemoveMessageMember",
                    RemoveMessageMemberRequest.class,
                    RemoveMessageMemberRequest::from);

    /** Every method of the part, in the contract's order. */
    static final List<RequestType<?>> ALL =
            List.of(
                    MESSAGE_KEY,
                    PEERS,
                    TALK,
                    HELD,
                    SAY,
                    TELL,
                    READ_HELD,
                    RELEASE,
                    MODERATE,
                    SET_UP_MESSAGES,
                    JOIN_MESSAGES,
                    ADMIT_MACHINE,
                    DISMISS_MACHINE,
                    MESSAGE_MEMBERS,
                    ROOM_MEMBERS,
                    ROOM_MEMBERS_PAGE,
                    REMOVE_MESSAGE_MEMBER);

    private MessagingRequests() {}
}
