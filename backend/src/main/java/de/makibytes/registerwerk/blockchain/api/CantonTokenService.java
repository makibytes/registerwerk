package de.makibytes.registerwerk.blockchain.api;

import com.daml.ledger.javaapi.data.DamlOptional;
import com.daml.ledger.javaapi.data.DamlRecord;
import com.daml.ledger.javaapi.data.ExerciseCommand;
import com.daml.ledger.javaapi.data.Numeric;
import com.daml.ledger.javaapi.data.Party;
import com.daml.ledger.javaapi.data.Text;
import com.daml.ledger.javaapi.data.Value;
import de.makibytes.registerwerk.blockchain.events.CantonBurnEvent;
import de.makibytes.registerwerk.blockchain.events.CantonForceTransferEvent;
import de.makibytes.registerwerk.blockchain.events.CantonHoldingLockedEvent;
import de.makibytes.registerwerk.blockchain.events.CantonHoldingUnlockedEvent;
import de.makibytes.registerwerk.blockchain.events.CantonInstrumentCreatedEvent;
import de.makibytes.registerwerk.blockchain.events.CantonInstrumentPausedEvent;
import de.makibytes.registerwerk.blockchain.events.CantonInstrumentResumedEvent;
import de.makibytes.registerwerk.blockchain.events.CantonTokensIssuedEvent;
import de.makibytes.registerwerk.chain.api.Network;
import de.makibytes.registerwerk.deployment.api.AssetDeployment;
import de.makibytes.registerwerk.deployment.api.AssetLookupPort;
import de.makibytes.registerwerk.deployment.api.RegisterUnits;
import de.makibytes.registerwerk.kyc.api.HolderBlockGate;
import de.makibytes.registerwerk.shared.ComplianceGateException;
import de.makibytes.registerwerk.shared.EntityNotFoundException;
import de.makibytes.registerwerk.shared.InvalidStateTransitionException;
import de.makibytes.registerwerk.shared.RegisterFreeze;
import de.makibytes.registerwerk.travelrule.api.TravelRuleGate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;

/**
 * The registry's operations on a CIP-0056 instrument of Registerwerk's own Daml registry
 * ({@code daml/daml/Registerwerk/Registry}).
 *
 * <p>A request names a holding only by its contract id. Each operation therefore reads the holding from the
 * ledger among the deployment's instrument, so a caller authorized for one asset cannot reach another asset's
 * units, and the register's gates see the real owner.
 */
@Service
public class CantonTokenService implements CantonTokenOperations {

    private static final Logger log = LoggerFactory.getLogger(CantonTokenService.class);

    private final CantonLedgerAccess ledger;
    private final AssetLookupPort assetLookupPort;
    private final HolderBlockGate holderBlockGate;
    private final TravelRuleGate travelRuleGate;
    private final ApplicationEventPublisher eventPublisher;

    CantonTokenService(CantonLedgerAccess ledger, AssetLookupPort assetLookupPort, HolderBlockGate holderBlockGate,
                       TravelRuleGate travelRuleGate, ApplicationEventPublisher eventPublisher) {
        this.ledger = ledger;
        this.assetLookupPort = assetLookupPort;
        this.holderBlockGate = holderBlockGate;
        this.travelRuleGate = travelRuleGate;
        this.eventPublisher = eventPublisher;
    }

    @Override
    public CompletableFuture<TokenDeploymentResult> createInstrument(
            UUID assetId, Network network, String issuerPartyId, UUID actorId, String actorRole) {
        AssetLookupPort.AssetInfo asset = requireAsset(assetId);
        return ledger.onNewInstrument(network, target -> {
            CantonInstrument instrument = CantonInstrument.of(target.registryParty(), assetId);
            requireNoRules(target, instrument);
            String updateId = target.client().submit(List.of(instrument.admin()),
                    List.of(CantonRegistryModel.createRules(instrument, asset.name()))).getUpdateId();
            log.info("Canton instrument created: asset={} network={} updateId={}", assetId, network, updateId);
            Map<String, Object> details = new LinkedHashMap<>();
            details.put("network", network.name());
            details.put("instrument", instrument.address());
            details.put("issuerPartyId", String.valueOf(issuerPartyId));
            details.put("updateId", updateId);
            eventPublisher.publishEvent(new CantonInstrumentCreatedEvent(assetId, actorId, actorRole, details));
            return new TokenDeploymentResult(updateId, instrument.address());
        });
    }

    /** Refuses a second set of rules for an instrument: pause and transfers would no longer be unambiguous. */
    static void requireNoRules(CantonLedgerAccess.NewInstrument target, CantonInstrument instrument) {
        boolean exists = target.client()
                .activeContracts(instrument.admin(), CantonRegistryModel.INSTRUMENT_RULES).stream()
                .anyMatch(c -> CantonRegistryModel.isInstrument(
                        c.arguments().getFieldsMap().get("instrumentId"), instrument));
        if (exists) {
            throw new InvalidStateTransitionException("The ledger already holds the rules of instrument "
                    + instrument.address());
        }
    }

