package de.makibytes.registerwerk.trading.internal;

import java.util.UUID;
import org.web3j.protocol.core.DefaultBlockParameterName;
import de.makibytes.registerwerk.blockchain.api.BlockchainClientRegistry;
import de.makibytes.registerwerk.blockchain.api.EvmFinalityResolver;
import de.makibytes.registerwerk.blockchain.api.SecondSourceConfirmer;
import de.makibytes.registerwerk.chain.api.ChainConfig;
import de.makibytes.registerwerk.chain.api.ChainConfigRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.web3j.abi.FunctionEncoder;
import org.web3j.abi.datatypes.Function;
import org.web3j.abi.datatypes.Type;
import org.web3j.abi.datatypes.generated.Bytes32;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameter;
import org.web3j.protocol.core.methods.request.Transaction;
import org.web3j.protocol.core.methods.response.EthBlock;
import org.web3j.protocol.core.methods.response.EthCall;
import org.web3j.utils.Numeric;

import java.io.IOException;
import java.math.BigInteger;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Component
class Web3jDvpChain implements DvpChain {

    private static final Logger log = LoggerFactory.getLogger(Web3jDvpChain.class);

    /** {@code trades(bytes32)} returns nine static values; the fourth is the state. */
    private static final int WORD = 64;
    private static final int TRADE_WORDS = 9;
    private static final int STATE_WORD = 3;

    private final ChainConfigRepository chains;
    private final BlockchainClientRegistry clients;
    private final EvmFinalityResolver finality;
    private final SecondSourceConfirmer secondSource;

    Web3jDvpChain(ChainConfigRepository chains, BlockchainClientRegistry clients,
                  EvmFinalityResolver finality, SecondSourceConfirmer secondSource) {
        this.chains = chains;
        this.clients = clients;
        this.finality = finality;
        this.secondSource = secondSource;
    }

    @Override
    public Optional<Instant> blockTime(UUID chainConfigId) {
        return chains.findById(chainConfigId).flatMap(chain -> {
            try {
                EthBlock.Block head = clients.getEvmClientByIdentifier(chain.getIdentifier())
                        .ethGetBlockByNumber(DefaultBlockParameterName.LATEST, false).send().getBlock();
                return Optional.ofNullable(head)
                        .map(block -> Instant.ofEpochSecond(block.getTimestamp().longValueExact()));
            } catch (IOException | RuntimeException e) {
                log.warn("Block time of {} cannot be read: {}", chain.getIdentifier(), e.getMessage());
                return Optional.empty();
            }
        });
    }

    @Override
    public Optional<Trade> latest(TradeDvp terms) {
        return chains.findById(terms.getChainConfigId()).flatMap(chain -> {
            try {
                Web3j web3j = clients.getEvmClientByIdentifier(chain.getIdentifier());
                BigInteger block = web3j.ethBlockNumber().send().getBlockNumber();
                return read(terms, web3j, block, data -> call(web3j, terms.getSettlementContract(), data, block));
            } catch (IOException | RuntimeException e) {
                return unreadable(chain, terms, e);
            }
        });
    }

    @Override
    public Optional<Trade> confirmed(TradeDvp terms) {
        return chains.findById(terms.getChainConfigId()).flatMap(chain -> {
            try {
                Web3j web3j = clients.getEvmClientByIdentifier(chain.getIdentifier());
                Optional<Long> finalized = finality.finalizedHead(chain, web3j);
                if (finalized.isEmpty()) {
                    return Optional.empty();
                }
                BigInteger block = BigInteger.valueOf(finalized.get());
                return read(terms, web3j, block, data -> secondSource.confirmCall(
                        chain.getIdentifier(), terms.getSettlementContract(), data, block));
            } catch (IOException | RuntimeException e) {
                return unreadable(chain, terms, e);
            }
        });
    }

    private Optional<Trade> read(TradeDvp terms, Web3j web3j, BigInteger block,
                                 java.util.function.Function<String, Optional<String>> call) throws IOException {
        List<Type> id = List.of(new Bytes32(Numeric.hexStringToByteArray(terms.getTradeId())));
        // Literal names: RegistryMutatingMethodsCoverageTest classifies every function the backend calls.
        Optional<State> state = call.apply(FunctionEncoder.encode(new Function("trades", id, List.of())))
                .flatMap(Web3jDvpChain::stateOf);
        Optional<String> termsHash =
                call.apply(FunctionEncoder.encode(new Function("termsHashOf", id, List.of())));
        if (state.isEmpty() || termsHash.isEmpty()) {
            return Optional.empty();
        }
        EthBlock.Block head = web3j.ethGetBlockByNumber(DefaultBlockParameter.valueOf(block), false).send().getBlock();
        if (head == null) {
            return Optional.empty();
        }
        return Optional.of(new Trade(state.get(), termsHash.get(),
                Instant.ofEpochSecond(head.getTimestamp().longValueExact())));
    }

    /** Empty for anything that is not a full answer: no contract at that address must not read as "no trade". */
    static Optional<State> stateOf(String result) {
        String hex = result == null ? "" : Numeric.cleanHexPrefix(result);
        if (hex.length() != TRADE_WORDS * WORD) {
            return Optional.empty();
        }
        int ordinal = Numeric.toBigInt(hex.substring(STATE_WORD * WORD, (STATE_WORD + 1) * WORD)).intValue();
        return ordinal >= 0 && ordinal < State.values().length ? Optional.of(State.values()[ordinal]) : Optional.empty();
    }

    private static Optional<String> call(Web3j web3j, String contract, String data, BigInteger block) {
        try {
            EthCall response = web3j.ethCall(Transaction.createEthCallTransaction(null, contract, data),
                    DefaultBlockParameter.valueOf(block)).send();
            return response.hasError() ? Optional.empty() : Optional.ofNullable(response.getValue());
        } catch (IOException e) {
            return Optional.empty();
        }
    }

    private static Optional<Trade> unreadable(ChainConfig chain, TradeDvp terms, Exception e) {
        log.warn("Trade {} cannot be read on {}: {}", terms.getExecutionId(), chain.getIdentifier(), e.getMessage());
        return Optional.empty();
    }
}
