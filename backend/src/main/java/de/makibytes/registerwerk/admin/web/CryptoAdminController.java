package de.makibytes.registerwerk.admin.web;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmOverrides;
import de.makibytes.registerwerk.admin.web.dto.AlgorithmOverrideRequest;
import de.makibytes.registerwerk.admin.web.dto.AlgorithmOverrideResponse;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.CryptoKeyAdmin;
import de.makibytes.registerwerk.crypto.api.CryptoKeyGeneration;
import de.makibytes.registerwerk.admin.web.dto.GenerateCryptoKeyRequest;
import de.makibytes.registerwerk.admin.web.dto.AttachCryptoKeyCertificateRequest;
import de.makibytes.registerwerk.admin.web.dto.CompromiseCryptoKeyRequest;
import de.makibytes.registerwerk.admin.web.dto.CryptoKeyCertificateRequest;
import de.makibytes.registerwerk.admin.web.dto.CryptoKeyCsrResponse;
import de.makibytes.registerwerk.admin.web.dto.CryptoKeyResponse;
import de.makibytes.registerwerk.admin.web.dto.CryptoPolicyResponse;
import de.makibytes.registerwerk.admin.web.dto.RegisterCryptoKeyRequest;
import de.makibytes.registerwerk.shared.SecurityUtils;
import de.makibytes.registerwerk.stepup.api.RequiresStepUp;
import de.makibytes.registerwerk.stepup.api.StepUpAttributes;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Base64;
import java.util.List;
import java.util.UUID;

/**
 * The operator's view of the crypto policy and the key registry. Registering a key only records it (PENDING); making
 * it the signing key, attaching the certificate a document key signs under, or declaring a key compromised needs
 * step-up and a second approver.
 */
@RestController
@RequestMapping("/api/v1/admin/crypto")
public class CryptoAdminController {

    private final CryptoKeyAdmin keys;
    private final CryptoPolicy policy;
    private final CryptoKeyGeneration generation;
    private final AlgorithmOverrides overrides;

    CryptoAdminController(CryptoKeyAdmin keys, CryptoPolicy policy, CryptoKeyGeneration generation,
                          AlgorithmOverrides overrides) {
        this.keys = keys;
        this.policy = policy;
        this.generation = generation;
        this.overrides = overrides;
    }

    /** The break-glass windows: the latest ones, open or closed. */
    @GetMapping("/algorithm-overrides")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT')")
    public List<AlgorithmOverrideResponse> algorithmOverrides() {
        return overrides.history().stream().map(AlgorithmOverrideResponse::from).toList();
    }

