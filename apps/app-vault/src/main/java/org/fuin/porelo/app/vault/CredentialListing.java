package org.fuin.porelo.app.vault;

import java.io.PrintWriter;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.fuin.porelo.app.account.VaultNames;
import org.fuin.porelo.app.base.PoreloContext;
import org.fuin.porelo.core.credential.Credential;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;

/**
 * What this machine connects out with, joined once: the vault's plain entries and the credential
 * records, whether a record's secret lies in the vault or outside it. The text listing of {@code
 * porelo vault list} and {@code porelo credentials list} and the JSON of both are made from this
 * join, as {@link ListingEntry}s, so that they say the same of one machine and no value and no
 * length of a value is in any of them.
 *
 * @param exists Whether the vault file exists.
 * @param opened Whether the vault was read, so that its entries and the secrets of its records are
 *     known.
 * @param records The credential records, in the registry's order.
 * @param everything Everything the vault holds, empty unless {@code opened}.
 * @param plain The vault's plain entries by name, sorted.
 */
record CredentialListing(
        boolean exists,
        boolean opened,
        List<Credential> records,
        Map<String, VaultEntry> everything,
        Map<String, VaultEntry> plain) {

    private static final String UNLOCK_LINE =
            "The vault is shut: 'porelo vault unlock' opens it, and its other entries are listed"
                    + " then.";

    private static final String NOTHING_DECLARED =
            "Nothing is declared. A use finds its credential only through a record;"
                    + " 'porelo credentials declare' stores one.";

    /**
     * Reads the registry and, when an opener is given, the vault.
     *
     * @param context The machine.
     * @param opener What opens the vault, or empty when it is shut or there is none.
     * @return The join.
     * @throws org.fuin.porelo.vault.VaultException When the vault is opened but cannot be read.
     */
    static CredentialListing read(
            final PoreloContext context, final Optional<VaultFile.Opener> opener) {
        final VaultFile vault = context.vault();
        final Map<String, VaultEntry> everything =
                opener.isPresent() && vault.exists() ? vault.read(opener.get()) : Map.of();
        return new CredentialListing(
                vault.exists(),
                opener.isPresent() && vault.exists(),
                context.credentialRegistry().all(),
                everything,
                new TreeMap<>(VaultNames.credentialsOnly(everything)));
    }

    /**
     * Returns every record, each with whether the vault, once read, holds the secret it says it
     * does.
     *
     * @param now The instant an end is judged against.
     * @return The records' entries.
     */
    List<ListingEntry> recordEntries(final Instant now) {
        final List<ListingEntry> entries = new ArrayList<>();
        for (final Credential record : records) {
            entries.add(
                    ListingEntry.of(
                            record,
                            opened
                                    && record.source() == Credential.Source.VAULT
                                    && !everything.containsKey(record.vaultName()),
                            now));
        }
        return entries;
    }

    /**
     * Returns the secrets the vault still holds under {@code credential/} whose record is gone, by
     * name: the secrets {@code porelo credentials forget} leaves, which no record lists any more.
     *
     * @param now The instant an end is judged against.
     * @return One entry per such secret, sorted by name.
     */
    List<ListingEntry> goneRecordEntries(final Instant now) {
        final List<ListingEntry> entries = new ArrayList<>();
        new TreeMap<>(everything)
                .forEach(
                        (name, entry) -> {
                            if (name.startsWith(VaultNames.CREDENTIAL_PREFIX)
                                    && records.stream()
                                            .noneMatch(record -> record.vaultName().equals(name))) {
                                entries.add(ListingEntry.ofGoneRecord(name, entry, now));
                            }
                        });
        return entries;
    }

    /**
     * Returns the plain entries that no record shares a name with, then every record: one entry per
     * name.
     *
     * @param withGoneRecords Whether the secrets whose record is gone are listed, after the plain
     *     entries.
     * @param now The instant an end is judged against.
     * @return The entries of the text listing.
     */
    List<ListingEntry> entries(final boolean withGoneRecords, final Instant now) {
        final List<ListingEntry> entries = new ArrayList<>();
        plain.forEach(
                (name, entry) -> {
                    if (records.stream().noneMatch(record -> record.id().equals(name))) {
                        entries.add(ListingEntry.of(name, entry, now));
                    }
                });
        if (withGoneRecords) {
            entries.addAll(goneRecordEntries(now));
        }
        entries.addAll(recordEntries(now));
        return entries;
    }

    /**
     * Returns the plain entries, with each model provider's record in place of a plain entry of its
     * id: one entry per name.
     *
     * @param providers The providers' records as the entries their readers know, by id.
     * @param now The instant an end is judged against.
     * @return The entries of the vault's JSON listing, then the secrets whose record is gone.
     */
    List<ListingEntry> vaultEntries(final Map<String, VaultEntry> providers, final Instant now) {
        final Map<String, ListingEntry> entries = new LinkedHashMap<>();
        plain.forEach((name, entry) -> entries.put(name, ListingEntry.of(name, entry, now)));
        providers.forEach(
                (name, entry) -> entries.put(name, ListingEntry.ofProvider(name, entry, now)));
        final List<ListingEntry> listed = new ArrayList<>(entries.values());
        listed.addAll(goneRecordEntries(now));
        return listed;
    }

    /** The two commands that print the text listing, which differ in what they ask and say. */
    enum Command {
        /**
         * {@code porelo vault list}: asks for the passphrase, and does not say what is declared.
         */
        VAULT_LIST,
        /** {@code porelo credentials list}: never asks, and says when nothing is declared. */
        CREDENTIALS_LIST
    }

    /**
     * Prints the text listing, one section per entry.
     *
     * @param context The machine.
     * @param command The command that prints.
     * @param out Where the listing goes.
     * @param err Where a shut vault is said.
     * @return Whether the vault exists but is shut, so that its own entries are not in the listing.
     * @throws org.fuin.porelo.vault.VaultException When the vault cannot be opened or read.
     */
    static boolean print(
            final PoreloContext context,
            final Command command,
            final PrintWriter out,
            final PrintWriter err) {
        final boolean exists = context.vault().exists();
        final Optional<VaultFile.Opener> opener;
        if (!exists) {
            opener = Optional.empty();
        } else if (command == Command.VAULT_LIST) {
            // As it always asked: a person at a terminal is asked for the passphrase.
            opener = Optional.of(context.requireOpener());
        } else {
            opener = context.opener();
            if (opener.isEmpty()) {
                // A vault that only a device's share opens has no passphrase to wait for: say how
                // it is opened instead of saying it is shut.
                context.requirePassphraseSlot();
            }
        }
        final CredentialListing join = read(context, opener);
        final boolean utf8 = utf8Terminal(context);
        final List<ListingEntry> entries =
                join.entries(command == Command.VAULT_LIST, Instant.now());
        for (int i = 0; i < entries.size(); i++) {
            if (i > 0) {
                out.println();
            }
            entries.get(i).lines(utf8).forEach(out::println);
        }

        final List<String> notes = new ArrayList<>();
        if (!join.exists) {
            notes.add("no vault at " + context.vault().path());
        } else if (!join.opened) {
            // Said on standard error: standard output keeps only the listing.
            err.println(UNLOCK_LINE);
            err.flush();
        } else if (entries.isEmpty()) {
            notes.add("the vault is empty");
        }
        if (command == Command.CREDENTIALS_LIST && join.records.isEmpty()) {
            notes.add(NOTHING_DECLARED);
        }
        if (!entries.isEmpty() && !notes.isEmpty()) {
            out.println();
        }
        notes.forEach(out::println);
        out.flush();
        return join.exists && !join.opened;
    }

    /**
     * Says whether the terminal shows UTF-8: the first of the locale variables that is set names
     * it, as every program that reads the locale does.
     */
    private static boolean utf8Terminal(final PoreloContext context) {
        for (final String variable : List.of("LC_ALL", "LC_CTYPE", "LANG")) {
            final String value = context.environment().apply(variable);
            if (value != null && !value.isBlank()) {
                final String charset = value.toLowerCase(Locale.ROOT);
                return charset.contains("utf-8") || charset.contains("utf8");
            }
        }
        return false;
    }
}
