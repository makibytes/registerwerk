package de.makibytes.registerwerk.chain.api;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface ChainCryptoCapabilityRepository extends JpaRepository<ChainCryptoCapability, UUID> {

    List<ChainCryptoCapability> findByChainConfigIdOrderByAccountModelAscSchemeAsc(UUID chainConfigId);

    Optional<ChainCryptoCapability> findByChainConfigIdAndAccountModelAndScheme(
            UUID chainConfigId, String accountModel, String scheme);

    List<ChainCryptoCapability> findAllByOrderByChainConfigIdAscAccountModelAscSchemeAsc();
}
