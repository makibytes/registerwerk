-- crypto-agility phase 2f.
-- A TOTP enrolment keeps the HMAC it was enrolled with (NULL = HMAC-SHA-1, every enrolment from before this column), so
-- the policy can move new enrolments to another hash without invalidating the authenticator apps already set up.
ALTER TABLE app_user ADD COLUMN totp_algorithm VARCHAR(40);
COMMENT ON COLUMN app_user.totp_algorithm IS
    'AlgorithmId of the HMAC behind the user''s TOTP codes (hmac-sha1, hmac-sha256, hmac-sha512); NULL = hmac-sha1.';

-- Password hashes carry a {scheme} prefix now (DelegatingPasswordEncoder); an Argon2 hash with its prefix is longer
-- than the 100 characters the column had. Widening only; a hash without a prefix is still read as bcrypt.
ALTER TABLE app_user ALTER COLUMN password_hash TYPE VARCHAR(255);
