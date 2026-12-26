package org.fuin.porelo.client;

import org.fuin.porelo.app.account.AccountContext;
import picocli.CommandLine;
import picocli.CommandLine.IFactory;

/**
 * Creates command objects with the account's context already set.
 *
 * @param context The context given to the commands.
 */
record ClientFactory(AccountContext context) implements IFactory {

    @Override
    public <K> K create(final Class<K> cls) throws Exception {
        final K instance = CommandLine.defaultFactory().create(cls);
        if (instance instanceof AccountContext.Aware aware) {
            aware.setContext(context);
        }
        return instance;
    }
}