    @Override
    public CompletableFuture<String> issue(UUID deploymentId, String recipientPartyId, BigDecimal amount,
                                           UUID actorId, String actorRole) {
        return ledger.onDeployment(deploymentId, target -> {
            requireWholeAmount(amount);
            RegisterUnits.requireWholeUnit(target.deployment(), "mint");
            requireRegisterOpen(target.deployment(), "mint");
            requireNotBlocked(recipientPartyId);
            CantonInstrument instrument = target.instrument();
            List<com.daml.ledger.javaapi.data.Command> commands = new ArrayList<>();
            if (!isEligible(target, recipientPartyId)) {
                commands.add(CantonRegistryModel.createEligibility(instrument, recipientPartyId));
            }
            commands.add(CantonRegistryModel.exercise(CantonRegistryModel.INSTRUMENT_RULES, target.rulesContractId(),
                    "InstrumentRules_Mint",
                    CantonRegistryModel.party("owner", recipientPartyId),
                    CantonRegistryModel.amount("amount", amount)));
            String updateId = target.client().submit(List.of(instrument.admin()), commands).getUpdateId();
            log.info("Canton units issued: deployment={} recipient={} amount={} updateId={}",
                    deploymentId, recipientPartyId, amount, updateId);
            eventPublisher.publishEvent(new CantonTokensIssuedEvent(deploymentId, actorId, actorRole,
                    Map.of("recipientPartyId", recipientPartyId, "amount", amount.toPlainString(),
                            "updateId", updateId)));
            return updateId;
        });
    }

    private boolean isEligible(CantonLedgerAccess.Deployed target, String holder) {
        return target.client().activeContracts(target.instrument().admin(), CantonRegistryModel.ELIGIBILITY).stream()
                .map(c -> c.arguments().getFieldsMap())
                .anyMatch(fields -> CantonRegistryModel.isInstrument(fields.get("instrumentId"), target.instrument())
                        && fields.get("holder") instanceof Party party && holder.equals(party.getValue()));
    }

    @Override
    public CompletableFuture<String> forceTransfer(UUID deploymentId, String holdingContractId, String toParty,
                                                   BigDecimal amount, String reason, UUID actorId, String actorRole) {
        return onHolding(deploymentId, holdingContractId, (target, holding) -> {
            requireWholeAmount(amount);
            requireRegisterOpen(target.deployment(), "forceTransfer");
            requireNotBlocked(holding.owner());
            requireNotBlocked(toParty);
            AssetLookupPort.AssetInfo asset = requireAsset(target.deployment().getAssetId());
            travelRuleGate.enforceOutbound(new TravelRuleGate.TransferContext(
                    asset.id(), holding.owner(), toParty, amount,
                    EvmUtils.tokenSymbol(asset.name()), target.instrument().address()));
            String updateId = exerciseHolding(target, holdingContractId, "RegisteredHolding_ForceTransfer",
                    CantonRegistryModel.party("receiver", toParty),
                    CantonRegistryModel.amount("transferAmount", amount),
                    CantonRegistryModel.text("reason", reason));
            eventPublisher.publishEvent(new CantonForceTransferEvent(deploymentId, actorId, actorRole,
                    Map.of("holdingContractId", holdingContractId, "fromParty", holding.owner(), "toParty", toParty,
                            "amount", amount.toPlainString(), "reason", reason, "updateId", updateId)));
            return updateId;
        });
    }

    @Override
    public CompletableFuture<String> freezeHolding(UUID deploymentId, String holdingContractId,
                                                   UUID actorId, String actorRole) {
        return onHolding(deploymentId, holdingContractId, (target, holding) -> {
            String updateId = exerciseHolding(target, holdingContractId, "RegisteredHolding_Freeze",
                    CantonRegistryModel.text("reason", "registry freeze"));
            eventPublisher.publishEvent(new CantonHoldingLockedEvent(deploymentId, actorId, actorRole,
                    Map.of("holdingContractId", holdingContractId, "owner", holding.owner(), "updateId", updateId)));
            return updateId;
        });
    }

    @Override
    public CompletableFuture<String> unfreezeHolding(UUID deploymentId, String holdingContractId,
                                                     UUID actorId, String actorRole) {
        return onHolding(deploymentId, holdingContractId, (target, holding) -> {
            // No manual release under an active Sperrvermerk, as for EVM unfreeze (T3-16).
            requireNotBlocked(holding.owner());
            String updateId = exerciseHolding(target, holdingContractId, "RegisteredHolding_Unfreeze");
            eventPublisher.publishEvent(new CantonHoldingUnlockedEvent(deploymentId, actorId, actorRole,
                    Map.of("holdingContractId", holdingContractId, "owner", holding.owner(), "updateId", updateId)));
            return updateId;
        });
    }

