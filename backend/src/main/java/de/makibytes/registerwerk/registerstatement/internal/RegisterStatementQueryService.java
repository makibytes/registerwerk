package de.makibytes.registerwerk.registerstatement.internal;

import de.makibytes.registerwerk.asset.api.Asset;
import de.makibytes.registerwerk.asset.api.AssetRepository;
import de.makibytes.registerwerk.customer.api.LegalEntity;
import de.makibytes.registerwerk.customer.api.LegalEntityRepository;
import de.makibytes.registerwerk.registerstatement.api.DeliveryStatus;
import de.makibytes.registerwerk.registerstatement.api.RegisterStatement;
import de.makibytes.registerwerk.registerstatement.api.RegisterStatementRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Issued statements, with the asset and holder names the screens show. Reads only. */
@Service
@Transactional(readOnly = true)
public class RegisterStatementQueryService {

    private final RegisterStatementRepository statements;
    private final AssetRepository assets;
    private final LegalEntityRepository entities;

    RegisterStatementQueryService(RegisterStatementRepository statements, AssetRepository assets,
                                  LegalEntityRepository entities) {
        this.statements = statements;
        this.assets = assets;
        this.entities = entities;
    }

    /** Names are null when the asset or the company no longer resolves; the statement is listed all the same. */
    public record Listed(RegisterStatement statement, String assetName, String isin, String investorName) {}

    /** Every statement, newest first; narrowed to one delivery status when given. */
    public Page<Listed> all(DeliveryStatus deliveryStatus, Pageable pageable) {
        return named(deliveryStatus == null
                ? statements.findAllByOrderByIssuedAtDesc(pageable)
                : statements.findByDeliveryStatusOrderByIssuedAtDesc(deliveryStatus, pageable));
    }

    public Page<Listed> ofInvestor(UUID investorEntityId, Pageable pageable) {
        if (investorEntityId == null) {
            return Page.empty(pageable);
        }
        return named(statements.findByInvestorIdOrderByIssuedAtDesc(investorEntityId, pageable));
    }

    public Listed named(RegisterStatement statement) {
        Asset asset = assets.findById(statement.getAssetId()).orElse(null);
        LegalEntity investor = entities.findById(statement.getInvestorId()).orElse(null);
        return listed(statement, asset, investor);
    }

    private Page<Listed> named(Page<RegisterStatement> page) {
        Map<UUID, Asset> assetsById = assets
                .findAllById(page.stream().map(RegisterStatement::getAssetId).distinct().toList())
                .stream().collect(Collectors.toMap(Asset::getId, Function.identity()));
        Map<UUID, LegalEntity> investorsById = entities
                .findAllById(page.stream().map(RegisterStatement::getInvestorId).distinct().toList())
                .stream().collect(Collectors.toMap(LegalEntity::getId, Function.identity()));
        return page.map(s -> listed(s, assetsById.get(s.getAssetId()), investorsById.get(s.getInvestorId())));
    }

    private static Listed listed(RegisterStatement statement, Asset asset, LegalEntity investor) {
        return new Listed(statement,
                asset != null ? asset.getName() : null,
                asset != null ? asset.getIsin() : null,
                investor != null ? investor.getCurrentName() : null);
    }
}
