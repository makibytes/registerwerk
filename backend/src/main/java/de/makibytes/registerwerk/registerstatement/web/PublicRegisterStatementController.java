package de.makibytes.registerwerk.registerstatement.web;

import de.makibytes.registerwerk.registerstatement.internal.RegisterStatementService;
import de.makibytes.registerwerk.registerstatement.web.dto.StatementVerificationResponse;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Public check of a printed register statement against the register, independent of its electronic signature: the
 * verification number and the content digest in the statement's footer must name a statement the register issued.
 * Unknown numbers, other digests and malformed digests all get the same "no match" answer.
 */
@RestController
@RequestMapping("/api/v1/public/register-statements")
public class PublicRegisterStatementController {

    private final RegisterStatementService statements;

    PublicRegisterStatementController(RegisterStatementService statements) {
        this.statements = statements;
    }

    @GetMapping("/{statementId}/verification")
    public StatementVerificationResponse verify(@PathVariable UUID statementId, @RequestParam String digest) {
        return statements.verify(statementId, digest)
                .map(StatementVerificationResponse::of)
                .orElse(StatementVerificationResponse.NO_MATCH);
    }
}
