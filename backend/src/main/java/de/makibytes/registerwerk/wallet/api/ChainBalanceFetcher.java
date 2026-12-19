package de.makibytes.registerwerk.wallet.api;

import java.math.BigDecimal;

/** Port for querying on-chain native currency balances. Implemented in blockchain module. */
public interface ChainBalanceFetcher {
    BigDecimal getEvmBalance(String walletAddress, String chainIdentifier) throws Exception;
    BigDecimal getSolanaBalance(String walletAddress, String chainIdentifier) throws Exception;
    /** The XLM balance, which pays Stellar fees and the account reserve. */
    BigDecimal getStellarBalance(String walletAddress, String chainIdentifier) throws Exception;
    /** The STRK balance, which pays Starknet fees. */
    BigDecimal getStarknetBalance(String walletAddress, String chainIdentifier) throws Exception;
}
