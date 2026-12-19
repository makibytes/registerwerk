package de.makibytes.registerwerk.blockchain.api;

import de.makibytes.registerwerk.chain.api.ChainConfig;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Binds {@code registerwerk.contracts.*} properties to Java objects.
 *
 * <p>Each map key is a chain identifier (e.g. {@code ethereum-testnet}) and the value is the
 * deployed contract address. These addresses are populated by {@code forge script Deploy} and
 * stored in environment variables or a secrets manager.
 */
@Component
@ConfigurationProperties(prefix = "registerwerk.contracts")
public class ContractAddressConfig {

    /** AssetTokenFactory address per chain identifier. */
    private Map<String, String> assetTokenFactory = new HashMap<>();

    /** EwpgTREXFactory address per chain identifier. */
    private Map<String, String> trexFactory = new HashMap<>();

    /** ONCHAINID IdFactory address per chain identifier. */
    private Map<String, String> idFactory = new HashMap<>();

    /** EwpgConfidentialFactory (Zama fhEVM) address per chain identifier. */
    private Map<String, String> confidentialFactory = new HashMap<>();

    /** Shared T-REX IdentityRegistry address used by confidential ERC-3643 deployments on this
     *  chain — operator-provisioned once per chain and reused across every confidential asset,
     *  rather than bootstrapping a brand-new suite per asset (which
     *  {@code Erc3643DeploymentService} does for non-confidential ERC-3643, but confidential
     *  ERC-3643 does not yet replicate). Previously this was silently hardcoded to the zero
     *  address, deploying a "regulated" security token with no KYC gate at all. */
    private Map<String, String> confidentialIdentityRegistry = new HashMap<>();


    /** Registry operator's dedicated decrypt-only viewer address per chain identifier — passed as
     *  one of every confidential token's {@code initialViewers} at deploy (see
     *  {@code ConfidentialERC20}'s viewer-ACL note). Deliberately NOT an on-chain
     *  transaction-signing wallet; corresponds to {@code zama-relayer}'s
     *  {@code OPERATOR_DECRYPT_PRIVATE_KEY_WRAPPED}. */
    private Map<String, String> confidentialOperatorViewer = new HashMap<>();

    /** Auditor's viewer address per chain identifier — same role as
     *  {@link #confidentialOperatorViewer} but for an independent auditor, granted at deploy so
     *  no separate post-deploy transaction is needed. */
    private Map<String, String> confidentialAuditorViewer = new HashMap<>();

    /** OrgRegistry (ecosystem org/member bindings) address per chain identifier. */
    private Map<String, String> orgRegistry = new HashMap<>();

    /** PermissionRegistry (ecosystem permission grants) address per chain identifier. */
    private Map<String, String> permissionRegistry = new HashMap<>();

    /** DappRegistry (approved marketplace dApps) address per chain identifier. */
    private Map<String, String> dappRegistry = new HashMap<>();

    /** PermissionOracle (query facade for gated dApps) address per chain identifier. */
    private Map<String, String> permissionOracle = new HashMap<>();

    /** EcosystemTrustedIssuersRegistry address per chain identifier. */
    private Map<String, String> ecosystemTir = new HashMap<>();

    /** ONCHAINID {@code ClaimIssuer} contract per chain identifier — the {@code _issuer} of every
     *  backend-issued KYC/AML claim and the trusted issuer of new T-REX suites. Its MANAGEMENT key
     *  is, by decision, the chain's registry signer (the default of
     *  {@code script/DeployClaimIssuer.s.sol}): the backend revokes claims with
     *  {@code revokeClaimBySignature}, which ONCHAINID gates with {@code onlyManager}, so a
     *  signer that is only a CLAIM key could sign claims but every automatic revocation would
     *  revert. That makes the hot registry signer a manager too; production mode therefore reports
     *  it ({@code ClaimIssuerManagerReadinessCheck}: error log + gauge
     *  {@code registerwerk_claim_issuer_hot_manager}, never a boot failure). Splitting the roles
     *  (cold {@code CLAIM_ISSUER_MANAGEMENT_KEY}) means giving up backend-side revocation until it is
     *  routed through that key. An EOA cannot be used as issuer: {@code Identity.addClaim} calls
     *  {@code isClaimValid} on it. */
    private Map<String, String> claimIssuer = new HashMap<>();

