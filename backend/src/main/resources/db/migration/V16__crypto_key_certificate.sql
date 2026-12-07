-- A key's X.509 certificate chain (PEM, leaf first), for purposes whose signatures name a certificate: the register
-- PDFs (document-signature). The certificate is not part of the key's identity: a CA can renew it for the same key, so
-- the column stays outside the identity trigger of crypto_key. Every change is an audit event (CRYPTO_KEY_CERTIFICATE_
-- ATTACHED with the certificate's fingerprint, subject, issuer, serial and validity).
ALTER TABLE crypto_key ADD COLUMN certificate_chain TEXT;
ALTER TABLE crypto_key ADD COLUMN certificate_set_at TIMESTAMPTZ;
