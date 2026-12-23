import { Injectable, inject } from '@angular/core';
import { HttpClient } from '@angular/common/http';
import { Observable, map } from 'rxjs';
import { parseJsonPreservingBigNumbers } from '@registerwerk/ui';
import { environment } from '../../../environments/environment';
import { DualControlTokens, dualControlHeaders } from './dual-control-headers';
import { OperatorWallet, StarknetAccountStatus, WalletBalance, WalletDefault, WalletKey, WalletRole } from '../models';

export interface CantonPartyRequest {
  name: string;
  chainConfigId?: string;
  partyId?: string;
}

export interface AttachKeyRequest {
  name: string;
  type: 'SOLANA' | 'STELLAR';
  custodyType: 'PKCS11' | 'KMS';
  keyReference: string;
  /** 32 bytes, hex. Required for a PKCS#11 token; a cloud KMS reports its own. */
  publicKey?: string;
}

export interface RegisterKeyRequest {
  keyType: string;
  custodyType: 'EXTERNAL' | 'PKCS11' | 'KMS';
  keyRef?: string;
  publicKey?: string;
  role: 'RECOVERY' | 'COSIGNER';
}

@Injectable({ providedIn: 'root' })
export class WalletService {
  private readonly http = inject(HttpClient);
  private readonly base = `${environment.apiUrl}/admin/wallets`;
  private readonly defaultsBase = `${environment.apiUrl}/admin/wallet-defaults`;

  listWallets(): Observable<OperatorWallet[]> {
    return this.http.get<OperatorWallet[]>(this.base);
  }

  /** Every signer-lifecycle call needs step-up + a second approver (P4C-5). */
  generate(name: string, type: OperatorWallet['type'], tokens: DualControlTokens): Observable<OperatorWallet> {
    return this.http.post<OperatorWallet>(`${this.base}/generate`, { name, type }, { headers: dualControlHeaders(tokens) });
  }

  importRaw(name: string, type: OperatorWallet['type'], privateKey: string, tokens: DualControlTokens): Observable<OperatorWallet> {
    return this.http.post<OperatorWallet>(`${this.base}/import-raw`, { name, type, privateKey }, { headers: dualControlHeaders(tokens) });
  }

  /** Registers a Canton party (`WALLET_CANTON_PARTY`); without `partyId` a new one is allocated. */
  registerCantonParty(body: CantonPartyRequest, tokens: DualControlTokens): Observable<OperatorWallet> {
    return this.http.post<OperatorWallet>(`${this.base}/canton-party`, body, { headers: dualControlHeaders(tokens) });
  }

  importKeystore(name: string, password: string, file: File, tokens: DualControlTokens): Observable<OperatorWallet> {
    const form = new FormData();
    form.append('name', name);
    form.append('password', password);
    form.append('file', file, file.name);
    return this.http.post<OperatorWallet>(`${this.base}/import-keystore`, form, { headers: dualControlHeaders(tokens) });
  }

  attachHsm(name: string, keyAlias: string, address: string, tokens: DualControlTokens): Observable<OperatorWallet> {
    return this.http.post<OperatorWallet>(`${this.base}/attach-hsm`, { name, keyAlias, address }, { headers: dualControlHeaders(tokens) });
  }

  /** Attaches a cloud-KMS key version (`WALLET_ATTACH_KMS`); the address is derived from the key, `address` only cross-checks. */
  attachKms(body: { name: string; keyVersion: string; address?: string }, tokens: DualControlTokens): Observable<OperatorWallet> {
    return this.http.post<OperatorWallet>(`${this.base}/attach-kms`, body, { headers: dualControlHeaders(tokens) });
  }

  /** Attaches an existing Ed25519 key of a PKCS#11 token or cloud KMS as a Solana or Stellar wallet (`WALLET_ATTACH_KEY`). */
  attachKey(body: AttachKeyRequest, tokens: DualControlTokens): Observable<OperatorWallet> {
    return this.http.post<OperatorWallet>(`${this.base}/attach-key`, body, { headers: dualControlHeaders(tokens) });
  }

