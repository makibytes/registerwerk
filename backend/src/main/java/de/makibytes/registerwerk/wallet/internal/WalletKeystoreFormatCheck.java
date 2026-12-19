package de.makibytes.registerwerk.wallet.internal;

import de.makibytes.registerwerk.wallet.api.KekProvider;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.wallet.api.OperatorWalletRepository;
import de.makibytes.registerwerk.wallet.api.WalletStorage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Refuses to start with operator keystores this version cannot read: formats earlier versions wrote (Web3 v3,
 * PBKDF2 envelopes), and with the development KEK, data keys wrapped by another master key or by the earlier
 * key derivation. Failing at start-up, with the wallets named, beats failing at the first signature.
 * A keystore that cannot be read at all (e.g. an unmounted volume) is logged, not fatal.
 */
@Component
class WalletKeystoreFormatCheck implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(WalletKeystoreFormatCheck.class);

    private final OperatorWalletRepository wallets;
    private final WalletStorage storage;
    private final KekProvider kek;

    WalletKeystoreFormatCheck(OperatorWalletRepository wallets, WalletStorage storage, KekProvider kek) {
        this.wallets = wallets;
        this.storage = storage;
        this.kek = kek;
    }

    @Override
    public void run(ApplicationArguments args) {
        List<String> unreadable = new ArrayList<>();
        for (OperatorWallet wallet : wallets.findAll()) {
            if (wallet.getCustodyType().isOpaque() || wallet.getKeystorePath() == null) {
                continue;
            }
            try {
                byte[] wrapped = storage.wrappedDekOf(wallet.getKeystorePath());
                if (kek instanceof EnvVarKekProvider && kek.versionOf(wrapped).isEmpty()) {
                    unreadable.add("'" + wallet.getName() + "' (data key not wrapped by a configured master key)");
                }
            } catch (WalletStorage.LegacyKeystoreException legacy) {
                unreadable.add("'" + wallet.getName() + "' (earlier keystore format)");
            } catch (RuntimeException e) {
                log.warn("Could not check the keystore of wallet '{}' ({}): {}", wallet.getName(), wallet.getId(),
                        e.getMessage());
            }
        }
        if (!unreadable.isEmpty()) {
            throw new IllegalStateException("Operator wallet keystores this version cannot read: "
                    + String.join(", ", unreadable) + ". Keystores of earlier versions are not migrated: export "
                    + "the keys with the previous version and import them again, or delete the wallets "
                    + "(docs/platform/post-quantum.md).");
        }
    }
}
