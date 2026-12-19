package de.makibytes.registerwerk.chain.api;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "registerwerk.chains.canton")
public class CantonProperties {

    private NetworkProps mainnet;
    private NetworkProps devnet;

    public NetworkProps getMainnet() { return mainnet; }
    public void setMainnet(NetworkProps mainnet) { this.mainnet = mainnet; }

    public NetworkProps getDevnet() { return devnet; }
    public void setDevnet(NetworkProps devnet) { this.devnet = devnet; }

    public static class NetworkProps {
        /** Ledger API endpoint, e.g. {@code grpcs://participant.example.com:5001}; use
         *  {@code grpc://} only for explicitly plaintext development. */
        private String ledgerApiUrl;
        /** Synchronizer id or alias, e.g. "global"; blank lets the participant choose. */
        private String synchronizerId;
        /** Participant user that commands are submitted as. */
        private String userId = "registerwerk";
        /** JWT bearer token for participant authentication. */
        private String authToken;

        public String getLedgerApiUrl() { return ledgerApiUrl; }
        public void setLedgerApiUrl(String ledgerApiUrl) { this.ledgerApiUrl = ledgerApiUrl; }

        public String getSynchronizerId() { return synchronizerId; }
        public void setSynchronizerId(String synchronizerId) { this.synchronizerId = synchronizerId; }

        public String getUserId() { return userId; }
        public void setUserId(String userId) { this.userId = userId; }

        public String getAuthToken() { return authToken; }
        public void setAuthToken(String authToken) { this.authToken = authToken; }
    }
}
