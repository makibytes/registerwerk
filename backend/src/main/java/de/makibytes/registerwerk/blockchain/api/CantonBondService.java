package de.makibytes.registerwerk.blockchain.api;

import de.makibytes.registerwerk.shared.IsolatedTransactionExecutor;
import com.daml.ledger.javaapi.data.Bool;
import com.daml.ledger.javaapi.data.CreateCommand;
import com.daml.ledger.javaapi.data.DamlEnum;
import com.daml.ledger.javaapi.data.DamlList;
import com.daml.ledger.javaapi.data.Date;
import com.daml.ledger.javaapi.data.DamlRecord;
import com.daml.ledger.javaapi.data.ExerciseCommand;
import com.daml.ledger.javaapi.data.Identifier;
import com.daml.ledger.javaapi.data.Numeric;
import com.daml.ledger.javaapi.data.Party;
import com.daml.ledger.javaapi.data.Text;
import com.daml.ledger.javaapi.data.Value;
import de.makibytes.registerwerk.blockchain.events.CantonBondCalledEvent;
import de.makibytes.registerwerk.blockchain.events.CantonBondCreatedEvent;
import de.makibytes.registerwerk.blockchain.events.CantonBondRedeemedEvent;
import de.makibytes.registerwerk.blockchain.events.CantonCouponPaidEvent;
import de.makibytes.registerwerk.blockchain.events.CantonFloatingRateFixedEvent;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetBondTerms;
import de.makibytes.registerwerk.deployment.api.AssetBondTermsRepository;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.BondStatus;
import de.makibytes.registerwerk.deployment.api.TokenStandard;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Registerwerk's Daml bond lifecycle on Canton ({@code daml/daml/Registerwerk/Bond}). Creating a bond also
 * creates its instrument's registry rules, so bond positions are CIP-0056 holdings that
 * {@link CantonTokenService} issues, corrects and cancels. The bond contract records terms and lifecycle;
 * it moves neither cash nor holdings.
 *
 * <p>The templates are encoded by hand: when their arguments change, change this encoder with them
 * ({@code CantonBondEncodingTest} pins the layout, {@code CantonSandboxIT} runs it on a participant).
 * Every non-terminal choice replaces the contract, so the live contract is looked up on the ledger before
 * each choice.
 */
@Service
public class CantonBondService implements CantonBondOperations {

    private static final Logger log = LoggerFactory.getLogger(CantonBondService.class);

    /** Package-name reference (Ledger API 3.4+ accepts no package hashes). */
    private static final String BOND_PACKAGE = "#" + CantonRegistryModel.PACKAGE_NAME;

    private final CantonLedgerAccess ledger;
    private final AssetLookupPort assetLookupPort;
    private final AssetBondTermsRepository bondTermsRepository;
    private final ApplicationEventPublisher eventPublisher;
    private final IsolatedTransactionExecutor isolated;

    CantonBondService(CantonLedgerAccess ledger, AssetLookupPort assetLookupPort,
                      AssetBondTermsRepository bondTermsRepository, ApplicationEventPublisher eventPublisher,
                      IsolatedTransactionExecutor isolated) {
        this.ledger = ledger;
        this.assetLookupPort = assetLookupPort;
        this.bondTermsRepository = bondTermsRepository;
        this.eventPublisher = eventPublisher;
        this.isolated = isolated;
    }

    // ── Bond instrument creation ──────────────────────────────────────────────

    @Override
    public CompletableFuture<TokenDeploymentResult> createFixedBond(
            UUID assetId, Network network, String issuerPartyId, BondCreationTerms terms,
            UUID actorId, String actorRole) {
        return create("FixedRateBond", "FIXED", assetId, network, issuerPartyId, terms, actorId, actorRole,
                bt -> new DamlRecord.Field[] {
                        f("couponRate", new Numeric(bt.getCouponRate() != null ? bt.getCouponRate() : BigDecimal.ZERO))});
    }

    @Override
    public CompletableFuture<TokenDeploymentResult> createFloatingBond(
            UUID assetId, Network network, String issuerPartyId, BondCreationTerms terms,
            UUID actorId, String actorRole) {
        return create("FloatingRateBond", "FLOATING", assetId, network, issuerPartyId, terms, actorId, actorRole,
                bt -> new DamlRecord.Field[] {
                        f("referenceRate", new Text(bt.getReferenceRate() != null ? bt.getReferenceRate() : "")),
                        f("spread", new Numeric(bt.getSpread() != null ? bt.getSpread() : BigDecimal.ZERO)),
                        f("latestFixedRate", com.daml.ledger.javaapi.data.DamlOptional.EMPTY)});
    }

