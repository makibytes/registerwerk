package de.makibytes.registerwerk.bootstrap;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.web3j.protocol.Web3j;
import org.web3j.protocol.core.DefaultBlockParameterNumber;
import org.web3j.protocol.core.Request;
import org.web3j.protocol.core.methods.response.EthBlockNumber;
import org.web3j.protocol.core.methods.response.EthGetCode;

import java.math.BigInteger;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("Creation block of a pre-seeded demo token")
class LocalLendingDemoSeederCreationBlockTest {

    private static final String TOKEN = "0x5fbdb2315678afecb367f032d93f642f64180aa3";

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Web3j chain(long head, long deployedAt, AtomicInteger calls) throws Exception {
        Web3j web3j = mock(Web3j.class);
        Request blockRequest = mock(Request.class);
        EthBlockNumber blockNumber = mock(EthBlockNumber.class);
        when(blockNumber.getBlockNumber()).thenReturn(BigInteger.valueOf(head));
        when(blockRequest.send()).thenReturn(blockNumber);
        when(web3j.ethBlockNumber()).thenReturn(blockRequest);
        when(web3j.ethGetCode(eq(TOKEN), any())).thenAnswer(invocation -> {
            calls.incrementAndGet();
            long block = ((DefaultBlockParameterNumber) invocation.getArgument(1)).getBlockNumber().longValueExact();
            EthGetCode code = mock(EthGetCode.class);
            when(code.getCode()).thenReturn(block >= deployedAt ? "0x6080604052" : "0x");
            Request request = mock(Request.class);
            when(request.send()).thenReturn(code);
            return request;
        });
        return web3j;
    }

    @Test
    @DisplayName("is the first block with code, found in a logarithmic number of calls")
    void findsTheFirstBlockWithCode() throws Exception {
        for (long deployedAt : new long[] {0, 1, 7, 8, 1234, 4999, 5000}) {
            AtomicInteger calls = new AtomicInteger();
            assertThat(LocalLendingDemoSeeder.firstBlockWithCode(chain(5000, deployedAt, calls), TOKEN))
                    .as("deployed at %d", deployedAt).contains(deployedAt);
            assertThat(calls.get()).isLessThanOrEqualTo(15);
        }
    }

    @Test
    @DisplayName("is empty when the address holds no code at the head")
    void emptyWithoutCode() throws Exception {
        assertThat(LocalLendingDemoSeeder.firstBlockWithCode(chain(100, 500, new AtomicInteger()), TOKEN)).isEmpty();
    }
}
