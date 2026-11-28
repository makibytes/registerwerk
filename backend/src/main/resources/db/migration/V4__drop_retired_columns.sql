-- Columns whose fields were deprecated and ignored.
-- migration-safety: ack (company_trader_settings.immediate_settlement_enabled has been ignored since the seller took over the instant-settlement choice; it was always written false)
ALTER TABLE company_trader_settings DROP COLUMN immediate_settlement_enabled;
-- migration-safety: ack (legal_entity.idp_client_secret is unused: no code reads or writes it, and it may still hold a plaintext secret that should not be retained)
ALTER TABLE legal_entity DROP COLUMN idp_client_secret;
