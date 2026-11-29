import { BOND_STANDARD_CHAINS } from './bond-issuance-wizard.component';

describe('BondIssuanceWizardComponent', () => {
  it('deploys every offered bond standard to a chain that supports it', () => {
    // Mirrors AssetDeploymentService.validateDeploymentSupport.
    expect(BOND_STANDARD_CHAINS).toEqual({
      ERC3525: 'ETHEREUM',
      DAML_BOND_FIXED: 'CANTON',
      DAML_BOND_FLOATING: 'CANTON',
      DAML_BOND_ZERO: 'CANTON',
      SPL_2022_BOND: 'SOLANA',
      STARKNET_ERC3525: 'STARKNET',
    });
  });
});
