import { beforeEach, describe, expect, it, vi } from 'vitest';
import { TestBed } from '@angular/core/testing';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import { AttachKeyDialogComponent } from './attach-key-dialog.component';
import { RegisterKeyDialogComponent } from './register-key-dialog.component';
import { OperatorWallet } from '../../../core/models';

const wallet = { id: 'w1', name: 'Demo', type: 'EVM' } as OperatorWallet;

describe('AttachKeyDialogComponent', () => {
  let component: AttachKeyDialogComponent;
  const close = vi.fn();

  beforeEach(() => {
    close.mockReset();
    TestBed.configureTestingModule({
      imports: [AttachKeyDialogComponent],
      providers: [{ provide: MatDialogRef, useValue: { close } }],
    });
    component = TestBed.createComponent(AttachKeyDialogComponent).componentInstance;
  });

  it('needs a name and a key reference', () => {
    expect(component.valid).toBe(false);
    component.name = 'Solana HSM';
    component.keyReference = 'projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1';
    expect(component.valid).toBe(true);
  });

  it('requires the public key of a PKCS#11 token, which cannot report it', () => {
    component.name = 'Solana HSM';
    component.keyReference = 'pkcs11:token=rw;object=sol';
    component.custodyType = 'PKCS11';
    expect(component.valid).toBe(false);
    component.publicKey = '0x' + 'ab'.repeat(32);
    expect(component.valid).toBe(true);
  });

  it('refuses a public key that is not 32 bytes of hex, also for a KMS', () => {
    component.name = 'Stellar KMS';
    component.keyReference = 'arn:aws:kms:eu-central-1:1:key/2';
    component.publicKey = '0x1234';
    expect(component.valid).toBe(false);
  });

  it('submits the trimmed request and leaves out an empty public key', () => {
    component.name = '  Stellar KMS ';
    component.type = 'STELLAR';
    component.keyReference = ' arn:aws:kms:eu-central-1:1:key/2 ';
    component.submit();
    expect(close).toHaveBeenCalledWith({
      name: 'Stellar KMS', type: 'STELLAR', custodyType: 'KMS', keyReference: 'arn:aws:kms:eu-central-1:1:key/2',
    });
  });
});

describe('RegisterKeyDialogComponent', () => {
  let component: RegisterKeyDialogComponent;
  const close = vi.fn();

  beforeEach(() => {
    close.mockReset();
    TestBed.configureTestingModule({
      imports: [RegisterKeyDialogComponent],
      providers: [
        { provide: MatDialogRef, useValue: { close } },
        { provide: MAT_DIALOG_DATA, useValue: { wallet } },
      ],
    });
    component = TestBed.createComponent(RegisterKeyDialogComponent).componentInstance;
  });

  it('records a key held elsewhere only with an algorithm id and a hex public key', () => {
    expect(component.valid).toBe(false);
    component.keyType = 'ml-dsa-65';
    expect(component.valid).toBe(false);
    component.publicKey = 'not hex';
    expect(component.valid).toBe(false);
    component.publicKey = '0xab12cd34';
    expect(component.valid).toBe(true);
  });

  it('needs a reference for a key in an HSM or KMS, and then the public key is optional', () => {
    component.keyType = 'ml-dsa-65';
    component.custodyType = 'KMS';
    expect(component.valid).toBe(false);
    component.keyRef = 'projects/p/locations/l/keyRings/r/cryptoKeys/k/cryptoKeyVersions/1';
    expect(component.valid).toBe(true);
  });

  it('refuses an algorithm id that is not shaped like one', () => {
    component.keyType = 'ML DSA 65';
    component.publicKey = '0xab12';
    expect(component.valid).toBe(false);
  });

  it('submits a trimmed request with the chosen purpose', () => {
    component.keyType = ' ml-dsa-65 ';
    component.role = 'COSIGNER';
    component.publicKey = ' 0xab12 ';
    component.submit();
    expect(close).toHaveBeenCalledWith({ keyType: 'ml-dsa-65', custodyType: 'EXTERNAL', role: 'COSIGNER', publicKey: '0xab12' });
  });
});
