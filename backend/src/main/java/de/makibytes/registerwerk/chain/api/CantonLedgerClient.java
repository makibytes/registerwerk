package de.makibytes.registerwerk.chain.api;

import com.daml.ledger.api.v2.CommandServiceGrpc;
import com.daml.ledger.api.v2.CommandServiceOuterClass;
import com.daml.ledger.api.v2.StateServiceGrpc;
import com.daml.ledger.api.v2.StateServiceOuterClass;
import com.daml.ledger.api.v2.UpdateServiceGrpc;
import com.daml.ledger.api.v2.admin.PartyManagementServiceGrpc;
import com.daml.ledger.api.v2.admin.PartyManagementServiceOuterClass;
import com.daml.ledger.javaapi.data.Command;
import com.daml.ledger.javaapi.data.CommandsSubmission;
import com.daml.ledger.javaapi.data.CreatedEvent;
import com.daml.ledger.javaapi.data.CumulativeFilter;
import com.daml.ledger.javaapi.data.DamlRecord;
import com.daml.ledger.javaapi.data.EventFormat;
import com.daml.ledger.javaapi.data.Filter;
import com.daml.ledger.javaapi.data.GetActiveContractsRequest;
import com.daml.ledger.javaapi.data.GetActiveContractsResponse;
import com.daml.ledger.javaapi.data.GetUpdatesRequest;
import com.daml.ledger.javaapi.data.GetUpdatesResponse;
import com.daml.ledger.javaapi.data.Identifier;
import com.daml.ledger.javaapi.data.Transaction;
import com.daml.ledger.javaapi.data.TransactionFormat;
import com.daml.ledger.javaapi.data.TransactionShape;
import com.daml.ledger.javaapi.data.UpdateFormat;
import io.grpc.Context;
import io.grpc.ManagedChannel;
import io.grpc.stub.StreamObserver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * The Ledger API v2 calls Registerwerk makes against one Canton participant.
 *
 * <p>Construct with {@link CantonClientFactory}; the blockchain client registry owns the lifecycle.
 */