    /** The SLH-DSA-SHA2-128s ERC-7913 verifier per chain identifier: the only contract a registry smart account may
     *  use for its post-quantum signer. An account that names another verifier is refused, because a verifier that
     *  accepts anything would make that signature worthless. */
    private Map<String, String> slhDsaVerifier = new HashMap<>();

    /** EwpgRepoMarketFactory address per chain identifier — the provenance anchor of lending markets. */
    private Map<String, String> repoMarketFactory = new HashMap<>();

    // ── Helpers ───────────────────────────────────────────────────────────────

    /**
     * Returns the AssetTokenFactory address for the given chain identifier,
     * normalising hyphen/underscore variants.
     *
     * @throws IllegalStateException if no address is configured for the identifier
     */
    public String requireAssetTokenFactory(String chainIdentifier) {
        return require(assetTokenFactory, chainIdentifier, "AssetTokenFactory");
    }

    /**
     * Returns the EwpgTREXFactory address for the given chain identifier.
     *
     * @throws IllegalStateException if no address is configured for the identifier
     */
    public String requireTrexFactory(String chainIdentifier) {
        return require(trexFactory, chainIdentifier, "EwpgTREXFactory");
    }

    /**
     * Returns the ONCHAINID IdFactory address for the given chain identifier.
     *
     * @throws IllegalStateException if no address is configured for the identifier
     */
    public String requireIdFactory(String chainIdentifier) {
        return require(idFactory, chainIdentifier, "IdFactory");
    }

    /**
     * Returns the EwpgConfidentialFactory (Zama fhEVM) address for the given chain identifier.
     *
     * @throws IllegalStateException if no address is configured for the identifier
     */
    public String requireConfidentialFactory(String chainIdentifier) {
        return require(confidentialFactory, chainIdentifier, "EwpgConfidentialFactory");
    }

    /**
     * Returns the shared confidential-ERC-3643 T-REX IdentityRegistry address for the given
     * chain identifier.
     *
     * @throws IllegalStateException if no address is configured for the identifier
     */
    public String requireConfidentialIdentityRegistry(String chainIdentifier) {
        return require(confidentialIdentityRegistry, chainIdentifier, "Confidential ERC-3643 IdentityRegistry");
    }

    /**
     * Returns the confidential-token initial viewer set for the given chain identifier —
     * whichever of {@link #confidentialOperatorViewer}/{@link #confidentialAuditorViewer} are
     * configured, in that order (empty entries are skipped, never returned as an empty-string
     * address). Deliberately does not throw when empty — deploying without a viewer configured
     * still produces a valid, deployable confidential token (the holder can still decrypt their
     * own balance); it just means nobody at Registerwerk can reconcile/audit it until a viewer is
     * added via {@code addViewer}, which the deploy-time log line for this asset should surface.
     */
    public List<String> confidentialInitialViewers(String chainIdentifier) {
        String normalized = chainIdentifier.toLowerCase().replace('_', '-');
        List<String> viewers = new ArrayList<>();
        addIfConfigured(viewers, confidentialOperatorViewer, normalized);
        addIfConfigured(viewers, confidentialAuditorViewer, normalized);
        return viewers;
    }

    private static void addIfConfigured(List<String> viewers, Map<String, String> map, String key) {
        String address = map.get(key);
        if (address != null && !address.isBlank()) {
            viewers.add(address);
        }
    }

    /**
     * Returns the OrgRegistry address for the given chain identifier.
     *
     * @throws IllegalStateException if no address is configured for the identifier
     */
    public String requireOrgRegistry(String chainIdentifier) {
        return require(orgRegistry, chainIdentifier, "OrgRegistry");
    }

    /**
     * Returns the PermissionRegistry address for the given chain identifier.
     *
     * @throws IllegalStateException if no address is configured for the identifier
     */
    public String requirePermissionRegistry(String chainIdentifier) {
        return require(permissionRegistry, chainIdentifier, "PermissionRegistry");
    }

