package de.makibytes.registerwerk.admin.web;

import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.CryptoPolicy;
import de.makibytes.registerwerk.crypto.api.CryptoPurpose;
import de.makibytes.registerwerk.crypto.api.CryptoKeyAdmin;
import de.makibytes.registerwerk.admin.web.dto.CompromiseCryptoKeyRequest;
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
 * it the signing key, or declaring one compromised, needs step-up and a second approver.
 */
@RestController
@RequestMapping("/api/v1/admin/crypto")
public class CryptoAdminController {

    private final CryptoKeyAdmin keys;
    private final CryptoPolicy policy;

    CryptoAdminController(CryptoKeyAdmin keys, CryptoPolicy policy) {
        this.keys = keys;
        this.policy = policy;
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
        byte[] spki;
        try {
            spki = Base64.getDecoder().decode(request.publicKey().replaceAll("\\s", ""));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("publicKey must be base64", e);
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