public class CantonLedgerClient implements AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(CantonLedgerClient.class);

    private final ManagedChannel channel;
    private final String userId;
    /** The configured synchronizer: an id ({@code name::fingerprint}), an alias, or blank. */
    private final String configuredSynchronizer;
    private final boolean authenticated;
    private final String ledgerApiUrl;
    private volatile Optional<String> synchronizerId;

    CantonLedgerClient(ManagedChannel channel, String userId, String configuredSynchronizer,
                       boolean authenticated, String ledgerApiUrl) {
        this.channel = channel;
        this.userId = userId;
        this.configuredSynchronizer = configuredSynchronizer;
        this.authenticated = authenticated;
        this.ledgerApiUrl = ledgerApiUrl;
    }

    /** An active contract: its id and create arguments (with field labels). */
    public record ActiveContract(String contractId, DamlRecord arguments) {}

    // ── Commands ──────────────────────────────────────────────────────────────

    /**
     * Submits the commands as one atomic transaction and waits for its commit.
     *
     * @param actAs the parties whose authority the commands need
     * @return the committed transaction with the events visible to those parties
     */
    public Transaction submit(List<String> actAs, List<? extends Command> commands) {
        List<String> parties = actAs.stream().distinct().toList();
        CommandsSubmission submission = CommandsSubmission
                .create(userId, UUID.randomUUID().toString(), synchronizerId(), commands)
                .withActAs(parties);
        var request = CommandServiceOuterClass.SubmitAndWaitForTransactionRequest.newBuilder()
                .setCommands(submission.toProto())
                .setTransactionFormat(visibleTo(parties).toProto())
                .build();
        var response = CommandServiceGrpc.newBlockingStub(channel).submitAndWaitForTransaction(request);
        return Transaction.fromProto(response.getTransaction());
    }

    /** The active contracts of {@code template} that {@code party} sees at the current ledger end. */
    public List<ActiveContract> activeContracts(String party, Identifier template) {
        Filter filter = new CumulativeFilter(
                Map.of(), Map.of(template, Filter.Template.HIDE_CREATED_EVENT_BLOB), Optional.empty());
        // verbose=true so the create arguments carry their field labels.
        EventFormat events = new EventFormat(Map.of(party, filter), Optional.empty(), true);
        var request = new GetActiveContractsRequest(events, ledgerEndOffset()).toProto();
        List<ActiveContract> contracts = new ArrayList<>();
        StateServiceGrpc.newBlockingStub(channel).getActiveContracts(request).forEachRemaining(proto ->
                GetActiveContractsResponse.fromProto(proto).getContractEntry()
                        .map(entry -> entry.getCreatedEvent())
                        .filter(event -> sameTemplate(event.getTemplateId(), template))
                        .ifPresent(event -> contracts.add(
                                new ActiveContract(event.getContractId(), event.getArguments()))));
        return contracts;
    }

    /** Package ids differ between package versions; module and entity name identify the template. */
    private static boolean sameTemplate(Identifier actual, Identifier expected) {
        return actual.getModuleName().equals(expected.getModuleName())
                && actual.getEntityName().equals(expected.getEntityName());
    }

    /** Whether {@code created} was made from {@code template} of the package named {@code packageName}. */
    public static boolean isInstanceOf(CreatedEvent created, String packageName, Identifier template) {
        return packageName.equals(created.getPackageName()) && sameTemplate(created.getTemplateId(), template);
    }

    // ── Parties ───────────────────────────────────────────────────────────────

    /** Allocates a party hosted on this participant. */
    public String allocateParty(String partyIdHint) {
        var request = PartyManagementServiceOuterClass.AllocatePartyRequest.newBuilder()
                .setPartyIdHint(partyIdHint);
        synchronizerId().ifPresent(request::setSynchronizerId);
        if (authenticated) {
            // Grants the participant user act-as rights on the new party. An unauthenticated participant
            // (development) has no such user and needs no rights.
            request.setUserId(userId);
        }
        var response = PartyManagementServiceGrpc.newBlockingStub(channel).allocateParty(request.build());
        if (!response.hasPartyDetails() || response.getPartyDetails().getParty().isBlank()) {
            throw new IllegalStateException("Canton allocateParty returned no party identity");
        }
        return response.getPartyDetails().getParty();
    }

    /** Whether the participant knows {@code party} and hosts it itself. */
    public boolean isLocalParty(String party) {
        var request = PartyManagementServiceOuterClass.GetPartiesRequest.newBuilder().addParties(party).build();
        return PartyManagementServiceGrpc.newBlockingStub(channel).getParties(request).getPartyDetailsList()
                .stream().anyMatch(details -> details.getParty().equals(party) && details.getIsLocal());
    }

    // ── Updates ───────────────────────────────────────────────────────────────

    /**
     * Streams the creates and archives of contracts implementing {@code interfaceId}, with their interface
     * views, for every party of the participant (the user needs read-as-any-party rights).
     */
    public Subscription subscribeInterface(
            Identifier interfaceId, long beginExclusive,
            Consumer<Transaction> onTransaction, Consumer<Throwable> onError) {
        Filter filter = new CumulativeFilter(
                Map.of(interfaceId, Filter.Interface.INCLUDE_VIEW_HIDE_CREATED_EVENT_BLOB),
                Map.of(), Optional.empty());
        EventFormat events = new EventFormat(Map.of(), Optional.of(filter), true);
        // ACS_DELTA reports creates and archives; the ledger-effects shape reports exercises instead.
        GetUpdatesRequest request = new GetUpdatesRequest(beginExclusive, Optional.empty(),
                new UpdateFormat(Optional.of(new TransactionFormat(events, TransactionShape.ACS_DELTA)),
                        Optional.empty(), Optional.empty()));

        Context.CancellableContext context = Context.current().withCancellation();
        context.run(() -> UpdateServiceGrpc.newStub(channel).getUpdates(
                request.toProto(), new StreamObserver<>() {
                    @Override
                    public void onNext(com.daml.ledger.api.v2.UpdateServiceOuterClass.GetUpdatesResponse value) {
                        GetUpdatesResponse.fromProto(value).getTransaction().ifPresent(onTransaction);
                    }

                    @Override public void onError(Throwable error) {
                        // Closing the subscription ends the stream with CANCELLED: that is no failure.
                        if (!context.isCancelled()) {
                            onError.accept(error);
                        }
                    }

                    @Override public void onCompleted() {
                        if (!context.isCancelled()) {
                            onError.accept(new IllegalStateException("Canton update stream completed"));
                        }
                    }
                }));
        return () -> context.cancel(null);
    }

    @FunctionalInterface
    public interface Subscription extends AutoCloseable {
        @Override void close();
    }

    // ── Participant state ─────────────────────────────────────────────────────

    /**
     * Pings the participant by requesting the ledger end.
     *
     * @return the absolute offset
     * @throws RuntimeException if the participant is unreachable
     */
    public String getLedgerEnd() {
        return Long.toString(ledgerEndOffset());
    }

    private long ledgerEndOffset() {
        return StateServiceGrpc.newBlockingStub(channel)
                .getLedgerEnd(StateServiceOuterClass.GetLedgerEndRequest.getDefaultInstance())
                .getOffset();
    }

    /**
     * The id of the synchronizer to submit to: a configured id as it is, a configured alias resolved against
     * the participant's connected synchronizers, or none (the participant chooses) when nothing is configured.
     */
    public Optional<String> synchronizerId() {
        Optional<String> resolved = synchronizerId;
        if (resolved == null) {
            resolved = resolveSynchronizerId();
            synchronizerId = resolved;
        }
        return resolved;
    }

    private Optional<String> resolveSynchronizerId() {
        if (!StringUtils.hasText(configuredSynchronizer)) {
            return Optional.empty();
        }
        if (configuredSynchronizer.contains("::")) {
            return Optional.of(configuredSynchronizer);
        }
        var connected = StateServiceGrpc.newBlockingStub(channel)
                .getConnectedSynchronizers(
                        StateServiceOuterClass.GetConnectedSynchronizersRequest.getDefaultInstance())
                .getConnectedSynchronizersList();
        return connected.stream()
                .filter(candidate -> configuredSynchronizer.equals(candidate.getSynchronizerAlias()))
                .map(candidate -> candidate.getSynchronizerId())
                .findFirst()
                .or(() -> {
                    throw new IllegalStateException("The Canton participant " + ledgerApiUrl
                            + " is not connected to a synchronizer with alias '" + configuredSynchronizer
                            + "'; connected: " + connected.stream().map(c -> c.getSynchronizerAlias()).toList());
                });
    }

    private static TransactionFormat visibleTo(List<String> parties) {
        Filter everything = new Filter() {
            @Override
            public com.daml.ledger.api.v2.TransactionFilterOuterClass.Filters toProto() {
                return com.daml.ledger.api.v2.TransactionFilterOuterClass.Filters.newBuilder()
                        .addCumulative(com.daml.ledger.api.v2.TransactionFilterOuterClass.CumulativeFilter
                                .newBuilder()
                                .setWildcardFilter(Filter.Wildcard.HIDE_CREATED_EVENT_BLOB.toProto()))
                        .build();
            }
        };
        Map<String, Filter> byParty = new java.util.LinkedHashMap<>();
        parties.forEach(party -> byParty.put(party, everything));
        return new TransactionFormat(new EventFormat(byParty, Optional.empty(), true), TransactionShape.ACS_DELTA);
    }

    public String getUserId() { return userId; }
    public String getLedgerApiUrl() { return ledgerApiUrl; }

    @Override
    public void close() {
        try {
            if (!channel.shutdown().awaitTermination(5, TimeUnit.SECONDS)) {
                channel.shutdownNow();
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted while closing the Canton channel for {}", ledgerApiUrl);
        }
    }
}