    /**
     * Returns the DappRegistry address for the given chain identifier.
     *
     * @throws IllegalStateException if no address is configured for the identifier
     */
    public String requireDappRegistry(String chainIdentifier) {
        return require(dappRegistry, chainIdentifier, "DappRegistry");
    }

    /**
     * Returns the EcosystemTrustedIssuersRegistry address for the given chain identifier.
     *
     * @throws IllegalStateException if no address is configured for the identifier
     */
    public String requireEcosystemTir(String chainIdentifier) {
        return require(ecosystemTir, chainIdentifier, "EcosystemTrustedIssuersRegistry");
    }

    /**
     * Returns the ONCHAINID ClaimIssuer contract address for the given chain identifier.
     *
     * @throws IllegalStateException if no address is configured for the identifier
     */
    public String requireClaimIssuer(String chainIdentifier) {
        return require(claimIssuer, chainIdentifier, "ClaimIssuer");
    }

    /** Whether a repo-market factory is configured for the chain (no exception). */
    public java.util.Optional<String> findRepoMarketFactory(String chainIdentifier) {
        String address = repoMarketFactory.get(chainIdentifier.toLowerCase().replace('_', '-'));
        return address == null || address.isBlank() ? java.util.Optional.empty() : java.util.Optional.of(address);
    }

    /** As {@link #requireTrexFactory(String)}, also finding an entry keyed {@code <chain>-<network>} (see {@link #keysOf}). */
    public String requireTrexFactory(ChainConfig chain) {
        return require(trexFactory, chain, "EwpgTREXFactory");
    }

    /** As {@link #requireIdFactory(String)}, also finding an entry keyed {@code <chain>-<network>} (see {@link #keysOf}). */
    public String requireIdFactory(ChainConfig chain) {
        return require(idFactory, chain, "IdFactory");
    }

    /** As {@link #requireClaimIssuer(String)}, also finding an entry keyed {@code <chain>-<network>} (see {@link #keysOf}). */
    public String requireClaimIssuer(ChainConfig chain) {
        return require(claimIssuer, chain, "ClaimIssuer");
    }

    /** As {@link #requireOrgRegistry(String)}, also finding an entry keyed {@code <chain>-<network>} (see {@link #keysOf}). */
    public String requireOrgRegistry(ChainConfig chain) {
        return require(orgRegistry, chain, "OrgRegistry");
    }

    /** As {@link #requirePermissionRegistry(String)}, also finding an entry keyed {@code <chain>-<network>} (see {@link #keysOf}). */
    public String requirePermissionRegistry(ChainConfig chain) {
        return require(permissionRegistry, chain, "PermissionRegistry");
    }

    /** As {@link #requireDappRegistry(String)}, also finding an entry keyed {@code <chain>-<network>} (see {@link #keysOf}). */
    public String requireDappRegistry(ChainConfig chain) {
        return require(dappRegistry, chain, "DappRegistry");
    }

    /** As {@link #requireEcosystemTir(String)}, also finding an entry keyed {@code <chain>-<network>} (see {@link #keysOf}). */
    public String requireEcosystemTir(ChainConfig chain) {
        return require(ecosystemTir, chain, "EcosystemTrustedIssuersRegistry");
    }

    /** The configured SLH-DSA verifier of a chain, see {@link #getSlhDsaVerifier()}. */
    public String requireSlhDsaVerifier(ChainConfig chain) {
        return require(slhDsaVerifier, chain, "SLH-DSA verifier");
    }

    /**
     * The keys under which an address can be configured for a chain, most specific first: its identifier
     * ({@code ETHEREUM_SEPOLIA} becomes {@code ethereum-sepolia}), then {@code <chain>-<network>}
     * ({@code ethereum-testnet}), the form {@code application.yml} and the token deployment services use. Without the
     * second key, an address configured the documented way is never found for a chain named after its testnet.
     */
    public static List<String> keysOf(ChainConfig chain) {
        String identifier = chain.getIdentifier();
        List<String> keys = new ArrayList<>();
        keys.add(identifier.toLowerCase().replace('_', '-'));
        int split = identifier.lastIndexOf('_');
        if (split > 0 && chain.getNetworkType() != null) {
            keys.add(identifier.substring(0, split).toLowerCase().replace('_', '-') + "-"
                    + chain.getNetworkType().name().toLowerCase());
        }
        return keys;
    }

