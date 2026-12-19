package de.makibytes.registerwerk.wallet.web;

import de.makibytes.registerwerk.wallet.api.WalletManagement;
import de.makibytes.registerwerk.idempotency.api.RequiresIdempotencyKey;
import de.makibytes.registerwerk.shared.SecurityUtils;
import de.makibytes.registerwerk.wallet.api.WalletBalancePort;
import de.makibytes.registerwerk.wallet.internal.WalletDefaultService;
import de.makibytes.registerwerk.wallet.internal.WalletService;
import de.makibytes.registerwerk.stepup.api.RequiresStepUp;
import de.makibytes.registerwerk.stepup.api.StepUpAttributes;
import org.springframework.web.bind.annotation.RequestAttribute;
import de.makibytes.registerwerk.wallet.api.OperatorWallet;
import de.makibytes.registerwerk.crypto.api.AlgorithmId;
import de.makibytes.registerwerk.crypto.api.AlgorithmState;
import de.makibytes.registerwerk.wallet.api.WalletChainDefault;
import de.makibytes.registerwerk.wallet.api.WalletKey;
import de.makibytes.registerwerk.wallet.internal.WalletKeyService;
import de.makibytes.registerwerk.wallet.web.dto.*;
import jakarta.validation.Valid;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/v1/admin/wallets")
@PreAuthorize("hasRole('REGISTRY_ADMIN')")
public class WalletController {

    private final WalletService        walletService;
    private final WalletDefaultService defaultService;
    private final WalletBalancePort balanceService;
    private final WalletKeyService  keyService;

    public WalletController(WalletService walletService, WalletDefaultService defaultService,
                            WalletBalancePort balanceService, WalletKeyService keyService) {
        this.walletService  = walletService;
        this.defaultService = defaultService;
        this.balanceService = balanceService;
        this.keyService     = keyService;
    }

    @GetMapping
    public ResponseEntity<List<WalletResponse>> list() {
        List<OperatorWallet> wallets = walletService.listAll();
        List<WalletChainDefault> allDefaults = defaultService.listAll();

        Map<UUID, List<WalletKey>> keys = keyService.byWallet(wallets.stream().map(OperatorWallet::getId).toList());
        List<WalletResponse> response = wallets.stream()
                .map(w -> toResponse(w, allDefaults, keys.getOrDefault(w.getId(), List.of())))
                .toList();
        return ResponseEntity.ok(response);
    }

    @GetMapping("/{id}")
    public ResponseEntity<WalletResponse> get(@PathVariable UUID id) {
        OperatorWallet w = walletService.getById(id);
        return ResponseEntity.ok(toResponse(w, defaultService.listAll(), keyService.list(id)));
    }

    @GetMapping("/{id}/keys")
    public ResponseEntity<List<WalletKeyResponse>> keys(@PathVariable UUID id) {
        return ResponseEntity.ok(keyService.list(id).stream().map(this::toKeyResponse).toList());
    }

