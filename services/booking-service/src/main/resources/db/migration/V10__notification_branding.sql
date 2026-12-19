ALTER TABLE tenant
    ADD COLUMN email_colour varchar(7) CHECK (email_colour ~ '^#[0-9A-Fa-f]{6}$'),
    ADD COLUMN email_logo_url text CHECK (email_logo_url LIKE 'https://%');

ALTER TABLE waitlist_entry ADD COLUMN offer_sent_at timestamptz;