    private String require(Map<String, String> map, ChainConfig chain, String contractName) {
        List<String> keys = keysOf(chain);
        for (String key : keys) {
            String address = map.get(key);
            if (address != null && !address.isBlank()) {
                return address;
            }
        }
        throw new IllegalStateException(contractName + " address not configured for chain: " + chain.getIdentifier()
                + " (looked under " + keys + "). Set the corresponding environment variable "
                + "(e.g. TREX_FACTORY_ETH_TESTNET).");
    }

    private String require(Map<String, String> map, String key, String contractName) {
        // Normalise: "ETHEREUM_TESTNET" → "ethereum-testnet"
        String normalized = key.toLowerCase().replace('_', '-');
        String address = map.get(normalized);
        if (address == null || address.isBlank()) {
            throw new IllegalStateException(
                    contractName + " address not configured for chain: " + key
                    + ". Set the corresponding environment variable (e.g. TREX_FACTORY_ETH_TESTNET).");
        }
        return address;
    }

    // ── Getters / Setters (required by @ConfigurationProperties) ─────────────

    public Map<String, String> getSlhDsaVerifier() { return slhDsaVerifier; }
    public void setSlhDsaVerifier(Map<String, String> m) { this.slhDsaVerifier = m; }

    public Map<String, String> getRepoMarketFactory() { return repoMarketFactory; }
    public void setRepoMarketFactory(Map<String, String> m) { this.repoMarketFactory = m; }

    public Map<String, String> getAssetTokenFactory() { return assetTokenFactory; }
    public void setAssetTokenFactory(Map<String, String> m) { this.assetTokenFactory = m; }

    public Map<String, String> getTrexFactory() { return trexFactory; }
    public void setTrexFactory(Map<String, String> m) { this.trexFactory = m; }

    public Map<String, String> getIdFactory() { return idFactory; }
    public void setIdFactory(Map<String, String> m) { this.idFactory = m; }

    public Map<String, String> getConfidentialFactory() { return confidentialFactory; }
    public void setConfidentialFactory(Map<String, String> m) { this.confidentialFactory = m; }

    public Map<String, String> getConfidentialIdentityRegistry() { return confidentialIdentityRegistry; }
    public void setConfidentialIdentityRegistry(Map<String, String> m) { this.confidentialIdentityRegistry = m; }

    public Map<String, String> getConfidentialOperatorViewer() { return confidentialOperatorViewer; }
    public void setConfidentialOperatorViewer(Map<String, String> m) { this.confidentialOperatorViewer = m; }

    public Map<String, String> getConfidentialAuditorViewer() { return confidentialAuditorViewer; }
    public void setConfidentialAuditorViewer(Map<String, String> m) { this.confidentialAuditorViewer = m; }

    public Map<String, String> getOrgRegistry() { return orgRegistry; }
    public void setOrgRegistry(Map<String, String> m) { this.orgRegistry = m; }

    public Map<String, String> getPermissionRegistry() { return permissionRegistry; }
    public void setPermissionRegistry(Map<String, String> m) { this.permissionRegistry = m; }

    public Map<String, String> getDappRegistry() { return dappRegistry; }
    public void setDappRegistry(Map<String, String> m) { this.dappRegistry = m; }

    public Map<String, String> getPermissionOracle() { return permissionOracle; }
    public void setPermissionOracle(Map<String, String> m) { this.permissionOracle = m; }

    public Map<String, String> getEcosystemTir() { return ecosystemTir; }
    public void setEcosystemTir(Map<String, String> m) { this.ecosystemTir = m; }

    public Map<String, String> getClaimIssuer() { return claimIssuer; }
    public void setClaimIssuer(Map<String, String> m) { this.claimIssuer = m; }
}