    /**
     * Records a recovery or cosigner key beside the wallet's primary key: its algorithm, custody and, for a key
     * held elsewhere, its public key. It does not sign; a chain's account model starts using it later. Adding a key
     * to an account changes who may be able to act for it, so it is guarded like the other wallet changes.
     */
    @PostMapping("/{id}/keys")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_KEY_REGISTER")
    public ResponseEntity<WalletKeyResponse> registerKey(
            @PathVariable UUID id,
            @RequestBody @Valid WalletKeyRegisterRequest req,
            Authentication auth,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId) {
        WalletKey saved = keyService.register(id, req.keyType(), parseEnum(WalletKey.Custody.class, req.custodyType()),
                req.keyRef(), req.publicKey(), parseEnum(WalletKey.Role.class, req.role()),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"), approverId);
        return ResponseEntity.status(HttpStatus.CREATED).body(toKeyResponse(saved));
    }

    /** Takes a recorded key out of service, as retired or, with {@code compromised}, as compromised. */
    @PostMapping("/{id}/keys/{keyId}/retire")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_KEY_RETIRE")
    public ResponseEntity<WalletKeyResponse> retireKey(
            @PathVariable UUID id,
            @PathVariable UUID keyId,
            @RequestBody @Valid WalletKeyRetireRequest req,
            Authentication auth,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId) {
        WalletKey saved = keyService.retire(id, keyId, req.compromised(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"), approverId);
        return ResponseEntity.ok(toKeyResponse(saved));
    }

    @GetMapping("/{id}/balances")
    public ResponseEntity<List<WalletBalanceResponse>> getBalances(@PathVariable UUID id) {
        return ResponseEntity.ok(balanceService.getBalances(id));
    }

    @PostMapping("/generate")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_GENERATE")
    public ResponseEntity<WalletResponse> generate(@RequestBody @Valid WalletGenerateRequest req, Authentication auth) {
        OperatorWallet w = walletService.generate(
                req.name(), OperatorWallet.WalletType.valueOf(req.type()),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(w, defaultService.listAll()));
    }

    @RequiresIdempotencyKey
    @PostMapping("/import-raw")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_IMPORT_RAW")
    public ResponseEntity<WalletResponse> importRaw(@RequestBody @Valid WalletImportRawRequest req, Authentication auth) {
        OperatorWallet w = walletService.importRaw(
                req.name(), OperatorWallet.WalletType.valueOf(req.type()), req.privateKey(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(w, defaultService.listAll()));
    }

    @PostMapping("/attach-hsm")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_ATTACH_HSM")
    public ResponseEntity<WalletResponse> attachHsm(
            @RequestBody @Valid WalletAttachHsmRequest req, Authentication auth) {
        OperatorWallet wallet = walletService.attachHsm(
                req.name(), req.keyAlias(), req.address(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(toResponse(wallet, defaultService.listAll()));
    }

    @PostMapping("/attach-kms")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_ATTACH_KMS")
    public ResponseEntity<WalletResponse> attachKms(
            @RequestBody @Valid WalletAttachKmsRequest req, Authentication auth) {
        OperatorWallet wallet = walletService.attachKms(
                req.name(), req.keyVersion(), req.address(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(toResponse(wallet, defaultService.listAll()));
    }

    @PostMapping("/attach-key")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_ATTACH_KEY")
    public ResponseEntity<WalletResponse> attachKey(
            @RequestBody @Valid WalletAttachKeyRequest req, Authentication auth) {
        OperatorWallet wallet = walletService.attachKey(
                req.name(), OperatorWallet.WalletType.valueOf(req.type()),
                OperatorWallet.CustodyType.valueOf(req.custodyType()), req.keyReference(), req.publicKey(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(toResponse(wallet, defaultService.listAll()));
    }

    /** Registers a deployed registry smart account with its ECDSA and post-quantum keys. */
    @PostMapping("/attach-smart-account")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_ATTACH_SMART_ACCOUNT")
    public ResponseEntity<WalletResponse> attachSmartAccount(
            @RequestBody @Valid WalletAttachSmartAccountRequest req, Authentication auth) {
        OperatorWallet wallet = walletService.attachSmartAccount(
                req.name(), req.chainConfigId(), req.address(),
                OperatorWallet.CustodyType.valueOf(req.custodyType()),
                new WalletManagement.SmartAccountKeys(req.ecdsaKeyReference(), req.ecdsaAddress(),
                        req.pqKeyReference(), req.pqPublicKey()),
                req.recoveryPublicKey(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(toResponse(wallet, defaultService.listAll()));
    }

    /** Makes a registry smart account require other keys; returns once the change is mined. */
    @PostMapping("/{id}/rotate-account-keys")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_ROTATE_SMART_ACCOUNT")
    public ResponseEntity<WalletResponse> rotateAccountKeys(
            @PathVariable UUID id, @RequestBody @Valid WalletRotateAccountKeysRequest req, Authentication auth,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId) {
        OperatorWallet wallet = walletService.rotateSmartAccountKeys(
                id, OperatorWallet.CustodyType.valueOf(req.custodyType()),
                keysOf(req), SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"),
                approverId);
        return ResponseEntity.ok(toResponse(wallet, defaultService.listAll()));
    }

    // ── Recovery of a registry smart account ──────────────────────────────────
    // The recovery key is offline. The /digest endpoints answer what it has to sign; they change nothing.

    /** What the account says on chain about its recovery key and a proposed recovery. */
    @GetMapping("/{id}/recovery")
    public ResponseEntity<WalletRecoveryResponse> recovery(@PathVariable UUID id) {
        return ResponseEntity.ok(WalletRecoveryResponse.from(walletService.smartAccountRecovery(id)));
    }

    @PostMapping("/{id}/recovery/key/digest")
    public ResponseEntity<RecoveryDigestResponse> recoveryKeyDigest(
            @PathVariable UUID id, @RequestBody @Valid WalletRecoveryKeyRequest req) {
        return ResponseEntity.ok(new RecoveryDigestResponse(walletService.smartAccountRecoveryKeyDigest(
                id, req.recoveryPublicKey(), req.delaySeconds())));
    }

    /** Sets, replaces or (without a key) removes the account's recovery key. Needs both current keys. */
    @PostMapping("/{id}/recovery/key")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_RECOVERY_KEY")
    public ResponseEntity<WalletResponse> setRecoveryKey(
            @PathVariable UUID id, @RequestBody @Valid WalletRecoveryKeyRequest req, Authentication auth,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId) {
        OperatorWallet wallet = walletService.setSmartAccountRecoveryKey(
                id, req.recoveryPublicKey(), req.delaySeconds(), req.signature(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"), approverId);
        return ResponseEntity.ok(toResponse(wallet, defaultService.listAll()));
    }

    @PostMapping("/{id}/recovery/digest")
    public ResponseEntity<RecoveryDigestResponse> recoveryDigest(
            @PathVariable UUID id, @RequestBody @Valid WalletRotateAccountKeysRequest req) {
        return ResponseEntity.ok(new RecoveryDigestResponse(walletService.smartAccountRecoveryDigest(
                id, OperatorWallet.CustodyType.valueOf(req.custodyType()), keysOf(req))));
    }

    /** Proposes new keys, authorised by the recovery key's signature. The account's delay starts. */
    @PostMapping("/{id}/recovery/propose")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_RECOVERY_PROPOSE")
    public ResponseEntity<WalletResponse> proposeRecovery(
            @PathVariable UUID id, @RequestBody @Valid WalletProposeRecoveryRequest req, Authentication auth,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId) {
        OperatorWallet wallet = walletService.proposeSmartAccountRecovery(
                id, OperatorWallet.CustodyType.valueOf(req.keys().custodyType()), keysOf(req.keys()),
                req.signature(), SecurityUtils.extractUserId(auth),
                SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"), approverId);
        return ResponseEntity.ok(toResponse(wallet, defaultService.listAll()));
    }

    /** Puts the proposed keys in place once the delay has passed; returns once that is mined. */
    @PostMapping("/{id}/recovery/execute")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_RECOVERY_EXECUTE")
    public ResponseEntity<WalletResponse> executeRecovery(
            @PathVariable UUID id, @RequestBody @Valid WalletRotateAccountKeysRequest req, Authentication auth,
            @RequestAttribute(name = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId) {
        OperatorWallet wallet = walletService.executeSmartAccountRecovery(
                id, OperatorWallet.CustodyType.valueOf(req.custodyType()), keysOf(req),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"), approverId);
        return ResponseEntity.ok(toResponse(wallet, defaultService.listAll()));
    }

    /** Refuses a proposed recovery. Protective, so one step-up is enough; needs both current keys. */
    @PostMapping("/{id}/recovery/cancel")
    @RequiresStepUp(reason = "WALLET_RECOVERY_CANCEL")
    public ResponseEntity<WalletResponse> cancelRecovery(@PathVariable UUID id, Authentication auth) {
        OperatorWallet wallet = walletService.cancelSmartAccountRecovery(
                id, SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.ok(toResponse(wallet, defaultService.listAll()));
    }

    private static WalletManagement.SmartAccountKeys keysOf(WalletRotateAccountKeysRequest req) {
        return new WalletManagement.SmartAccountKeys(req.ecdsaKeyReference(), req.ecdsaAddress(),
                req.pqKeyReference(), req.pqPublicKey());
    }

    /** Registers a Canton party (new or existing) as a wallet; the participant holds its keys. */
    @RequiresIdempotencyKey
    @PostMapping("/canton-party")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_CANTON_PARTY")
    public ResponseEntity<WalletResponse> registerCantonParty(
            @RequestBody @Valid WalletCantonPartyRequest req, Authentication auth) {
        OperatorWallet wallet = walletService.registerCantonParty(
                req.name(), req.chainConfigId(), req.partyId(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(toResponse(wallet, defaultService.listAll()));
    }

    @RequiresIdempotencyKey
    @PostMapping(value = "/import-keystore", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_IMPORT_KEYSTORE")
    public ResponseEntity<WalletResponse> importKeystore(
            @RequestParam String name,
            @RequestParam String password,
            @RequestParam("file") MultipartFile file,
            Authentication auth) throws IOException {
        String keystoreJson = new String(file.getBytes(), StandardCharsets.UTF_8);
        OperatorWallet w = walletService.importKeystore(name, keystoreJson, password,
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.status(HttpStatus.CREATED).body(toResponse(w, defaultService.listAll()));
    }

    /**
     * Produces a password-encrypted keystore of an operator signing key — an offline-bruteable
     * export of key material. Guarded by fresh step-up MFA plus a second approver (4-eyes,
     * GwG §25k / MaRisk AT 4.3.1): a single compromised admin session must not be able to
     * exfiltrate the keys that control every deployed security.
     */
    @de.makibytes.registerwerk.idempotency.api.NoIdempotencyReplay
    @PostMapping("/{id}/export-keystore")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_KEYSTORE_EXPORT")
    public ResponseEntity<byte[]> exportKeystore(
            @PathVariable UUID id,
            @RequestBody @Valid WalletExportRequest req,
            Authentication auth) {
        String json = walletService.exportKeystore(id, req.password(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        String filename = "wallet-" + id + ".json";

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setContentDisposition(ContentDisposition.attachment().filename(filename).build());
        return new ResponseEntity<>(bytes, headers, HttpStatus.OK);
    }

    /**
     * Raw private-key export has been removed (B2 security hardening).
     * Key material must be recovered via the KMS break-glass procedure or offline Shamir shares.
     * See docs/operator/dr/runbook.md for the break-glass procedure.
     */
    @PostMapping("/{id}/export-raw")
    public ResponseEntity<String> exportRaw(@PathVariable UUID id) {
        return ResponseEntity.status(org.springframework.http.HttpStatus.GONE)
                .body("Raw key export is disabled. Use the KMS break-glass procedure. " +
                      "See docs/operator/dr/runbook.md.");
    }

    @PatchMapping("/{id}")
    public ResponseEntity<WalletResponse> rename(
            @PathVariable UUID id,
            @RequestBody @Valid WalletRenameRequest req,
            Authentication auth) {
        OperatorWallet w = walletService.rename(id, req.name(),
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.ok(toResponse(w, defaultService.listAll()));
    }

    /**
     * Destroys an operator signing key. Guarded by step-up MFA plus a second approver
     * (4-eyes): losing the key that controls a deployed security must not be a one-click,
     * single-actor operation. P4C-5: a soft delete (key kept for the retention window); refused for
     * a chain default or a key that ever signed on chain — hand the authority over first.
     */
    @DeleteMapping("/{id}")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_DELETE")
    public ResponseEntity<Void> delete(
            @PathVariable UUID id,
            @RequestAttribute(value = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId,
            Authentication auth) {
        walletService.delete(id, SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"), approverId);
        return ResponseEntity.noContent().build();
    }

    /** Reverses a soft delete inside the retention window (key material is still stored). */
    @PostMapping("/{id}/restore")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_RESTORE")
    public ResponseEntity<WalletResponse> restore(
            @PathVariable UUID id,
            @RequestAttribute(value = StepUpAttributes.DUAL_CONTROL_APPROVER_ID, required = false) UUID approverId,
            Authentication auth) {
        OperatorWallet w = walletService.restore(id, SecurityUtils.extractUserId(auth),
                SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"), approverId);
        return ResponseEntity.ok(toResponse(w, defaultService.listAll()));
    }

    /**
     * Re-wraps a single wallet's DEK under whatever KEK version is currently active — this is
     * the caller for {@code KekProvider.rewrap()}, for deliberate rotation (e.g. after a
     * suspected KEK compromise), not a key-material change.
     */
    @PostMapping("/{id}/rotate-kek")
    @RequiresStepUp(reason = "WALLET_KEK_ROTATION")
    public ResponseEntity<Map<String, Boolean>> rotateKek(@PathVariable UUID id, Authentication auth) {
        boolean rotated = walletService.rotateKek(
                id, SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.ok(Map.of("rotated", rotated));
    }

    /**
     * Rotates every wallet's DEK in one pass — for an operator responding to a suspected
     * KEK compromise across the whole fleet. Second-approver gated: this touches every
     * wallet's storage in a single call, a materially larger blast radius than one wallet.
     */
    @PostMapping("/rotate-kek-all")
    @RequiresStepUp(requireSecondApprover = true, reason = "WALLET_KEK_ROTATION_ALL")
    public ResponseEntity<Map<String, Object>> rotateAllKeks(Authentication auth) {
        List<UUID> rotated = walletService.rotateAllKeks(
                SecurityUtils.extractUserId(auth), SecurityUtils.primaryRole(auth, "REGISTRY_ADMIN"));
        return ResponseEntity.ok(Map.of("rotatedWalletIds", rotated, "rotatedCount", rotated.size()));
    }

    // ── Helper ────────────────────────────────────────────────────────────────

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String value) {
        try {
            return Enum.valueOf(type, value.strip().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("'" + value + "' is not one of "
                    + java.util.Arrays.toString(type.getEnumConstants()));
        }
    }

    private WalletKeyResponse toKeyResponse(WalletKey k) {
        AlgorithmId algorithm = k.algorithm();
        AlgorithmState state = keyService.stateOf(k);
        return new WalletKeyResponse(
                k.getId(), k.getKeyType(),
                algorithm == null ? null : algorithm.family().name(),
                algorithm != null && algorithm.quantumResistant(),
                state == null ? null : state.name(),
                k.getCustody().name(), k.getKeyRef(),
                k.getPublicKey() == null ? null : java.util.HexFormat.of().formatHex(k.getPublicKey()),
                k.getRole().name(), k.getState().name(), k.getCreatedAt(), k.getRetiredAt());
    }

    private WalletResponse toResponse(OperatorWallet w, List<WalletChainDefault> allDefaults) {
        return toResponse(w, allDefaults, keyService.list(w.getId()));
    }

    private WalletResponse toResponse(OperatorWallet w, List<WalletChainDefault> allDefaults, List<WalletKey> keys) {
        List<WalletChainDefault> mine = allDefaults.stream()
                .filter(d -> d.getWallet().getId().equals(w.getId()))
                .toList();
        List<UUID> defaultForChains = mine.stream().map(WalletChainDefault::getChainConfigId).distinct()
                .collect(Collectors.toList());
        List<WalletRoleAssignmentResponse> roles = mine.stream()
                .map(d -> new WalletRoleAssignmentResponse(d.getChainConfigId(), d.getRole().name()))
                .toList();
        return new WalletResponse(
                w.getId(), w.getName(), w.getType().name(), w.getAccountModel().name(), w.getAddress(),
                w.getCustodyType().name(), w.getKeyReference(),
                defaultForChains, roles, keys.stream().map(this::toKeyResponse).toList(),
                w.getCreatedAt(), w.getUpdatedAt());
    }
}
