// SPDX-License-Identifier: MIT
pragma solidity ^0.8.36;

// Zama FHEVM (@fhevm/solidity) and OpenZeppelin Confidential Contracts, from npm and pinned by
// contracts/package-lock.json.
import {FHE, euint64} from "@fhevm/solidity/lib/FHE.sol";
import {CoprocessorConfig} from "@fhevm/solidity/lib/Impl.sol";
import {ERC7984} from "@openzeppelin/confidential-contracts/token/ERC7984/ERC7984.sol";
import "../documents/EwpgDocumentManagement.sol";

/**
 * @title EwpgConfidentialBase
 * @notice What both confidential security tokens add to ERC-7984: the registry's viewer access, an
 *         on-chain verified disclosure of the total supply, eWpG documents, and whole-unit decimals.
 *
 * @dev The FHEVM host-contract addresses (ACL, the FHEVMExecutor "coprocessor" and the KMSVerifier)
 *      are supplied at construction through {FhevmInfra} rather than taken from the library's
 *      `ZamaConfig`, so a deployment does not depend on which networks the library knows.
 *
 * @dev Viewer model. Registerwerk is the confidential-token client: the registry operator and an
 *      auditor (and, for ERC-3643, the issuer's bound wallet) must be able to decrypt the register.
 *      ERC-7984 already allows each holder to decrypt only its own balance. {addViewer} additionally
 *      grants a registry-managed set of global viewers every balance, total-supply and transferred-amount
 *      handle created from then on. Zama's ACL is additive and per handle: there is no revocation, so a
 *      removed viewer keeps what it was already allowed to read. (ERC7984ObserverAccess is not used:
 *      there only the account itself can appoint its observer, which cannot express a view the
 *      register imposes.)
 */
