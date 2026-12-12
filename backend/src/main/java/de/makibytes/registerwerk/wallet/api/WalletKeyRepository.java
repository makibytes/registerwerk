package de.makibytes.registerwerk.wallet.api;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface WalletKeyRepository extends JpaRepository<WalletKey, UUID> {

    List<WalletKey> findByWalletIdOrderByCreatedAtAsc(UUID walletId);

    List<WalletKey> findByWalletIdIn(Collection<UUID> walletIds);

    Optional<WalletKey> findByWalletIdAndRoleAndState(UUID walletId, WalletKey.Role role, WalletKey.State state);
}
