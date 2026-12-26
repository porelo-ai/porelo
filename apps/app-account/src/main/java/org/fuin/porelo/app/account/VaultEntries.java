package org.fuin.porelo.app.account;

import java.util.Map;
import org.fuin.porelo.vault.VaultEntry;
import org.fuin.porelo.vault.VaultFile;

/** What a process holds of its vault decrypted: never an opener and never a typed passphrase. */
public interface VaultEntries {
    /** Reads the entries, using what was held only while the file is unchanged. */
    Map<String, VaultEntry> read(VaultFile vault, VaultFile.Opener opener);

    /** Forgets all decrypted entries. */
    void drop();

    /** Enables retention for the daemon's conversations. */
    void hold();

    /** Returns and resets the journal's decryption and retention counts. */
    String counted();
}
