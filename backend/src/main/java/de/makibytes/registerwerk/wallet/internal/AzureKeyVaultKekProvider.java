package de.makibytes.registerwerk.wallet.internal;

import com.azure.identity.DefaultAzureCredentialBuilder;
import com.azure.security.keyvault.keys.cryptography.CryptographyClient;
import com.azure.security.keyvault.keys.cryptography.CryptographyClientBuilder;
import com.azure.security.keyvault.keys.cryptography.models.KeyWrapAlgorithm;
import de.makibytes.registerwerk.wallet.api.KekProvider;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Azure envelope encryption for wallet DEKs with AES-256 key wrap ({@code A256KW}): a symmetric key, so a
 * recorded wrapped DEK stays safe against a future quantum computer, which RSA-OAEP would not. Symmetric
 * ({@code oct-HSM}) keys exist only in <b>Azure Key Vault Managed HSM</b>, not in standard vaults.
 * Activate: REGISTERWERK_WALLET_KEK_PROVIDER=AZURE_KEY_VAULT
 * Requires: registerwerk.wallet.kms.key-id = https://HSM.managedhsm.azure.net/keys/KEY/VERSION (an
 * AES-256 oct-HSM key with wrapKey/unwrapKey)
 *           AZURE_CLIENT_ID + AZURE_CLIENT_SECRET + AZURE_TENANT_ID, or Managed Identity
 */
@Component("azureKeyVaultKekProvider")
@ConditionalOnProperty(name = "registerwerk.wallet.kek-provider", havingValue = "AZURE_KEY_VAULT")
class AzureKeyVaultKekProvider implements KekProvider {

    private static final Logger log = LoggerFactory.getLogger(AzureKeyVaultKekProvider.class);
    static final KeyWrapAlgorithm ALGORITHM = KeyWrapAlgorithm.A256KW;

    private final CryptographyClient crypto;
    private final String keyId;

    @org.springframework.beans.factory.annotation.Autowired
    AzureKeyVaultKekProvider(@Value("${registerwerk.wallet.kms.key-id}") String keyId) {
        this(keyId, new CryptographyClientBuilder()
                .keyIdentifier(keyId)
                .credential(new DefaultAzureCredentialBuilder().build())
                .buildClient());
        log.info("AzureKeyVaultKekProvider initialized with keyId={}", keyId);
    }

    AzureKeyVaultKekProvider(String keyId, CryptographyClient crypto) {
        this.keyId = keyId;
        this.crypto = crypto;
    }

    @Override
    public String name() { return "AZURE_KEY_VAULT"; }

    /** The configured key id pins one version; only that version can unwrap, so every readable DEK is on it. */
    @Override
    public java.util.Optional<String> activeVersion() { return java.util.Optional.of(keyId); }

    @Override
    public java.util.Optional<String> versionOf(byte[] wrappedDek) { return java.util.Optional.of(keyId); }

    @Override
    public byte[] wrap(byte[] plaintextDek) {
        return crypto.wrapKey(ALGORITHM, plaintextDek).getEncryptedKey();
    }

    @Override
    public byte[] unwrap(byte[] wrappedDek) {
        return crypto.unwrapKey(ALGORITHM, wrappedDek).getKey();
    }
}
