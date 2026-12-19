package de.makibytes.registerwerk.wallet.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

public interface WalletChainDefaultRepository extends JpaRepository<WalletChainDefault, WalletChainDefault.Key> {

    /** Eager-fetches both chainConfig and wallet to avoid LazyInitializationException in controllers. */
    @Query("SELECT d FROM WalletChainDefault d JOIN FETCH d.chainConfig JOIN FETCH d.wallet "
            + "WHERE d.chainConfigId = :chainConfigId AND d.role = :role")
    Optional<WalletChainDefault> findByChainConfigIdAndRole(UUID chainConfigId, WalletRole role);

    @Query("SELECT d FROM WalletChainDefault d JOIN FETCH d.chainConfig JOIN FETCH d.wallet "
            + "WHERE d.chainConfigId = :chainConfigId")
    List<WalletChainDefault> findByChainConfigId(UUID chainConfigId);

    @Query("SELECT d FROM WalletChainDefault d JOIN FETCH d.chainConfig JOIN FETCH d.wallet WHERE d.wallet.id = :walletId")
    List<WalletChainDefault> findByWallet_Id(UUID walletId);

    @Query("SELECT d FROM WalletChainDefault d JOIN FETCH d.chainConfig JOIN FETCH d.wallet")
    List<WalletChainDefault> findAllWithAssociations();

    /** The EVM chains that have a default wallet for {@code role}, in a stable order. */
    @Query("SELECT d FROM WalletChainDefault d JOIN FETCH d.chainConfig JOIN FETCH d.wallet "
            + "WHERE d.role = :role AND d.chainConfig.chainType = "
            + "de.makibytes.registerwerk.chain.api.ChainConfig.ChainType.EVM ORDER BY d.chainConfig.identifier")
    List<WalletChainDefault> findEvmDefaults(WalletRole role);
}
