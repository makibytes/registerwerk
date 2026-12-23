package de.makibytes.registerwerk.registerstatement.web;

import de.makibytes.registerwerk.registerstatement.api.DeliveryStatus;
import de.makibytes.registerwerk.registerstatement.internal.RegisterStatementQueryService;
import de.makibytes.registerwerk.registerstatement.internal.RegisterStatementService;
import de.makibytes.registerwerk.registerstatement.web.dto.RegisterStatementResponse;
import de.makibytes.registerwerk.shared.api.PageResponse;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * §19 eWpG register statement endpoints.
 *
 * <ul>
 *   <li>{@code POST /holders/{holderId}/issue} — operator issues an on-demand
 *       statement (§19(1)).</li>
 *   <li>{@code GET /} and {@code GET /investors/{investorId}} — issued statements
 *       (operator view; investors read their own under {@code /me/register-statements}).</li>
 * </ul>
 */
@RestController
@RequestMapping("/api/v1/register-statements")
@PreAuthorize("hasAnyRole('REGISTRY_ADMIN','COMPLIANCE_OFFICER')")
@Validated
public class RegisterStatementController {

    private final RegisterStatementService statementService;
    private final RegisterStatementQueryService queries;

    RegisterStatementController(RegisterStatementService statementService, RegisterStatementQueryService queries) {
        this.statementService = statementService;
        this.queries = queries;
    }

    /** Every issued statement with its delivery state; {@code deliveryStatus=FAILED} is the work list. */
    @GetMapping
    @PreAuthorize("hasAnyRole('REGISTRY_ADMIN','COMPLIANCE_OFFICER','AUDIT')")
    public PageResponse<RegisterStatementResponse> list(
            @RequestParam(required = false) DeliveryStatus deliveryStatus,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return PageResponse.of(queries.all(deliveryStatus, PageRequest.of(page, size))
                .map(RegisterStatementResponse::from));
    }

    @PostMapping("/holders/{holderId}/issue")
    public ResponseEntity<RegisterStatementResponse> issueOnDemand(@PathVariable UUID holderId) {
        return statementService.issueOnDemand(holderId)
                .map(statement -> ResponseEntity.ok(RegisterStatementResponse.from(queries.named(statement))))
                // Holder not eligible (not single entry) — 409 rather than 404,
                // the holder exists but a statement cannot be issued for it.
                .orElseGet(() -> ResponseEntity.status(409).build());
    }

    @GetMapping("/investors/{investorId}")
    public PageResponse<RegisterStatementResponse> listForInvestor(
            @PathVariable UUID investorId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return PageResponse.of(queries.ofInvestor(investorId, PageRequest.of(page, size))
                .map(RegisterStatementResponse::from));
    }
}
