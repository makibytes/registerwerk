package de.makibytes.registerwerk.trading.internal;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.math.BigInteger;
import java.time.Instant;
import java.util.UUID;

/**
 * The agreed terms of a trade that settles through the DvP contract. The buyer pays in exactly these, the seller
 * delivers against them, and the register only accepts a chain trade whose terms hash equals {@link #termsHash}.
 * The terms never change once written; only {@link #chainClosed} and {@link #problem} do.
 */
@Entity
@Table(name = "trade_dvp")
public class TradeDvp {

    @Id
    @Column(name = "execution_id")
    private UUID executionId;

    @Column(name = "chain_config_id", nullable = false)
    private UUID chainConfigId;

    @Column(name = "chain_id", nullable = false)
    private long chainId;

    @Column(name = "settlement_contract", nullable = false, length = 42)
    private String settlementContract;

    @Column(name = "client_ref", nullable = false, length = 66)
    private String clientRef;

    @Column(name = "trade_id", nullable = false, length = 66)
    private String tradeId;

    @Column(name = "seller_wallet", nullable = false, length = 42)
    private String sellerWallet;

    @Column(name = "buyer_wallet", nullable = false, length = 42)
    private String buyerWallet;

    @Column(name = "asset_token", nullable = false, length = 42)
    private String assetToken;

    @Column(name = "asset_amount", nullable = false, precision = 78, scale = 0)
    private BigInteger assetAmount;

    @Column(name = "payment_token", nullable = false, length = 42)
    private String paymentToken;

    @Column(name = "payment_amount", nullable = false, precision = 78, scale = 0)
    private BigInteger paymentAmount;

    @Column(name = "payment_decimals", nullable = false)
    private int paymentDecimals;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "terms_hash", nullable = false, length = 66)
    private String termsHash;

    /** The contract can no longer change this trade: nothing left to watch. */
    @Column(name = "chain_closed", nullable = false)
    private boolean chainClosed;

    /** What the chain shows that does not fit the trade; null while everything agrees. */
    @Column(name = "problem", length = 500)
    private String problem;

    protected TradeDvp() {
    }

    TradeDvp(UUID executionId, TradeDvpPlanner.Venue venue, String sellerWallet, String buyerWallet,
             BigInteger assetAmount, BigInteger paymentAmount, Instant expiresAt) {
        this.executionId = executionId;
        this.chainConfigId = venue.chainConfigId();
        this.chainId = venue.chainId();
        this.settlementContract = venue.settlementContract();
        this.sellerWallet = sellerWallet;
        this.buyerWallet = buyerWallet;
        this.assetToken = venue.assetToken();
        this.assetAmount = assetAmount;
        this.paymentToken = venue.paymentToken();
        this.paymentAmount = paymentAmount;
        this.paymentDecimals = venue.paymentDecimals();
        // The contract stores seconds.
        this.expiresAt = Instant.ofEpochSecond(expiresAt.getEpochSecond());
        this.clientRef = DvpTerms.clientRef(executionId);
        this.tradeId = DvpTerms.tradeId(chainId, settlementContract, buyerWallet, clientRef);
        this.termsHash = DvpTerms.termsHash(sellerWallet, buyerWallet, assetToken, assetAmount, paymentToken,
                paymentAmount, this.expiresAt.getEpochSecond());
    }

    public UUID getExecutionId() {
        return executionId;
    }

    public UUID getChainConfigId() {
        return chainConfigId;
    }

    public long getChainId() {
        return chainId;
    }

    public String getSettlementContract() {
        return settlementContract;
    }

    public String getClientRef() {
        return clientRef;
    }

    public String getTradeId() {
        return tradeId;
    }

    public String getSellerWallet() {
        return sellerWallet;
    }

    public String getBuyerWallet() {
        return buyerWallet;
    }

    public String getAssetToken() {
        return assetToken;
    }

    public BigInteger getAssetAmount() {
        return assetAmount;
    }

    public String getPaymentToken() {
        return paymentToken;
    }

    public BigInteger getPaymentAmount() {
        return paymentAmount;
    }

    public int getPaymentDecimals() {
        return paymentDecimals;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public String getTermsHash() {
        return termsHash;
    }

    public boolean isChainClosed() {
        return chainClosed;
    }

    void close() {
        this.chainClosed = true;
    }

    public String getProblem() {
        return problem;
    }

    void setProblem(String problem) {
        this.problem = problem;
    }
}
