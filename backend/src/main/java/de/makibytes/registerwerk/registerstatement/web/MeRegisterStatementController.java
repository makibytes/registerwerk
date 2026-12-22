package de.makibytes.registerwerk.registerstatement.web;

import de.makibytes.registerwerk.registerstatement.internal.RegisterStatementQueryService;
import de.makibytes.registerwerk.registerstatement.web.dto.OwnRegisterStatementResponse;
import de.makibytes.registerwerk.shared.SecurityUtils;
import de.makibytes.registerwerk.shared.api.PageResponse;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The statements that were issued to the caller's company, including those for positions it no longer holds. */
@RestController
@RequestMapping("/api/v1/me/register-statements")
@PreAuthorize("isAuthenticated()")
@Validated
public class MeRegisterStatementController {

    private final RegisterStatementQueryService statements;

    MeRegisterStatementController(RegisterStatementQueryService statements) {
        this.statements = statements;
    }

    @GetMapping
    public PageResponse<OwnRegisterStatementResponse> list(
            Authentication authentication,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return PageResponse.of(statements
                .ofInvestor(SecurityUtils.extractEntityId(authentication), PageRequest.of(page, size))
                .map(OwnRegisterStatementResponse::from));
    }
}
