package de.makibytes.registerwerk.blockchain.api;

import com.daml.ledger.javaapi.data.CreateCommand;
import com.daml.ledger.javaapi.data.DamlRecord;
import com.daml.ledger.javaapi.data.Identifier;
import com.daml.ledger.javaapi.data.Party;
import com.daml.ledger.javaapi.data.Text;
import com.daml.ledger.javaapi.data.Bool;
import com.daml.ledger.javaapi.data.Numeric;
import com.daml.ledger.javaapi.data.Value;

import java.math.BigDecimal;
import java.util.List;

/**
 * Hand-written encoding of the registry templates in {@code daml/daml/Registerwerk/Registry}. When a template
 * or choice argument changes, change it here too; {@code CantonSandboxIT} exercises every command against
 * the built package on a real participant.
 */
public final class CantonRegistryModel {

    /** Package-name addressing: Ledger API 3.4+ no longer accepts package hashes here. */
    public static final String PACKAGE_NAME = "registerwerk-registry";
    private static final String PACKAGE_REFERENCE = "#" + PACKAGE_NAME;

    public static final Identifier INSTRUMENT_RULES =
            new Identifier(PACKAGE_REFERENCE, "Registerwerk.Registry.Rules", "InstrumentRules");
    public static final Identifier HOLDING =
            new Identifier(PACKAGE_REFERENCE, "Registerwerk.Registry.Holding", "RegisteredHolding");
    public static final Identifier ELIGIBILITY =
            new Identifier(PACKAGE_REFERENCE, "Registerwerk.Registry.Eligibility", "HolderEligibility");
    /** The CIP-0056 holding interface every registry holding implements. */
    public static final Identifier HOLDING_INTERFACE = new Identifier(
            "#splice-api-token-holding-v1", "Splice.Api.Token.HoldingV1", "Holding");

    /** Lock context of a holding the registry has frozen (Registerwerk.Registry.Holding.freezeContext). */
    public static final String FREEZE_CONTEXT = "registerwerk.de/frozen";

    private CantonRegistryModel() {
    }

    static CreateCommand createRules(CantonInstrument instrument, String name) {
        return new CreateCommand(INSTRUMENT_RULES, record(
                field("instrumentId", instrumentId(instrument)),
                field("name", new Text(name)),
                field("paused", Bool.FALSE)));
    }

    static CreateCommand createEligibility(CantonInstrument instrument, String holder) {
        return new CreateCommand(ELIGIBILITY, record(
                field("instrumentId", instrumentId(instrument)),
                field("holder", new Party(holder))));
    }

    static com.daml.ledger.javaapi.data.ExerciseCommand exercise(
            Identifier template, String contractId, String choice, DamlRecord.Field... arguments) {
        return new com.daml.ledger.javaapi.data.ExerciseCommand(template, contractId, choice,
                new DamlRecord(List.of(arguments)));
    }

    static DamlRecord.Field party(String label, String value) {
        return field(label, new Party(value));
    }

    static DamlRecord.Field text(String label, String value) {
        return field(label, new Text(value));
    }

    static DamlRecord.Field amount(String label, BigDecimal value) {
        return field(label, new Numeric(value));
    }

    static DamlRecord.Field flag(String label, boolean value) {
        return field(label, Bool.of(value));
    }

    static DamlRecord instrumentId(CantonInstrument instrument) {
        return record(field("admin", new Party(instrument.admin())), field("id", new Text(instrument.id())));
    }

    private static DamlRecord.Field field(String label, Value value) {
        return new DamlRecord.Field(label, value);
    }

    private static DamlRecord record(DamlRecord.Field... fields) {
        return new DamlRecord(List.of(fields));
    }

    /** Whether a record encodes {@code instrument}. */
    public static boolean isInstrument(Value value, CantonInstrument instrument) {
        return value instanceof DamlRecord record
                && record.getFieldsMap().get("admin") instanceof Party admin
                && instrument.admin().equals(admin.getValue())
                && record.getFieldsMap().get("id") instanceof Text id
                && instrument.id().equals(id.getValue());
    }
}
