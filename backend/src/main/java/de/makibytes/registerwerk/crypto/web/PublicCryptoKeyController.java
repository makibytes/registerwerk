package de.makibytes.registerwerk.crypto.web;

import de.makibytes.registerwerk.crypto.internal.CryptoKeyService;
import de.makibytes.registerwerk.crypto.web.dto.PublicCryptoKeyResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * The public keys of every key that ever signed evidence, with its state, so an auditor can check an export without
 * trusting the application's own database dump. Public keys only; the history is never shortened.
 */
@RestController
@RequestMapping("/api/v1/public/crypto")
public class PublicCryptoKeyController {

    private final CryptoKeyService keys;

    PublicCryptoKeyController(CryptoKeyService keys) {
        this.keys = keys;
    }

    @GetMapping("/keys")
    public List<PublicCryptoKeyResponse> keys() {
        return keys.list().stream().map(PublicCryptoKeyResponse::from).toList();
    }
}
