-- crypto-agility phase 2e: a Travel Rule peer's HMAC key can be replaced without cutting the peer off. While a key
-- rotation overlaps, the previous key still verifies until previous_key_valid_until; after that the row is as before.
-- Additive only.
ALTER TABLE travel_rule_peer ADD COLUMN hmac_key_previous_ciphertext TEXT;
ALTER TABLE travel_rule_peer ADD COLUMN previous_key_valid_until TIMESTAMPTZ;
ALTER TABLE travel_rule_peer ADD CONSTRAINT chk_trp_peer_previous_key
    CHECK ((hmac_key_previous_ciphertext IS NULL) = (previous_key_valid_until IS NULL));