abstract contract EwpgConfidentialBase is ERC7984, EwpgDocumentManagement {
    /// @dev The three FHEVM host-contract addresses a deploying factory must supply.
    struct FhevmInfra {
        address aclAddress;
        address coprocessorAddress;
        address kmsVerifierAddress;
    }

    mapping(address => bool) public isViewer;
    address[] private _viewers;

    bytes32 public immutable assetId;

    /// @notice requestId => the total-supply handle that was made publicly decryptable for it.
    mapping(uint256 => euint64) public supplyDisclosureHandle;
    mapping(uint256 => bool) public supplyDisclosureFulfilled;
    /// @notice The supply of the NEWEST fulfilled disclosure request (see {lastDisclosureRequestId}).
    uint64 public lastDisclosedSupply;
    uint256 public lastDisclosureRequestId;
    uint256 private _nextDisclosureRequestId;

    event ViewerAdded(address indexed viewer);
    event ViewerRemoved(address indexed viewer);
    event SupplyDisclosureRequested(uint256 indexed requestId, euint64 handle);
    event SupplyDisclosureFulfilled(uint256 indexed requestId, uint64 supply);

    error UnknownDisclosureRequest(uint256 requestId);
    error DisclosureAlreadyFulfilled(uint256 requestId);
    error NothingIssued();

    constructor(
        bytes32 _assetId,
        string memory name_,
        string memory symbol_,
        FhevmInfra memory infra,
        address[] memory initialViewers
    ) ERC7984(name_, symbol_, "") {
        assetId = _assetId;
        FHE.setCoprocessor(CoprocessorConfig({
            ACLAddress: infra.aclAddress,
            CoprocessorAddress: infra.coprocessorAddress,
            KMSVerifierAddress: infra.kmsVerifierAddress
        }));
        // Provisioned from the first block, so the first mint is already reconcilable.
        for (uint256 i = 0; i < initialViewers.length; i++) {
            _addViewer(initialViewers[i]);
        }
    }

    /// @notice 0: the register counts whole units.
    function decimals() public view virtual override returns (uint8) {
        return 0;
    }

    /// @dev Reverts unless the caller may administer the register side of this token.
    function _requireRegistryAdmin() internal view virtual;

    // ── Viewers ───────────────────────────────────────────────────────────────

    /// @notice Grants `viewer` decrypt rights on every balance, supply and transfer handle created from
    ///         now on.
    function addViewer(address viewer) external {
        _requireRegistryAdmin();
        _addViewer(viewer);
    }

    /// @notice Stops granting `viewer` rights on handles created from now on. Rights already granted
    ///         cannot be revoked (see the contract note).
    function removeViewer(address viewer) external {
        _requireRegistryAdmin();
        if (!isViewer[viewer]) return;
        isViewer[viewer] = false;
        uint256 length = _viewers.length;
        for (uint256 i = 0; i < length; i++) {
            if (_viewers[i] == viewer) {
                _viewers[i] = _viewers[length - 1];
                _viewers.pop();
                break;
            }
        }
        emit ViewerRemoved(viewer);
    }

    function viewers() external view returns (address[] memory) {
        return _viewers;
    }

    function _addViewer(address viewer) private {
        if (viewer == address(0) || isViewer[viewer]) return;
        isViewer[viewer] = true;
        _viewers.push(viewer);
        emit ViewerAdded(viewer);
    }

    function _allowViewers(euint64 handle) private {
        uint256 length = _viewers.length;
        for (uint256 i = 0; i < length; i++) {
            FHE.allow(handle, _viewers[i]);
        }
    }

    /// @dev Every mint, burn and transfer ends here (extensions call down to it), and each produces new
    ///      handles that carry no earlier grants.
    function _update(address from, address to, euint64 amount)
        internal
        virtual
        override
        returns (euint64 transferred)
    {
        transferred = super._update(from, to, amount);
        _allowViewers(transferred);
        if (from != address(0)) _allowViewers(confidentialBalanceOf(from));
        if (to != address(0)) _allowViewers(confidentialBalanceOf(to));
        if (from == address(0) || to == address(0)) _allowViewers(confidentialTotalSupply());
    }

    // ── Total-supply disclosure (public decryption, verified on-chain) ────────

    /// @notice Makes the current total supply publicly decryptable and opens a disclosure request bound
    ///         to that handle. Anyone may then fetch the cleartext and the KMS decryption proof from the
    ///         Zama relayer and pass them to {fulfillSupplyDisclosure}.
    function requestSupplyDisclosure() external returns (uint256 requestId) {
        _requireRegistryAdmin();
        euint64 supply = confidentialTotalSupply();
        if (!FHE.isInitialized(supply)) revert NothingIssued();
        euint64 handle = FHE.makePubliclyDecryptable(supply);
        requestId = ++_nextDisclosureRequestId;
        supplyDisclosureHandle[requestId] = handle;
        emit SupplyDisclosureRequested(requestId, handle);
    }

    /// @notice Records the cleartext of a requested supply once the KMS signatures over it verify.
    ///         Permissionless on purpose: the proof, not the caller, is the authority.
    function fulfillSupplyDisclosure(
        uint256 requestId,
        bytes calldata abiEncodedCleartexts,
        bytes calldata decryptionProof
    ) external {
        euint64 handle = supplyDisclosureHandle[requestId];
        if (!FHE.isInitialized(handle)) revert UnknownDisclosureRequest(requestId);
        if (supplyDisclosureFulfilled[requestId]) revert DisclosureAlreadyFulfilled(requestId);

        bytes32[] memory handlesList = new bytes32[](1);
        handlesList[0] = FHE.toBytes32(handle);
        // Reverts unless enough registered KMS signers signed exactly these handles and cleartexts.
        FHE.checkSignatures(handlesList, abiEncodedCleartexts, decryptionProof);

        uint64 decryptedSupply = abi.decode(abiEncodedCleartexts, (uint64));
        supplyDisclosureFulfilled[requestId] = true;
        // An older request's proof stays valid, so it can arrive after a newer one: it is recorded
        // (flag and event) but never overwrites the newer figure.
        if (requestId > lastDisclosureRequestId) {
            lastDisclosedSupply = decryptedSupply;
            lastDisclosureRequestId = requestId;
        }
        emit SupplyDisclosureFulfilled(requestId, decryptedSupply);
    }

    // ── Document admin guard ──────────────────────────────────────────────────

    function _requireDocumentAdmin() internal view override {
        _requireRegistryAdmin();
    }
}
