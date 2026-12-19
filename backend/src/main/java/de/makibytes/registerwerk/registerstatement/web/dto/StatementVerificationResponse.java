package de.makibytes.registerwerk.registerstatement.web.dto;

import de.makibytes.registerwerk.registerstatement.api.RegisterStatement;

import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * The register's answer to "did you issue this statement?". Only a match says more than that, and then only what the
 * document itself already shows: the issue date and the occasion.
 *
 * @param match    the register issued a statement with this verification number and exactly this content digest
 * @param issuedOn the statement's issue date (UTC), when it matches
 * @param trigger  INITIAL_ENTRY, CHANGE, ANNUAL or ON_DEMAND, when it matches
 */
public record StatementVerificationResponse(boolean match, LocalDate issuedOn, String trigger) {

    public static final StatementVerificationResponse NO_MATCH = new StatementVerificationResponse(false, null, null);

    public static StatementVerificationResponse of(RegisterStatement statement) {
        return new StatementVerificationResponse(true, statement.getIssuedAt().atZone(ZoneOffset.UTC).toLocalDate(),
                statement.getTrigger().name());
    }
}
