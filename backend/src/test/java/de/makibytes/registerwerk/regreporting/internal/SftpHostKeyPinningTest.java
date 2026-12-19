package de.makibytes.registerwerk.regreporting.internal;

import org.apache.sshd.client.keyverifier.ServerKeyVerifier;
import org.apache.sshd.common.config.keys.KeyUtils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("SFTP gateway - the regulator's host key is pinned, not accepted blindly")
class SftpHostKeyPinningTest {

    private static KeyPair newKey() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static ReportingProperties.SftpEndpoint endpoint(String fingerprint, boolean allowUnverified) {
        ReportingProperties.SftpEndpoint endpoint = new ReportingProperties.SftpEndpoint();
        endpoint.setHost("sftp.regulator.example");
        endpoint.setHostKeyFingerprint(fingerprint);
        endpoint.setAllowUnverifiedHostKey(allowUnverified);
        return endpoint;
    }

    @Test
    @DisplayName("with a fingerprint only the pinned key is accepted")
    void pinnedKeyAcceptedOthersRefused() throws Exception {
        KeyPair expected = newKey();
        KeyPair impostor = newKey();
        String fingerprint = KeyUtils.getFingerPrint(expected.getPublic());

        Optional<ServerKeyVerifier> verifier = SftpSubmissionGateway.hostKeyVerifier(endpoint(fingerprint, false));

        assertThat(verifier).isPresent();
        assertThat(verifier.get().verifyServerKey(null, null, expected.getPublic())).isTrue();
        assertThat(verifier.get().verifyServerKey(null, null, impostor.getPublic())).isFalse();
    }

    @Test
    @DisplayName("without a fingerprint the endpoint is not contacted, unless the operator acknowledges it")
    void unpinnedEndpointRefusedUnlessAcknowledged() throws Exception {
        assertThat(SftpSubmissionGateway.hostKeyVerifier(endpoint(null, false))).isEmpty();
        assertThat(SftpSubmissionGateway.hostKeyVerifier(endpoint("  ", false))).isEmpty();

        Optional<ServerKeyVerifier> acknowledged = SftpSubmissionGateway.hostKeyVerifier(endpoint(null, true));
        assertThat(acknowledged).isPresent();
        assertThat(acknowledged.get().verifyServerKey(null, null, newKey().getPublic())).isTrue();
    }

    @Test
    @DisplayName("a configured fingerprint wins over the acknowledgement")
    void fingerprintWinsOverAcknowledgement() throws Exception {
        KeyPair expected = newKey();
        Optional<ServerKeyVerifier> verifier = SftpSubmissionGateway
                .hostKeyVerifier(endpoint(KeyUtils.getFingerPrint(expected.getPublic()), true));

        assertThat(verifier.get().verifyServerKey(null, null, newKey().getPublic())).isFalse();
    }
}
