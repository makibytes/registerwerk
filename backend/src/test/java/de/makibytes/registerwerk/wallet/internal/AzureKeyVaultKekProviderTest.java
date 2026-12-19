package de.makibytes.registerwerk.wallet.internal;

import com.azure.security.keyvault.keys.cryptography.CryptographyClient;
import com.azure.security.keyvault.keys.cryptography.models.KeyWrapAlgorithm;
import com.azure.security.keyvault.keys.cryptography.models.UnwrapResult;
import com.azure.security.keyvault.keys.cryptography.models.WrapResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Azure KEK — data keys are wrapped with AES-256 key wrap, never RSA")
class AzureKeyVaultKekProviderTest {

    private final CryptographyClient client = mock(CryptographyClient.class);
    private final AzureKeyVaultKekProvider provider =
            new AzureKeyVaultKekProvider("https://hsm.managedhsm.azure.net/keys/kek/1", client);

    @Test
    void wrapsAndUnwrapsWithA256kw() {
        byte[] dek = {1, 2, 3};
        byte[] wrapped = {9, 9};
        when(client.wrapKey(KeyWrapAlgorithm.A256KW, dek))
                .thenReturn(new WrapResult(wrapped, KeyWrapAlgorithm.A256KW, "kek"));
        when(client.unwrapKey(KeyWrapAlgorithm.A256KW, wrapped))
                .thenReturn(new UnwrapResult(dek, KeyWrapAlgorithm.A256KW, "kek"));

        assertThat(provider.wrap(dek)).isEqualTo(wrapped);
        assertThat(provider.unwrap(wrapped)).isEqualTo(dek);
    }
}
