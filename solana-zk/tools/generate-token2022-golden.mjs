// Writes the byte-level expectations the Java Token-2022 encoder is tested against, produced by the official
// @solana-program/token-2022 client (pinned in package.json). Run `npm run golden` after upgrading it.
import { writeFileSync } from 'node:fs';
import { AccountRole, createNoopSigner, getAddressDecoder, getBase58Decoder } from '@solana/kit';
import * as t from '@solana-program/token-2022';

const key = (n) => getAddressDecoder().decode(new Uint8Array(32).fill(n));
const signer = (n) => createNoopSigner(key(n));
const PAYER = key(1), MINT = key(2), HOLDER = key(3), SOURCE = key(4), DESTINATION = key(5), AUDITOR = key(6);
const payer = signer(1), mint = MINT;
const metadata = { name: 'Registerwerk Bond 2030 ü', symbol: 'DE000A3H2XS6', uri: 'urn:registerwerk:asset:0b6f' };
const { token2022 } = { token2022: t.TOKEN_2022_PROGRAM_ADDRESS };
const [ata] = await t.findAssociatedTokenPda({ owner: HOLDER, mint: MINT, tokenProgram: token2022 });

const instructions = {
  initializeMint2: t.getInitializeMint2Instruction({ mint, decimals: 0, mintAuthority: PAYER, freezeAuthority: PAYER }),
  initializeMintCloseAuthority: t.getInitializeMintCloseAuthorityInstruction({ mint, closeAuthority: PAYER }),
  initializePermanentDelegate: t.getInitializePermanentDelegateInstruction({ mint, delegate: PAYER }),
  initializeDefaultAccountStateFrozen: t.getInitializeDefaultAccountStateInstruction({ mint, state: t.AccountState.Frozen }),
  initializePausableConfig: t.getInitializePausableConfigInstruction({ mint, authority: PAYER }),
  initializeInterestBearingMint: t.getInitializeInterestBearingMintInstruction({ mint, rateAuthority: PAYER, rate: 0 }),
  initializeMetadataPointer: t.getInitializeMetadataPointerInstruction({ mint, authority: PAYER, metadataAddress: MINT }),
  initializeConfidentialTransferMint: t.getInitializeConfidentialTransferMintInstruction({
    mint, authority: PAYER, autoApproveNewAccounts: false, auditorElgamalPubkey: AUDITOR }),
  initializeTokenMetadata: t.getInitializeTokenMetadataInstruction({
    metadata: MINT, updateAuthority: PAYER, mint, mintAuthority: payer, ...metadata }),
  createAssociatedTokenIdempotent: t.getCreateAssociatedTokenIdempotentInstruction({ payer, ata, owner: HOLDER, mint }),
  freezeAccount: t.getFreezeAccountInstruction({ account: SOURCE, mint, owner: payer }),
  thawAccount: t.getThawAccountInstruction({ account: SOURCE, mint, owner: payer }),
  pause: t.getPauseInstruction({ mint, authority: payer }),
  resume: t.getResumeInstruction({ mint, authority: payer }),
  mintToChecked: t.getMintToCheckedInstruction({ mint, token: DESTINATION, mintAuthority: payer, amount: 1500n, decimals: 0 }),
  transferChecked: t.getTransferCheckedInstruction({
    source: SOURCE, mint, destination: DESTINATION, authority: payer, amount: 9_007_199_254_740_993n, decimals: 0 }),
  burnChecked: t.getBurnCheckedInstruction({ account: SOURCE, mint, authority: payer, amount: 7n, decimals: 0 }),
};

const roles = { [AccountRole.READONLY]: '--', [AccountRole.WRITABLE]: 'w-', [AccountRole.READONLY_SIGNER]: '-s', [AccountRole.WRITABLE_SIGNER]: 'ws' };
const hex = (bytes) => Buffer.from(bytes).toString('hex');
const x = t.extension;
const fixed = {
  mintCloseAuthority: x('MintCloseAuthority', { closeAuthority: PAYER }),
  permanentDelegate: x('PermanentDelegate', { delegate: PAYER }),
  defaultAccountState: x('DefaultAccountState', { state: t.AccountState.Frozen }),
  pausable: x('PausableConfig', { authority: PAYER, paused: false }),
  interestBearing: x('InterestBearingConfig', { rateAuthority: PAYER, initializationTimestamp: 0n,
    preUpdateAverageRate: 0, lastUpdateTimestamp: 0n, currentRate: 0 }),
  metadataPointer: x('MetadataPointer', { authority: PAYER, metadataAddress: MINT }),
  confidentialTransferMint: x('ConfidentialTransferMint', { authority: PAYER, autoApproveNewAccounts: false,
    auditorElgamalPubkey: AUDITOR }),
};
const bond = [fixed.mintCloseAuthority, fixed.permanentDelegate, fixed.defaultAccountState, fixed.pausable,
  fixed.interestBearing, fixed.metadataPointer];
const confidential = [fixed.permanentDelegate, fixed.defaultAccountState, fixed.pausable, fixed.metadataPointer,
  fixed.confidentialTransferMint];
const tokenMetadata = x('TokenMetadata', { updateAuthority: PAYER, mint: MINT, ...metadata, additionalMetadata: new Map() });

const golden = {
  generatedBy: '@solana-program/token-2022 (solana-zk/tools/generate-token2022-golden.mjs)',
  keys: { payer: PAYER, mint: MINT, holder: HOLDER, source: SOURCE, destination: DESTINATION, auditor: AUDITOR,
    auditorHex: hex(new Uint8Array(32).fill(6)), associatedTokenAccount: ata },
  metadata,
  instructions: Object.fromEntries(Object.entries(instructions).map(([name, ix]) => [name, {
    programId: ix.programAddress,
    accounts: ix.accounts.map((a) => ({ pubkey: a.address, role: roles[a.role] })),
    data: hex(ix.data),
  }])),
  mintSizes: {
    NONE: t.getMintSize(),
    BOND: t.getMintSize(bond),
    BOND_WITH_METADATA: t.getMintSize([...bond, tokenMetadata]),
    CONFIDENTIAL: t.getMintSize(confidential),
    CONFIDENTIAL_WITH_METADATA: t.getMintSize([...confidential, tokenMetadata]),
  },
};
const out = new URL('../../backend/src/test/resources/solana/token2022-golden.json', import.meta.url);
writeFileSync(out, JSON.stringify(golden, null, 2) + '\n');
console.log('wrote', out.pathname);
