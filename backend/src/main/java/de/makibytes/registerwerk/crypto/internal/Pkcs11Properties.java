package de.makibytes.registerwerk.crypto.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The PKCS#11 token that holds signing keys of the crypto module ({@code registerwerk.crypto.pkcs11}). Independent of
 * the wallet module's SunPKCS11 signer ({@code registerwerk.wallet.hsm}); both may point at the same module.
 */
@Component
@ConfigurationProperties(prefix = "registerwerk.crypto.pkcs11")
public class Pkcs11Properties {

    private boolean enabled;

    /** Path of the PKCS#11 module (shared library) on the backend host. */
    private String library = "";

    /** Label of the token to use; may be blank when exactly one token is present. */
    private String tokenLabel = "";

    /** User PIN; supply it as {@code REGISTERWERK_CRYPTO_PKCS11_PIN}, never in a file. */
    private String pin = "";

    /**
     * Per algorithm id: mechanism numbers that differ from PKCS#11 3.2, for a token that implemented the algorithms with
     * vendor-defined mechanisms before the standard ones existed. Values are decimal or {@code 0x} hexadecimal.
     */
    private Map<String, MechanismOverride> mechanisms = new LinkedHashMap<>();

    public static class MechanismOverride {
        private String keyType;
        private String keyGen;
        private String sign;
        private String parameterSet;

        public String getKeyType() { return keyType; }
        public void setKeyType(String keyType) { this.keyType = keyType; }
        public String getKeyGen() { return keyGen; }
        public void setKeyGen(String keyGen) { this.keyGen = keyGen; }
        public String getSign() { return sign; }
        public void setSign(String sign) { this.sign = sign; }
        public String getParameterSet() { return parameterSet; }
        public void setParameterSet(String parameterSet) { this.parameterSet = parameterSet; }
    }

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public String getLibrary() { return library; }
    public void setLibrary(String library) { this.library = library == null ? "" : library.trim(); }
    public String getTokenLabel() { return tokenLabel; }
    public void setTokenLabel(String tokenLabel) { this.tokenLabel = tokenLabel == null ? "" : tokenLabel.trim(); }
    public String getPin() { return pin; }
    public void setPin(String pin) { this.pin = pin == null ? "" : pin; }
    public Map<String, MechanismOverride> getMechanisms() { return mechanisms; }
    public void setMechanisms(Map<String, MechanismOverride> mechanisms) { this.mechanisms = mechanisms; }
}