    /**
     * Lets an algorithm declared BROKEN keep signing on chain for a limited time, for example to freeze or pause
     * tokens while the algorithm is distrusted. Dual-controlled: it reopens the door the emergency switch closed.
     */
    @PostMapping("/algorithm-overrides")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN', 'COMPLIANCE_OFFICER')")
    @RequiresStepUp(requireSecondApprover = true, reason = "CRYPTO_ALGORITHM_OVERRIDE")
    public ResponseEntity<AlgorithmOverrideResponse> grantOverride(
            @RequestBody @Valid AlgorithmOverrideRequest request,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId,
            Authentication auth) {
        var saved = overrides.grant(AlgorithmId.parse(request.algorithm()), request.reason(), request.minutes(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"), approverId);
        return ResponseEntity.status(HttpStatus.CREATED).body(AlgorithmOverrideResponse.from(saved));
    }

    /** Closes a window early. Closing never widens anything, so one step-up suffices. */
    @DeleteMapping("/algorithm-overrides/{id}")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN', 'COMPLIANCE_OFFICER')")
    @RequiresStepUp(reason = "CRYPTO_ALGORITHM_OVERRIDE_REVOKE")
    public AlgorithmOverrideResponse revokeOverride(@PathVariable UUID id, Authentication auth) {
        return AlgorithmOverrideResponse.from(overrides.revoke(id, SecurityUtils.extractUserId(auth),
                SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN")));
    }

    /** A custody that can make keys (for example the PKCS#11 token): the algorithms it implements, as it reports them. */
    @GetMapping("/custody/{provider}")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT')")
    public CryptoKeyGeneration.CustodyStatus custody(@PathVariable String provider) {
        return generation.status(provider);
    }

    /**
     * Makes a key pair inside a custody and registers it PENDING. The private half never leaves the custody; activating
     * the key is the separate, dual-controlled step.
     */
    @PostMapping("/keys/generate")
    @PreAuthorize("hasRole('REGISTRY_ADMIN')")
    @RequiresStepUp(reason = "CRYPTO_KEY_GENERATE")
    public ResponseEntity<CryptoKeyResponse> generate(@RequestBody @Valid GenerateCryptoKeyRequest request,
                                                      Authentication auth) {
        CryptoPurpose purpose = CryptoPurpose.byId(request.purpose()).orElseThrow(() ->
                new IllegalArgumentException("Unknown purpose '" + request.purpose() + "'"));
        AlgorithmId algorithm = AlgorithmId.parse(request.algorithm());
        var saved = generation.generate(request.kid(), purpose, algorithm, request.provider(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.status(HttpStatus.CREATED).body(CryptoKeyResponse.from(saved));
    }

    @GetMapping("/policy")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT')")
    public CryptoPolicyResponse policy() {
        return CryptoPolicyResponse.of(policy);
    }

    @GetMapping("/keys")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN', 'COMPLIANCE_OFFICER', 'AUDIT')")
    public List<CryptoKeyResponse> list() {
        return keys.list().stream().map(CryptoKeyResponse::from).toList();
    }

    @PostMapping("/keys")
    @PreAuthorize("hasRole('REGISTRY_ADMIN')")
    public ResponseEntity<CryptoKeyResponse> register(@RequestBody @Valid RegisterCryptoKeyRequest request,
                                                      Authentication auth) {
        CryptoPurpose purpose = CryptoPurpose.byId(request.purpose()).orElseThrow(() ->
                new IllegalArgumentException("Unknown purpose '" + request.purpose() + "'"));
        AlgorithmId algorithm = AlgorithmId.parse(request.algorithm());
        byte[] spki = null;
        if (request.publicKey() != null && !request.publicKey().isBlank()) {
            try {
                spki = Base64.getDecoder().decode(request.publicKey().replaceAll("\\s", ""));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("publicKey must be base64", e);
            }
        }
        var saved = keys.register(request.kid(), purpose, algorithm, request.provider().trim().toUpperCase(),
                request.keyRef(), spki, SecurityUtils.extractUserId(auth),
                SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.status(HttpStatus.CREATED).body(CryptoKeyResponse.from(saved));
    }

    @PostMapping("/keys/{kid}/activate")
    @PreAuthorize("hasRole('REGISTRY_ADMIN')")
    @RequiresStepUp(requireSecondApprover = true, reason = "CRYPTO_KEY_ACTIVATE")
    public CryptoKeyResponse activate(
            @PathVariable String kid,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId,
            Authentication auth) {
        return CryptoKeyResponse.from(keys.activate(kid, SecurityUtils.extractUserId(auth),
                SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"), approverId));
    }

    /**
     * A certificate signing request for the key, signed by its private half (which may be in an HSM or a KMS), for the
     * CA that is to certify it. Changes nothing; the request is recorded in the audit trail.
     */
    @PostMapping("/keys/{kid}/csr")
    @PreAuthorize("hasRole('REGISTRY_ADMIN')")
    @RequiresStepUp(reason = "CRYPTO_KEY_CSR")
    public CryptoKeyCsrResponse certificateRequest(@PathVariable String kid,
                                                   @RequestBody @Valid CryptoKeyCertificateRequest request,
                                                   Authentication auth) {
        return new CryptoKeyCsrResponse(kid, keys.certificateRequest(kid, request.subject(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN")));
    }

    /**
     * Attaches the certificate chain a CA issued for the key. For the document-signature key it decides whose name the
     * register's PDFs carry, so it is dual-controlled like the activation.
     */
    @PostMapping("/keys/{kid}/certificate")
    @PreAuthorize("hasRole('REGISTRY_ADMIN')")
    @RequiresStepUp(requireSecondApprover = true, reason = "CRYPTO_KEY_CERTIFICATE")
    public CryptoKeyResponse attachCertificate(
            @PathVariable String kid,
            @RequestBody @Valid AttachCryptoKeyCertificateRequest request,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId,
            Authentication auth) {
        return CryptoKeyResponse.from(keys.attachCertificate(kid, request.certificateChain(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"), approverId));
    }

    @PostMapping("/keys/{kid}/compromise")
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN', 'COMPLIANCE_OFFICER')")
    @RequiresStepUp(requireSecondApprover = true, reason = "CRYPTO_KEY_COMPROMISE")
    public CryptoKeyResponse compromise(
            @PathVariable String kid,
            @RequestBody @Valid CompromiseCryptoKeyRequest request,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId,
            Authentication auth) {
        return CryptoKeyResponse.from(keys.markCompromised(kid, request.reason(), request.replacementKid(), SecurityUtils.extractUserId(auth),
                SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"), approverId));
    }
}