    @Override
    public CompletableFuture<TokenDeploymentResult> createZeroBond(
            UUID assetId, Network network, String issuerPartyId, BondCreationTerms terms,
            UUID actorId, String actorRole) {
        // Falls back to 100% of face value only when issuePrice is unset: a discount-priced zero-coupon
        // bond must be recorded at its real issue price, which is the investor's whole return.
        return create("ZeroCouponBond", "ZERO_COUPON", assetId, network, issuerPartyId, terms, actorId, actorRole,
                bt -> new DamlRecord.Field[] {
                        f("issuePrice", new Numeric(bt.getIssuePrice() != null ? bt.getIssuePrice() : BigDecimal.ONE))});
    }

    private CompletableFuture<TokenDeploymentResult> create(
            String entity, String kind, UUID assetId, Network network, String issuerPartyId,
            BondCreationTerms override, UUID actorId, String actorRole,
            java.util.function.Function<AssetBondTerms, DamlRecord.Field[]> couponFields) {
        String name = assetLookupPort.findById(assetId)
                .orElseThrow(() -> new EntityNotFoundException("Asset", assetId)).name();
        return ledger.onNewInstrument(network, target -> {
            AssetBondTerms terms = requireBondTerms(assetId, override);
            CantonInstrument instrument = CantonInstrument.of(target.registryParty(), assetId);
            CantonTokenService.requireNoRules(target, instrument);
            // The issuer observes the record; without a party of its own, the registry stands in.
            String issuer = issuerPartyId == null || issuerPartyId.isBlank()
                    ? instrument.admin() : issuerPartyId.strip();
            DamlRecord bond = bondRecord(assetId, instrument.admin(), issuer, terms, couponFields.apply(terms));
            String updateId = target.client().submit(List.of(instrument.admin()), List.of(
                    CantonRegistryModel.createRules(instrument, name),
                    new CreateCommand(id(entity), bond))).getUpdateId();
            eventPublisher.publishEvent(new CantonBondCreatedEvent(null, actorId, actorRole, kind,
                    Map.of("assetId", assetId.toString(), "network", network.name(),
                            "instrument", instrument.address(), "updateId", updateId)));
            log.info("{} created: assetId={} updateId={}", entity, assetId, updateId);
            return new TokenDeploymentResult(updateId, instrument.address());
        });
    }

    // ── Lifecycle operations ──────────────────────────────────────────────────

    @Override
    public CompletableFuture<String> payCoupon(
            UUID deploymentId, Instant paymentDate, BigDecimal amountPerUnit, UUID actorId) {
        return ledger.onDeployment(deploymentId, target -> {
            String updateId = exercise(target, "PayCoupon",
                    f("paymentDate", date(paymentDate)),
                    f("amountPerUnit", new Numeric(amountPerUnit)),
                    f("txRef", new Text(deploymentId + "-coupon-" + paymentDate.getEpochSecond())));
            eventPublisher.publishEvent(new CantonCouponPaidEvent(deploymentId, actorId,
                    LocalDate.ofInstant(paymentDate, ZoneOffset.UTC), amountPerUnit, updateId));
            return updateId;
        });
    }

    @Override
    public CompletableFuture<String> fixFloatingRate(
            UUID deploymentId, BigDecimal rate, Instant fixingDate, UUID actorId) {
        return ledger.onDeployment(deploymentId, target -> {
            String updateId = exercise(target, "FixRate",
                    f("fixingDate", date(fixingDate)),
                    f("rate", new Numeric(rate)));
            eventPublisher.publishEvent(new CantonFloatingRateFixedEvent(deploymentId, actorId, rate, fixingDate));
            return updateId;
        });
    }

    @Override
    public CompletableFuture<String> redeem(UUID deploymentId, Instant maturityDate, UUID actorId) {
        return ledger.onDeployment(deploymentId, target -> {
            String updateId = exercise(target, "Redeem", f("redemptionDate", date(maturityDate)));
            recordEnd(target, BondStatus.REDEEMED, new CantonBondRedeemedEvent(deploymentId, actorId, maturityDate));
            return updateId;
        });
    }

    @Override
    public CompletableFuture<String> earlyCall(
            UUID deploymentId, Instant callDate, BigDecimal callPrice, UUID actorId) {
        return ledger.onDeployment(deploymentId, target -> {
            String updateId = exercise(target, "EarlyCall",
                    f("callDate", date(callDate)),
                    f("callPrice", new Numeric(callPrice)));
            recordEnd(target, BondStatus.CALLED, new CantonBondCalledEvent(deploymentId, actorId, callDate, callPrice));
            return updateId;
        });
    }

