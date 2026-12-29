-- CP9.1, from using the app on real exports.

-- Savings: money put aside or taken back. Like a transfer it is neither spending nor income.
INSERT INTO category (id, code, name, kind, sort_order) VALUES
    (20, 'DONATIONS', 'Donations', 'SPEND', 137),
    (21, 'SAVINGS', 'Savings', 'TRANSFER', 155);

UPDATE category_rule SET category_id = 21
WHERE source = 'SEED' AND pattern IN ('ROUND UP', 'DEPOZIT', 'ECONOMII', 'SAVINGS');

INSERT INTO category_rule (household_id, source, match_type, pattern, category_id)
SELECT 1, 'SEED', 'KEYWORD', k.pattern, c.id
FROM (VALUES
    ('DONATIONS', 'FUNDATIA'), ('DONATIONS', 'DONATIE'), ('DONATIONS', 'DONATIA'), ('DONATIONS', 'DONATION'),
    ('DONATIONS', 'UNICEF'), ('DONATIONS', 'SALVATI COPIII'), ('DONATIONS', 'CRUCEA ROSIE'),
    ('DONATIONS', 'DARUIESTE VIATA'), ('DONATIONS', 'HOSPICE'), ('DONATIONS', 'WWF'),
    ('SHOPPING', 'HORNBACH'), ('SHOPPING', 'MEDIA GALAXY'), ('SHOPPING', 'VINTED'),
    ('RESTAURANTS', 'SIMIGERIA'), ('EDUCATION', 'HUMANITAS'), ('EDUCATION', 'EDITURA')
) AS k(code, pattern)
JOIN category c ON c.code = k.code
ON CONFLICT ON CONSTRAINT category_rule_uq DO NOTHING;

-- Names on receipts that say nothing to a reader: Dr. Max pharmacies print "DRM <place>", eMAG its company's name.
INSERT INTO merchant_alias (match_type, pattern, merchant_key, source) VALUES
    ('PREFIX', 'DRM', 'DR MAX', 'SEED'),
    ('PREFIX', 'DR MAX', 'DR MAX', 'SEED'),
    ('PREFIX', 'DANTE INTERNAT', 'EMAG', 'SEED'),
    ('PREFIX', 'DANTE INTERNATIONAL', 'EMAG', 'SEED'),
    ('PREFIX', 'MEDIA GALAXY', 'MEDIA GALAXY', 'SEED'),
    ('PREFIX', 'SIMIGERIA MATEI', 'SIMIGERIA MATEI', 'SEED')
ON CONFLICT ON CONSTRAINT merchant_alias_uq DO NOTHING;

-- Which rules the stored merchants, categories and transfers were last computed with (ingest.DerivationRefresh).
CREATE TABLE derivation (
    one     boolean PRIMARY KEY DEFAULT true CHECK (one),
    version int NOT NULL
);
INSERT INTO derivation (version) VALUES (0);
