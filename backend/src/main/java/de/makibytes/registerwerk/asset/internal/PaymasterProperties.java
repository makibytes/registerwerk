package de.makibytes.registerwerk.asset.internal;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/**
 * Voucher-issuer settings for {@code EwpgPaymaster} (contracts/src/ecosystem/EwpgPaymaster.sol).
 *
 * <p>The voucher signer's address is what each on-chain policy registers as its {@code policySigner}.
 * It must never be the claim-signing (trusted-issuer) wallet: a voucher key can spend sponsorship
 * budget, a claim key vouches for KYC — keeping them apart is domain separation, on top of the
 * {@code VOUCHER_TYPEHASH} tag in the digest itself. The key is an EVM wallet of the wallet module
 * ({@link #voucherSignerWalletId}), so it can sit in an HSM or a cloud KMS like every other signing
 * key; {@link #voucherSignerKey} is a raw development key that production mode refuses. Neither set
 * disables voucher issuance (fail closed — the customer UI then falls back to a self-paid transaction).
 */
@Component
@ConfigurationProperties(prefix = "registerwerk.paymaster")
public class PaymasterProperties {

    /**
     * Development only: hex secp256k1 private key of the voucher signer, read from the environment.
     * Refused in production mode; use {@link #voucherSignerWalletId}.
     */
    private String voucherSignerKey = "";

    /**
     * Id of the EVM operator wallet (software keystore, PKCS#11 or cloud KMS custody) that signs vouchers.
     * Takes precedence over {@link #voucherSignerKey}. Blank (with no key) = sponsorship unavailable.
     */
    private UUID voucherSignerWalletId;

    /** How long a signed voucher stays valid ({@code validUntil = now + this}). */
    private long voucherValiditySeconds = 300;

    /** Highest {@code maxFeePerGas} a voucher is issued for; signed into the voucher as its cap. */
    private BigInteger maxFeePerGasCapWei = BigInteger.valueOf(50_000_000_000L);

    /** Upper bound on the summed gas limits of one sponsored UserOperation. */
    private long maxTotalGas = 3_000_000;

    /**
     * Share of a policy's {@code monthlyCapEth} one legal entity may consume per month (0..1),
     * so a single organisation cannot exhaust an issuer's budget for every other holder.
     */
    private BigDecimal entityMonthlyCapShare = new BigDecimal("0.10");

    /** EwpgPaymaster address per chain identifier (e.g. {@code ethereum-testnet}). */
    private Map<String, String> addresses = new HashMap<>();

    /** Paymaster address for the chain identifier, or null when none is configured. */
    public String addressFor(String chainIdentifier) {
        if (chainIdentifier == null) return null;
        String address = addresses.get(chainIdentifier.toLowerCase().replace('_', '-'));
        return address == null || address.isBlank() ? null : address;
    }

    public boolean isVoucherSigningEnabled() {
        return voucherSignerWalletId != null || (voucherSignerKey != null && !voucherSignerKey.isBlank());
    }

    public UUID getVoucherSignerWalletId() { return voucherSignerWalletId; }
    public void setVoucherSignerWalletId(UUID voucherSignerWalletId) { this.voucherSignerWalletId = voucherSignerWalletId; }

    public String getVoucherSignerKey() { return voucherSignerKey; }
    public void setVoucherSignerKey(String voucherSignerKey) { this.voucherSignerKey = voucherSignerKey; }

    public long getVoucherValiditySeconds() { return voucherValiditySeconds; }
    public void setVoucherValiditySeconds(long voucherValiditySeconds) { this.voucherValiditySeconds = voucherValiditySeconds; }

    public BigInteger getMaxFeePerGasCapWei() { return maxFeePerGasCapWei; }
    public void setMaxFeePerGasCapWei(BigInteger maxFeePerGasCapWei) { this.maxFeePerGasCapWei = maxFeePerGasCapWei; }

    public long getMaxTotalGas() { return maxTotalGas; }
    public void setMaxTotalGas(long maxTotalGas) { this.maxTotalGas = maxTotalGas; }

    public BigDecimal getEntityMonthlyCapShare() { return entityMonthlyCapShare; }
    public void setEntityMonthlyCapShare(BigDecimal entityMonthlyCapShare) { this.entityMonthlyCapShare = entityMonthlyCapShare; }

    public Map<String, String> getAddresses() { return addresses; }
    public void setAddresses(Map<String, String> addresses) { this.addresses = addresses; }
}