    /** Exercises {@code choice} on the asset's live bond contract. */
    private String exercise(CantonLedgerAccess.Deployed target, String choice, DamlRecord.Field... arguments) {
        UUID assetId = target.deployment().getAssetId();
        Identifier template = bondTemplateId(assetId);
        String contractId = CantonLedgerAccess.exactlyOne(
                target.client().activeContracts(target.instrument().admin(), template).stream()
                        .filter(c -> c.arguments().getFieldsMap().get("assetId") instanceof Text text
                                && assetId.toString().equals(text.getValue()))
                        .toList(),
                template.getEntityName() + " contracts of asset " + assetId).contractId();
        return target.client().submit(List.of(target.instrument().admin()),
                List.of(new ExerciseCommand(template, contractId, choice, rec(arguments)))).getUpdateId();
    }

    /**
     * Records the ledger's result and announces it in one transaction. Ledger operations run on their own thread,
     * and an event published outside a transaction never reaches its after-commit listeners.
     */
    private void recordEnd(CantonLedgerAccess.Deployed target, BondStatus status, Object event) {
        isolated.run(() -> {
            markEnded(target, status);
            eventPublisher.publishEvent(event);
        });
    }

    private void markEnded(CantonLedgerAccess.Deployed target, BondStatus status) {
        bondTermsRepository.findById(target.deployment().getAssetId()).ifPresent(terms -> {
            terms.setBondStatus(status);
            bondTermsRepository.save(terms);
        });
    }

    // ── Helpers ───────────────────────────────────────────────────────────────

    private AssetBondTerms requireBondTerms(UUID assetId, BondCreationTerms override) {
        if (override != null) {
            AssetBondTerms bt = bondTermsRepository.findById(assetId).orElseGet(() -> {
                AssetBondTerms n = new AssetBondTerms();
                n.setAssetId(assetId);
                return n;
            });
            if (override.faceValue()    != null) bt.setFaceValue(override.faceValue());
            if (override.currencyIso()  != null) bt.setCurrencyIso(override.currencyIso());
            if (override.issueDate()    != null) bt.setIssueDate(LocalDate.parse(override.issueDate()));
            if (override.maturityDate() != null) bt.setMaturityDate(LocalDate.parse(override.maturityDate()));
            if (override.couponRate()   != null) bt.setCouponRate(override.couponRate());
            if (override.referenceRate()!= null) bt.setReferenceRate(override.referenceRate());
            if (override.spread()       != null) bt.setSpread(override.spread());
            if (override.dayCount()     != null) {
                bt.setDayCount(de.makibytes.registerwerk.deployment.api.DayCountConvention
                        .valueOf(override.dayCount()));
            }
            if (override.paymentFrequency() != null) {
                bt.setPaymentFrequency(de.makibytes.registerwerk.deployment.api.PaymentFrequency
                        .valueOf(override.paymentFrequency()));
            }
            bt.setCallable(override.callable());
            if (override.issuePrice()   != null) bt.setIssuePrice(override.issuePrice());
            return bondTermsRepository.save(bt);
        }
        return bondTermsRepository.findById(assetId)
                .orElseThrow(() -> new IllegalStateException(
                        "Bond terms not found for assetId=" + assetId +
                        ". Create them via POST /api/v1/assets/{id}/bond-terms before deploying."));
    }

    private Identifier bondTemplateId(UUID assetId) {
        TokenStandard std = assetLookupPort.findById(assetId)
                .orElseThrow(() -> new EntityNotFoundException("Asset", assetId))
                .tokenStandard();
        String entity = switch (std) {
            case DAML_BOND_FIXED    -> "FixedRateBond";
            case DAML_BOND_FLOATING -> "FloatingRateBond";
            case DAML_BOND_ZERO     -> "ZeroCouponBond";
            default -> throw new IllegalArgumentException("Not a DAML bond asset: " + assetId);
        };
        return id(entity);
    }

    static Identifier id(String entity) {
        String module = switch (entity) {
            case "FixedRateBond" -> "Registerwerk.Bond.FixedBond";
            case "FloatingRateBond" -> "Registerwerk.Bond.FloatingBond";
            case "ZeroCouponBond" -> "Registerwerk.Bond.ZeroBond";
            default -> throw new IllegalArgumentException("Unknown Registerwerk bond template: " + entity);
        };
        return new Identifier(BOND_PACKAGE, module, entity);
    }

