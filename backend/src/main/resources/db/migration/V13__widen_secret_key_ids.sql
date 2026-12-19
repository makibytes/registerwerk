-- crypto-agility phase 2c: the key id stored next to an envelope secret is now the KEK provider's real key id
-- (name and version, e.g. an AWS KMS key ARN), not just the provider name. app_user.totp_secret_kid already holds
-- 200 characters; travel_rule_peer.key_kid held 64, which an ARN does not fit. Widening only: no data changes.
ALTER TABLE travel_rule_peer ALTER COLUMN key_kid TYPE VARCHAR(200);