    @Override
    public CompletableFuture<String> burn(UUID deploymentId, String holdingContractId, BigDecimal amount,
                                          String reason, UUID actorId, String actorRole) {
        return onHolding(deploymentId, holdingContractId, (target, holding) -> {
            requireWholeAmount(amount);
            requireRegisterOpen(target.deployment(), "burn");
            String updateId = exerciseHolding(target, holdingContractId, "RegisteredHolding_Burn",
                    CantonRegistryModel.amount("burnAmount", amount),
                    CantonRegistryModel.text("reason", reason));
            eventPublisher.publishEvent(new CantonBurnEvent(deploymentId, actorId, actorRole,
                    Map.of("holdingContractId", holdingContractId, "owner", holding.owner(),
                            "amount", amount.toPlainString(), "reason", reason, "updateId", updateId)));
            return updateId;
        });
    }

    @Override
    public CompletableFuture<String> pauseInstrument(UUID deploymentId, UUID actorId, String actorRole) {
        return ledger.onDeployment(deploymentId, target -> {
            String updateId = setPaused(target, true);
            eventPublisher.publishEvent(new CantonInstrumentPausedEvent(deploymentId, actorId, actorRole,
                    Map.of("updateId", updateId)));
            return updateId;
        });
    }

    @Override
    public CompletableFuture<String> unpauseInstrument(UUID deploymentId, UUID actorId, String actorRole) {
        return ledger.onDeployment(deploymentId, target -> {
            String updateId = setPaused(target, false);
            eventPublisher.publishEvent(new CantonInstrumentResumedEvent(deploymentId, actorId, actorRole,
                    Map.of("updateId", updateId)));
            return updateId;
        });
    }

    private static String setPaused(CantonLedgerAccess.Deployed target, boolean pause) {
        return target.client().submit(List.of(target.instrument().admin()), List.of(CantonRegistryModel.exercise(
                CantonRegistryModel.INSTRUMENT_RULES, target.rulesContractId(), "InstrumentRules_SetPaused",
                CantonRegistryModel.flag("pause", pause)))).getUpdateId();
    }

    @Override
    public List<HoldingView> holdings(UUID deploymentId) {
        return holdingsOf(ledger.read(deploymentId));
    }

    private static List<HoldingView> holdingsOf(CantonLedgerAccess.Deployed target) {
        return target.client().activeContracts(target.instrument().admin(), CantonRegistryModel.HOLDING).stream()
                .filter(c -> CantonRegistryModel.isInstrument(
                        c.arguments().getFieldsMap().get("instrumentId"), target.instrument()))
                .map(c -> holding(c.contractId(), c.arguments()))
                .toList();
    }

    static HoldingView holding(String contractId, DamlRecord arguments) {
        Map<String, Value> fields = arguments.getFieldsMap();
        boolean frozen = false;
        boolean locked = false;
        if (fields.get("lock") instanceof DamlOptional lock && lock.getValue().orElse(null) instanceof DamlRecord held) {
            frozen = held.getFieldsMap().get("context") instanceof DamlOptional context
                    && context.getValue().orElse(null) instanceof Text text
                    && CantonRegistryModel.FREEZE_CONTEXT.equals(text.getValue());
            locked = !frozen;
        }
        return new HoldingView(contractId,
                ((Party) fields.get("owner")).getValue(),
                ((Numeric) fields.get("amount")).getValue().stripTrailingZeros(),
                frozen, locked);
    }

    private CompletableFuture<String> onHolding(
            UUID deploymentId, String holdingContractId,
            BiFunction<CantonLedgerAccess.Deployed, HoldingView, String> operation) {
        return ledger.onDeployment(deploymentId, target -> {
            HoldingView holding = holdingsOf(target).stream()
                    .filter(h -> h.contractId().equals(holdingContractId))
                    .findFirst()
                    .orElseThrow(() -> new EntityNotFoundException(
                            "Active Canton holding of this instrument", "contractId", holdingContractId));
            return operation.apply(target, holding);
        });
    }

    private static String exerciseHolding(CantonLedgerAccess.Deployed target, String contractId, String choice,
                                          DamlRecord.Field... arguments) {
        ExerciseCommand command =
                CantonRegistryModel.exercise(CantonRegistryModel.HOLDING, contractId, choice, arguments);
        return target.client().submit(List.of(target.instrument().admin()), List.of(command)).getUpdateId();
    }

    private AssetLookupPort.AssetInfo requireAsset(UUID assetId) {
        return assetLookupPort.findById(assetId)
                .orElseThrow(() -> new EntityNotFoundException("Asset", assetId));
    }

    private void requireRegisterOpen(AssetDeployment deployment, String operation) {
        RegisterFreeze.requireOpen(requireAsset(deployment.getAssetId()).status(), deployment.getAssetId(),
                operation);
    }

    private static void requireWholeAmount(BigDecimal amount) {
        if (amount == null || amount.signum() <= 0 || amount.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException("The register counts whole units: " + amount + " is not a positive "
                    + "whole number");
        }
    }

    private void requireNotBlocked(String party) {
        if (holderBlockGate.isBlocked(null, party)) {
            throw new ComplianceGateException("Party " + party + " is subject to an active §16 eWpG "
                    + "Sperrvermerk (legal block) — operation refused.");
        }
    }
}