    /** Builds a DamlRecord with the bond common fields plus any additional fields. */
    static DamlRecord bondRecord(
            UUID assetId,
            String registryParty,
            String issuerPartyId,
            AssetBondTerms terms,
            DamlRecord.Field... extra) {
        List<DamlRecord.Field> fields = new java.util.ArrayList<>(List.of(
                f("assetId",           new Text(assetId.toString())),
                f("registryAdmin",     new Party(registryParty)),
                f("issuer",            new Party(issuerPartyId)),
                f("regulatorObserver", new Party(registryParty)),
                f("terms",             bondTermsRecord(terms))
        ));
        fields.addAll(List.of(extra));
        return new DamlRecord(fields);
    }

    private static DamlRecord bondTermsRecord(AssetBondTerms terms) {
        requireCompleteTerms(terms);
        List<Value> callEntries = terms.getCallSchedule() == null
                ? List.of()
                : terms.getCallSchedule().stream()
                        .<Value>map(CantonBondService::callEntryRecord)
                        .toList();
        return rec(
                f("assetId", new Text(terms.getAssetId().toString())),
                f("faceValue", new Numeric(terms.getFaceValue())),
                f("currencyIso", new Text(terms.getCurrencyIso())),
                f("issueDate", date(terms.getIssueDate())),
                f("maturityDate", date(terms.getMaturityDate())),
                f("dayCount", new DamlEnum(dayCountConstructor(terms.getDayCount()))),
                f("paymentFrequency", new DamlEnum(paymentFrequencyConstructor(terms.getPaymentFrequency()))),
                f("callable", Bool.of(terms.isCallable())),
                f("callSchedule", DamlList.of(callEntries)));
    }

    private static DamlRecord callEntryRecord(Map<String, Object> entry) {
        Object rawDate = entry.get("callDate");
        Object rawPrice = entry.get("callPrice");
        if (rawDate == null || rawPrice == null) {
            throw new IllegalStateException("Canton bond call schedule requires callDate and callPrice");
        }
        LocalDate callDate = rawDate instanceof LocalDate localDate
                ? localDate : LocalDate.parse(rawDate.toString());
        BigDecimal callPrice = rawPrice instanceof BigDecimal decimal
                ? decimal : new BigDecimal(rawPrice.toString());
        return rec(f("callDate", date(callDate)), f("callPrice", new Numeric(callPrice)));
    }

    private static void requireCompleteTerms(AssetBondTerms terms) {
        if (terms.getAssetId() == null || terms.getFaceValue() == null
                || terms.getCurrencyIso() == null || terms.getIssueDate() == null
                || terms.getMaturityDate() == null || terms.getDayCount() == null
                || terms.getPaymentFrequency() == null) {
            throw new IllegalStateException(
                    "Canton bond deployment requires complete face value, currency, dates, day-count, and payment-frequency terms");
        }
        if (!terms.getMaturityDate().isAfter(terms.getIssueDate())) {
            throw new IllegalStateException("Canton bond maturityDate must be after issueDate");
        }
        if (!terms.isCallable() && terms.getCallSchedule() != null && !terms.getCallSchedule().isEmpty()) {
            throw new IllegalStateException("A non-callable Canton bond cannot have a call schedule");
        }
    }

    private static String dayCountConstructor(
            de.makibytes.registerwerk.deployment.api.DayCountConvention dayCount) {
        return switch (dayCount) {
            case ACT_360 -> "Act360";
            case ACT_365 -> "Act365";
            case ACT_ACT_ICMA -> "ActActIcma";
            case THIRTY_360 -> "Thirty360";
            case THIRTY_E_360 -> "ThirtyE360";
        };
    }

    private static String paymentFrequencyConstructor(
            de.makibytes.registerwerk.deployment.api.PaymentFrequency frequency) {
        return switch (frequency) {
            case ANNUAL -> "Annual";
            case SEMI_ANNUAL -> "SemiAnnual";
            case QUARTERLY -> "Quarterly";
            case MONTHLY -> "Monthly";
            case ZERO -> "Zero";
        };
    }

    private static Date date(Instant instant) {
        return date(LocalDate.ofInstant(instant, ZoneOffset.UTC));
    }

    private static Date date(LocalDate localDate) {
        return new Date(Math.toIntExact(localDate.toEpochDay()));
    }

    private static DamlRecord rec(DamlRecord.Field... fields) {
        return new DamlRecord(List.of(fields));
    }

    private static DamlRecord.Field f(String name, Value value) {
        return new DamlRecord.Field(name, value);
    }
}
