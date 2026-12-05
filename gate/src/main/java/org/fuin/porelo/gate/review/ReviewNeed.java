package org.fuin.porelo.gate.review;

import java.net.URI;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.project.ServiceInstance;
import org.jspecify.annotations.Nullable;

/** A review's credential need and the optional choice settled by its project. */
public record ReviewNeed(CredentialNeed need, @Nullable String credential) {
    /** States the operation at its exact instance and path. */
    public static ReviewNeed at(
            final ServiceInstance instance,
            final URI address,
            final String function,
            final @Nullable String account) {
        final URI origin = URI.create(instance.address());
        if (!origin.getScheme().equalsIgnoreCase(address.getScheme())
                || !origin.getRawAuthority().equalsIgnoreCase(address.getRawAuthority())) {
            throw new IllegalArgumentException("the review address is outside its instance");
        }
        final String path = address.getRawPath();
        return new ReviewNeed(
                new CredentialNeed(
                        new Credential.Instance(
                                instance.adapter(),
                                instance.address(),
                                path == null || path.length() < 2 ? null : path.substring(1)),
                        "review",
                        function,
                        new Credential.Holder("PERSON", null),
                        account,
                        null),
                instance.credential());
    }

    /** Binds a write to the account that produced its held item. */
    public ReviewNeed asAccount(final @Nullable String account) {
        return new ReviewNeed(
                new CredentialNeed(
                        need.instance(),
                        need.service(),
                        need.function(),
                        need.holder(),
                        account,
                        need.kind()),
                credential);
    }
}
