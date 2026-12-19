-- Entity and asset numbers (ENT-YYYY-NNNNNN) came from a counter in memory: after a restart it began at 1 again,
-- and creating the next record failed on the unique number. One sequence now numbers both tables, continuing
-- after the highest number already used. The runtime role gets USAGE through the baseline's default privileges.
CREATE SEQUENCE registry_number_seq;

SELECT setval('registry_number_seq',
              COALESCE((SELECT max(substring(number FROM '^ENT-[0-9]{4}-([0-9]+)$')::bigint)
                          FROM (SELECT entity_number AS number FROM legal_entity
                                UNION ALL
                                SELECT asset_number FROM asset) AS used), 0) + 1,
              false);
