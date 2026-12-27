package org.fuin.porelo.app.account;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.core.credential.CredentialException;
import org.fuin.porelo.core.credential.CredentialNeed;
import org.fuin.porelo.core.credential.CredentialRefusal;
import org.jspecify.annotations.Nullable;

/**
 * What a task was lent of a person's credential record: which record, for which need at which
 * origin, and where its token goes. It is saved with the task's broker apart from the name the task
 * knows it by, and holds no secret.
 *
 * @param id The record's id.
 * @param binding The record's checksum as it was lent: its account and every other field its secret
 *     is bound to, which a renewal leaves as they are.
 * @param adapter The adapter of its instance.
 * @param origin The instance's exact address, https with its port where it names one.
 * @param service The service it is lent for.
 * @param function The function of that service.
 * @param destination Where the token goes: an https host without a path.
 */
public record RecordLoan(
        String id,
        String binding,
        String adapter,
        String origin,
        String service,
        String function,
        String destination) {

    /** The one service a record is lent for. */
    public static final String SERVICE = "issues";

    /** The one function of {@link #SERVICE} a record is lent for. */
    public static final String FUNCTION = "read";

    private static final int FIELDS = 7;

    private static final Pattern CHECKSUM = Pattern.compile("[0-9a-f]{64}");

    /** Refuses what is not a loan for reading at an https origin. */
    public RecordLoan {
        origin = new Credential.Instance(adapter, origin, null).address();
        if (!origin.startsWith("https://")) {
            throw new CredentialException("a credential is lent at an https address alone");
        }
        if (id.isBlank() || !SERVICE.equals(service) || !FUNCTION.equals(function)) {
            throw new CredentialException(
                    "a credential is lent for " + SERVICE + ": " + FUNCTION + " alone");
        }
        if (!CHECKSUM.matcher(binding).matches()) {
            throw new CredentialException("a loan names the checksum of its record");
        }
        if (!destination.equals("https://" + host(destination))) {
            throw new CredentialException("a loan's destination is an https host without a path");
        }
    }

    private static @Nullable String host(final String address) {
        try {
            return URI.create(address).getHost();
        } catch (final IllegalArgumentException ex) {
            throw new CredentialException("a loan's destination is no address");
        }
    }

    /**
     * Whether what a run names for a credential is an instance, whose record is lent, and not a
     * destination's or a provider's name, neither of which can hold the sign.
     *
     * @param named What the run names.
     * @return Whether it is one.
     */
    public static boolean asked(final String named) {
        return named.indexOf('@') >= 0;
    }

    /**
     * Returns the instance as a run names it.
     *
     * @return The adapter and the address.
     */
    public String instance() {
        return adapter + "@" + origin;
    }

    /**
     * Returns the need the record has to answer, for as long as it is lent.
     *
     * @return The need.
     */
    public CredentialNeed need() {
        return need(new Credential.Instance(adapter, origin, null));
    }

    /** The need of a loan at an instance: a token, since it goes behind {@code Bearer}. */
    static CredentialNeed need(final Credential.Instance instance) {
        return new CredentialNeed(
                instance, SERVICE, FUNCTION, NeedCredentials.PERSON, null, "token");
    }

    /**
     * Whether an address is this loan's origin, its port included; for https, 443 is the port of an
     * address that names none.
     *
     * @param address The address.
     * @return Whether it is.
     */
    boolean at(final String address) {
        return exact(address).equals(exact(origin));
    }

    private static String exact(final String address) {
        final URI uri = URI.create(address);
        return (uri.getScheme()
                        + "://"
                        + uri.getHost()
                        + ":"
                        + (uri.getPort() < 0 && "https".equalsIgnoreCase(uri.getScheme())
                                ? 443
                                : uri.getPort()))
                .toLowerCase(Locale.ROOT);
    }

    /**
     * Writes the loan as the broker's command keeps it.
     *
     * @return Its fields, separated by {@code |}.
     */
    public String written() {
        return String.join("|", id, binding, adapter, origin, service, function, destination);
    }

    /**
     * Reads a loan as {@link #written()} writes it.
     *
     * @param written What was kept.
     * @return The loan.
     * @throws CredentialRefusal When a field is missing or says something else than a loan for
     *     reading: nothing is lent by it.
     */
    public static RecordLoan read(final String written) {
        final String[] fields = written.split("\\|", -1);
        if (fields.length != FIELDS) {
            throw unread();
        }
        try {
            return new RecordLoan(
                    fields[0], fields[1], fields[2], fields[3], fields[4], fields[5], fields[6]);
        } catch (final CredentialException ex) {
            throw unread();
        }
    }

    private static CredentialRefusal unread() {
        return new CredentialRefusal(
                "LOAN_UNREAD",
                "what this task was lent is not recorded whole, so nothing is lent to it; start a"
                        + " new task");
    }
}