  listKeys(walletId: string): Observable<WalletKey[]> {
    return this.http.get<WalletKey[]>(`${this.base}/${walletId}/keys`);
  }

  /** Records a recovery or co-signer key beside the wallet's primary key (`WALLET_KEY_REGISTER`); nothing is generated. */
  registerKey(walletId: string, body: RegisterKeyRequest, tokens: DualControlTokens): Observable<WalletKey> {
    return this.http.post<WalletKey>(`${this.base}/${walletId}/keys`, body, { headers: dualControlHeaders(tokens) });
  }

  /** Retires a recorded key (`WALLET_KEY_RETIRE`); `compromised` means it must never count again. */
  retireKey(walletId: string, keyId: string, compromised: boolean, tokens: DualControlTokens): Observable<WalletKey> {
    return this.http.post<WalletKey>(`${this.base}/${walletId}/keys/${keyId}/retire`, { compromised },
      { headers: dualControlHeaders(tokens) });
  }

  exportKeystore(walletId: string, password: string, tokens: DualControlTokens): Observable<Blob> {
    return this.http.post(`${this.base}/${walletId}/export-keystore`, { password },
      { headers: dualControlHeaders(tokens), responseType: 'blob' });
  }

  exportRaw(walletId: string): Observable<string> {
    return this.http.post(`${this.base}/${walletId}/export-raw?confirm=true`, {}, { responseType: 'text' });
  }

  rename(walletId: string, name: string): Observable<OperatorWallet> {
    return this.http.patch<OperatorWallet>(`${this.base}/${walletId}`, { name });
  }

  /** Soft delete (P4C-5): refused (409) for a chain default or a key that ever signed on chain. */
  delete(walletId: string, tokens: DualControlTokens): Observable<void> {
    return this.http.delete<void>(`${this.base}/${walletId}`, { headers: dualControlHeaders(tokens) });
  }

  /** Reverses a soft delete inside the retention window. */
  restore(walletId: string, tokens: DualControlTokens): Observable<OperatorWallet> {
    return this.http.post<OperatorWallet>(`${this.base}/${walletId}/restore`, {}, { headers: dualControlHeaders(tokens) });
  }

  getById(walletId: string): Observable<OperatorWallet> {
    return this.http.get<OperatorWallet>(`${this.base}/${walletId}`);
  }

  getBalances(walletId: string): Observable<WalletBalance[]> {
    // Native balances are NUMERIC(96,18): 16+ significant digits stay exact (strings).
    return this.http.get(`${this.base}/${walletId}/balances`, { responseType: 'text' })
      .pipe(map((text) => parseJsonPreservingBigNumbers(text) as WalletBalance[]));
  }

  starknetAccount(chainId: string): Observable<StarknetAccountStatus> {
    return this.http.get<StarknetAccountStatus>(`${environment.apiUrl}/admin/starknet/chains/${chainId}/account`);
  }

  /** Deploys the chain's signer account; the account pays for it, so fund its address first. */
  deployStarknetAccount(chainId: string, tokens: DualControlTokens): Observable<{ txId: string }> {
    return this.http.post<{ txId: string }>(
      `${environment.apiUrl}/admin/starknet/chains/${chainId}/account/deploy`, null,
      { headers: dualControlHeaders(tokens) });
  }

  listDefaults(): Observable<WalletDefault[]> {
    return this.http.get<WalletDefault[]>(this.defaultsBase);
  }

  /**
   * Makes the wallet the default of a chain's roles. Without {@code role} it takes every role of the chain except the
   * voucher signer; the response lists the roles that changed.
   */
  setDefault(chainId: string, walletId: string, tokens: DualControlTokens, role?: WalletRole): Observable<WalletDefault[]> {
    const body = role ? { walletId, role } : { walletId };
    return this.http.put<WalletDefault[]>(`${this.defaultsBase}/${chainId}`, body, { headers: dualControlHeaders(tokens) });
  }
}
