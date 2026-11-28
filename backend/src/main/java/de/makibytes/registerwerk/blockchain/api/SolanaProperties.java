package de.makibytes.registerwerk.blockchain.api;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "registerwerk.chains.solana")
public class SolanaProperties {

    private NetworkProps mainnet;
    private NetworkProps testnet;

    public NetworkProps getMainnet() {
        return mainnet;
    }

    public void setMainnet(NetworkProps mainnet) {
        this.mainnet = mainnet;
    }

    public NetworkProps getTestnet() {
        return testnet;
    }

    public void setTestnet(NetworkProps testnet) {
        this.testnet = testnet;
    }

    /** Hex-encoded 32-byte ElGamal public key for the registry's confidential-transfer auditor
     *  role — required before any {@code CONFIDENTIAL} preset mint can be created. Null/blank
     *  until the operator has generated and signed off on the real keypair. */
    private String confidentialTransferAuditorElgamalPubkey;

    public String getConfidentialTransferAuditorElgamalPubkey() {
        return confidentialTransferAuditorElgamalPubkey;
    }

    public void setConfidentialTransferAuditorElgamalPubkey(String confidentialTransferAuditorElgamalPubkey) {
        this.confidentialTransferAuditorElgamalPubkey = confidentialTransferAuditorElgamalPubkey;
    }

    public static class NetworkProps {
        private String rpcUrl;

        public String getRpcUrl() {
            return rpcUrl;
        }

        public void setRpcUrl(String rpcUrl) {
            this.rpcUrl = rpcUrl;
        }
    }
}
