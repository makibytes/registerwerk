package de.makibytes.registerwerk.wallet.api;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * Maps a chain and a role to the wallet that currently holds that role there. The primary key
 * {@code (chain_config_id, role)} enforces exactly one default wallet per chain and role.
 */
@Entity
@Table(name = "wallet_chain_default")
@IdClass(WalletChainDefault.Key.class)
public class WalletChainDefault {

    /** The identity of a default: one wallet per role on each chain. */
    public record Key(UUID chainConfigId, WalletRole role) implements java.io.Serializable {}

    @Id
    @Column(name = "chain_config_id")
    private UUID chainConfigId;

    @Id
    @Enumerated(EnumType.STRING)
    @Column(name = "role", length = 30)
    private WalletRole role = WalletRole.DEPLOYER;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "chain_config_id", insertable = false, updatable = false)
    private ChainConfig chainConfig;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "wallet_id", nullable = false)
    private OperatorWallet wallet;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt = Instant.now();

    @Column(name = "updated_by")
    private UUID updatedBy;

    @PreUpdate
    @PrePersist
    void onSave() { this.updatedAt = Instant.now(); }

    // ── Getters & Setters ─────────────────────────────────────────────────────

    public UUID getChainConfigId() { return chainConfigId; }
    public void setChainConfigId(UUID chainConfigId) { this.chainConfigId = chainConfigId; }

    public WalletRole getRole() { return role; }
    public void setRole(WalletRole role) { this.role = role; }

    public ChainConfig getChainConfig() { return chainConfig; }
    /** The chain of a new record; its id is the key, so a saved record can name its chain at once. */
    public void setChain(ChainConfig chain) {
        this.chainConfig = chain;
        this.chainConfigId = chain.getId();
    }

    public OperatorWallet getWallet() { return wallet; }
    public void setWallet(OperatorWallet wallet) { this.wallet = wallet; }

    public Instant getUpdatedAt() { return updatedAt; }

    public UUID getUpdatedBy() { return updatedBy; }
    public void setUpdatedBy(UUID updatedBy) { this.updatedBy = updatedBy; }
}
