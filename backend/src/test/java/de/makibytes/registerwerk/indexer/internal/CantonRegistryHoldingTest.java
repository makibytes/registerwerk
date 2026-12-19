package de.makibytes.registerwerk.indexer.internal;

import com.daml.ledger.javaapi.data.CreatedEvent;
import com.daml.ledger.javaapi.data.DamlRecord;
import com.daml.ledger.javaapi.data.Identifier;
import com.daml.ledger.javaapi.data.Numeric;
import com.daml.ledger.javaapi.data.Party;
import com.daml.ledger.javaapi.data.Text;
import com.daml.ledger.javaapi.data.Value;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Canton indexer — only the registry's own holdings are booked")
class CantonRegistryHoldingTest {

    private static final String REGISTRY = "Registry::1220aa";
    private static final String MALLORY = "Mallory::1220dd";

    private static DamlRecord record(Object... labelsAndValues) {
        var fields = new java.util.ArrayList<DamlRecord.Field>();
        for (int i = 0; i < labelsAndValues.length; i += 2) {
            fields.add(new DamlRecord.Field((String) labelsAndValues[i], (Value) labelsAndValues[i + 1]));
        }
        return new DamlRecord(fields);
    }

    /** A create of {@code module:entity} in {@code packageName}, viewed as a holding administered by the registry. */
    private static CreatedEvent created(String packageName, String module, String entity, Set<String> signatories) {
        CreatedEvent event = mock(CreatedEvent.class);
        when(event.getContractId()).thenReturn("cid");
        when(event.getPackageName()).thenReturn(packageName);
        when(event.getTemplateId()).thenReturn(new Identifier("pkg-hash", module, entity));
        when(event.getSignatories()).thenReturn(signatories);
        when(event.getInterfaceViews()).thenReturn(Map.of(
                new Identifier("holding-pkg-hash", "Splice.Api.Token.HoldingV1", "Holding"),
                record("owner", new Party("Alice::1220bb"),
                        "instrumentId", record("admin", new Party(REGISTRY), "id", new Text("asset-1")),
                        "amount", new Numeric(new BigDecimal("12.0000000000")))));
        return event;
    }

    @Test
    void booksTheRegistrysHolding() {
        assertThat(CantonTransferSyncService.registryHolding(created("registerwerk-registry",
                "Registerwerk.Registry.Holding", "RegisteredHolding", Set.of(REGISTRY))))
                .hasValueSatisfying(holding -> {
                    assertThat(holding.instrument()).isEqualTo(REGISTRY + "#asset-1");
                    assertThat(holding.owner()).isEqualTo("Alice::1220bb");
                    assertThat(holding.amount()).isEqualByComparingTo("12");
                });
    }

    @Test
    void ignoresForeignImplementationsOfTheInterface() {
        assertThat(List.of(
                created("somebody-elses-package", "Registerwerk.Registry.Holding", "RegisteredHolding",
                        Set.of(REGISTRY)),
                created("registerwerk-registry", "Other.Module", "RegisteredHolding", Set.of(REGISTRY)),
                created("registerwerk-registry", "Registerwerk.Registry.Holding", "RegisteredHolding",
                        Set.of(MALLORY)),
                created("registerwerk-registry", "Registerwerk.Registry.Holding", "RegisteredHolding",
                        Set.of(REGISTRY, MALLORY))))
                .allSatisfy(event -> assertThat(CantonTransferSyncService.registryHolding(event)).isEmpty());
    }
}
