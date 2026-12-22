package org.fuin.porelo.app.gate;

import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.fuin.porelo.app.signing.AllowedSigner;
import org.fuin.porelo.contracts.base.Json;
import org.fuin.porelo.vault.CardException;
import org.fuin.porelo.vault.SshCertificate;
import org.jspecify.annotations.Nullable;

/**
 * Reads signer lines and their time and namespace restrictions without changing the arrival time.
 */
final class SignerValidity {

    private SignerValidity() {}

    /** A time in an allowed-signers option, as ssh-keygen reads one. */
    private static final Pattern OPTION_TIME =
            Pattern.compile("(\\d{8}|\\d{12}|\\d{14})(?i:Z|UTC)?");

    /**
     * Whether a certifier's line is in force at the arrival, as ssh-keygen would hold it then: a
     * {@code cert-authority} line, not ended, valid from no later than the arrival, and for the
     * {@code git} namespace.
     */
    static boolean inForce(AllowedSigner line, Instant now) {
        if (!option(line, "cert-authority") || ended(line, now)) {
            return false;
        }
        for (final String each : line.options()) {
            final String after = valueOf(each, "valid-after");
            if (after != null) {
                final Instant from = optionTime(after);
                if (from == null || from.isAfter(now)) {
                    return false;
                }
            }
            final String namespaces = valueOf(each, "namespaces");
            if (namespaces != null && !permits(namespaces, "git")) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether a line's end has passed at the arrival: a card's end date stands on its line from its
     * first day, and a time that cannot be read counts as passed.
     */
    static boolean ended(AllowedSigner line, Instant now) {
        for (final String each : line.options()) {
            final String before = valueOf(each, "valid-before");
            if (before != null) {
                final Instant until = optionTime(before);
                if (until == null || !until.isAfter(now)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * An option's value without its quotes, each {@code \"} in them a quote, or {@code null} when
     * it is another option.
     */
    static @Nullable String valueOf(String option, String name) {
        final String text = option.strip();
        if (!text.toLowerCase(Locale.ROOT).startsWith(name + "=")) {
            return null;
        }
        final String value = text.substring(name.length() + 1);
        return value.length() >= 2 && value.startsWith("\"") && value.endsWith("\"")
                ? value.substring(1, value.length() - 1).replace("\\\"", "\"")
                : value;
    }

    /**
     * A time as an allowed-signers option gives it, {@code YYYYMMDD[HHMM[SS]][Z|UTC]} with the
     * suffix in any case, read as UTC as ssh-keygen reads it in the environment it is run in;
     * {@code null} when it is none. Like ssh-keygen, it takes any day up to 31 and a second up to
     * 61, rolling what a month or minute does not hold over into the next, and refuses a time not
     * after 1970 began.
     */
    private static @Nullable Instant optionTime(String value) {
        final Matcher matcher = OPTION_TIME.matcher(value);
        if (!matcher.matches()) {
            return null;
        }
        final String digits = (matcher.group(1) + "000000").substring(0, 14);
        final int month = field(digits, 4);
        final int day = field(digits, 6);
        final int hour = field(digits, 8);
        final int minute = field(digits, 10);
        final int second = field(digits, 12);
        if (month < 1
                || month > 12
                || day < 1
                || day > 31
                || hour > 23
                || minute > 59
                || second > 61) {
            return null;
        }
        final Instant time =
                LocalDate.of(Integer.parseInt(digits.substring(0, 4)), month, 1)
                        .atStartOfDay(ZoneOffset.UTC)
                        .toInstant()
                        .plusSeconds(((day - 1) * 24L + hour) * 3600 + minute * 60L + second);
        return time.isAfter(Instant.EPOCH) ? time : null;
    }

    private static int field(String digits, int at) {
        return Integer.parseInt(digits.substring(at, at + 2));
    }

    /**
     * Whether a pattern list admits a name, as ssh-keygen matches a {@code namespaces} option: some
     * pattern matches and no negated one does.
     */
    static boolean permits(String patterns, String name) {
        boolean matched = false;
        for (final String each : patterns.split(",", -1)) {
            final boolean negated = each.startsWith("!");
            if (glob(name, negated ? each.substring(1) : each)) {
                if (negated) {
                    return false;
                }
                matched = true;
            }
        }
        return matched;
    }

    private static boolean glob(String text, String pattern) {
        final StringBuilder regex = new StringBuilder();
        for (final char each : pattern.toCharArray()) {
            regex.append(
                    each == '*' ? ".*" : each == '?' ? "." : Pattern.quote(String.valueOf(each)));
        }
        return Pattern.compile(regex.toString(), Pattern.DOTALL).matcher(text).matches();
    }

    /** An allowed-signers line as ssh-keygen reads it: principals in quotes, options, key. */
    static String line(AllowedSigner signer) {
        return "\""
                + signer.principal()
                + "\""
                + (signer.options().isEmpty() ? "" : " " + String.join(",", signer.options()))
                + " "
                + signer.key();
    }

    /** The two keys are one, compared by their blobs. */
    static boolean sameKey(String one, String other) {
        final String[] a = one.strip().split("\\s+");
        final String[] b = other.strip().split("\\s+");
        return a.length >= 2 && b.length >= 2 && a[0].equals(b[0]) && a[1].equals(b[1]);
    }

    static boolean option(AllowedSigner signer, String name) {
        return signer.options().stream()
                .anyMatch(each -> each.strip().toLowerCase(Locale.ROOT).equals(name));
    }

    /**
     * Reads one recorded certificate: the line {@code porelo-host task show} answers, a JSON record
     * whose {@code certificate} is the certificate line, or that line alone.
     */
    static SshCertificate recordOf(String line, Path file, int number) throws IOException {
        final String certificate;
        final String text = line.strip();
        if (text.startsWith("{")) {
            final Object parsed;
            try {
                parsed = Json.parse(text);
            } catch (IllegalArgumentException | org.fuin.porelo.contracts.base.JsonException ex) {
                throw new IOException(file + ":" + number + " is not a JSON record", ex);
            }
            if (!(parsed instanceof Map<?, ?> record)
                    || !(record.get("certificate") instanceof String named)) {
                throw new IOException(file + ":" + number + " names no certificate");
            }
            certificate = named;
        } else {
            certificate = text;
        }
        try {
            return SshCertificate.read(certificate);
        } catch (CardException ex) {
            throw new IOException(file + ":" + number + ": " + ex.getMessage(), ex);
        }
    }
}
