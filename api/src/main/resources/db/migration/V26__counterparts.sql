-- CP9.2: the account on the other side of a transfer, as the bank names it ("In contul", "Din contul"). Like the user's
-- own accounts: the IBAN only as HMAC and masked form, plus the bank it belongs to.
CREATE TABLE counterpart (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    household_id   bigint NOT NULL REFERENCES household (id),
    iban_hash      bytea  NOT NULL CHECK (octet_length(iban_hash) = 32),
    iban_masked    text   NOT NULL CHECK (length(regexp_replace(iban_masked, '[^0-9]', '', 'g')) <= 6),
    bank           text,
    -- Derived: the name the bank prints most often with it, and whether ING moves Round Up change there.
    holder         text,
    round_up       boolean NOT NULL DEFAULT false,
    -- The user's: what they call it, and whose it is (NULL = not said).
    name           text CHECK (btrim(name) <> ''),
    belongs        text CHECK (belongs IN ('OTHER', 'CURRENT', 'SAVINGS')),
    -- One of the user's uploaded accounts. AUTO: learned from pairs or from the account's own IBAN, recomputed; USER: said so.
    account_id     bigint REFERENCES account (id),
    account_source text CHECK (account_source IN ('AUTO', 'USER')),
    CONSTRAINT counterpart_iban_uq UNIQUE (household_id, iban_hash),
    CHECK ((account_id IS NULL) = (account_source IS NULL)),
    CHECK (account_source IS DISTINCT FROM 'USER' OR belongs IS NULL)
);

ALTER TABLE transaction
    ADD COLUMN counterpart_id      bigint REFERENCES counterpart (id),
    ADD COLUMN counterpart_checked boolean NOT NULL DEFAULT false;
CREATE INDEX transaction_counterpart_idx ON transaction (counterpart_id);

-- An account of its own among the "merchants": the user's name covers several of them.
ALTER TABLE merchant ADD COLUMN counterpart_id bigint UNIQUE REFERENCES counterpart (id);

-- A one-sided transfer to an account of the user's that is not uploaded has no account_id to name.
ALTER TABLE transaction
    DROP CONSTRAINT transaction_transfer_ck,
    ADD CONSTRAINT transaction_transfer_ck CHECK (
        (transfer_pair_id IS NOT NULL) = (transfer_state IS NOT DISTINCT FROM 'PAIRED')
        AND (transfer_state IS NOT NULL OR transfer_account_id IS NULL)
        AND (transfer_state IS DISTINCT FROM 'PAIRED' OR transfer_account_id IS NOT NULL));
