package de.makibytes.registerwerk.asset.internal;

import de.makibytes.registerwerk.asset.api.BondRepayments;
import de.makibytes.registerwerk.asset.events.BondNominalRepaidEvent;
import de.makibytes.registerwerk.deployment.api.AssetBondTerms;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@Service
class BondRepaymentService implements BondRepayments {

    private final AssetBondTermsRepository bondTerms;
    private final CouponScheduleService coupons;
    private final ApplicationEventPublisher events;

    BondRepaymentService(AssetBondTermsRepository bondTerms, CouponScheduleService coupons,
                         ApplicationEventPublisher events) {
        this.bondTerms = bondTerms;
        this.coupons = coupons;
        this.events = events;
    }

    @Override
    @Transactional
    public void repay(UUID assetId, LocalDate paymentDate, BigDecimal amountPerUnit, UUID corporateActionId,
                      UUID actorId, String actorRole) {
        AssetBondTerms terms = bondTerms.findById(assetId)
                .orElseThrow(() -> new EntityNotFoundException("AssetBondTerms", assetId));
        BigDecimal before = terms.getOutstandingNominal();
        terms.addRepayment(paymentDate, amountPerUnit, corporateActionId);
        BigDecimal outstanding = terms.getOutstandingNominal();
        if (outstanding.compareTo(before) == 0) {
            return;
        }
        bondTerms.save(terms);
        int recalculated = coupons.recalculate(terms);
        events.publishEvent(new BondNominalRepaidEvent(assetId, actorId, actorRole, corporateActionId,
                paymentDate, amountPerUnit, outstanding, recalculated));
    }
}
