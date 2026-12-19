package de.makibytes.registerwerk.erc3643.web;

import de.makibytes.registerwerk.erc3643.internal.HolderBlockFreezeQueryService;
import de.makibytes.registerwerk.erc3643.internal.HolderBlockFreezeQueryService.FreezeStatusView;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/** The on-chain side of the Sperrvermerk API: how far each block has arrived, deployment by deployment. */
@RestController
@RequestMapping("/api/v1/holder-blocks/freezes")
@PreAuthorize("hasRole('REGISTRY_ADMIN') or hasRole('COMPLIANCE_OFFICER')")
public class HolderBlockFreezeController {

    private final HolderBlockFreezeQueryService freezes;

    HolderBlockFreezeController(HolderBlockFreezeQueryService freezes) {
        this.freezes = freezes;
    }

    @GetMapping
    public List<FreezeStatusView> ofBlocksInForce() {
        return freezes.freezesOfBlocksInForce();
    }
}
