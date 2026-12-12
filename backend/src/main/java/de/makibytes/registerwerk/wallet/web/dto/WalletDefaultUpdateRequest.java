package de.makibytes.registerwerk.wallet.web.dto;

import de.makibytes.registerwerk.wallet.api.WalletRole;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/**
 * @param role the role to hand to the wallet; without one the wallet becomes the default of every role of the
 *             chain except the voucher signer
 */
public record WalletDefaultUpdateRequest(@NotNull UUID walletId, WalletRole role) {}
