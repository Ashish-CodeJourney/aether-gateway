-- Per-key PII redaction policy (ADR-011). Mode is one of off | redact |
-- mask | block; categories lists the detector categories the mode acts
-- on. Existing keys keep today's behaviour: off, with every category
-- selected so switching the mode on later protects everything by default.
ALTER TABLE api_key
    ADD COLUMN pii_mode TEXT NOT NULL DEFAULT 'off'
        CHECK (pii_mode IN ('off', 'redact', 'mask', 'block')),
    ADD COLUMN pii_categories TEXT[] NOT NULL
        DEFAULT ARRAY['SECRET', 'EMAIL', 'IBAN', 'CREDIT_CARD', 'SSN', 'IP_ADDRESS', 'PHONE'];
