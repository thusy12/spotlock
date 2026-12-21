ALTER TABLE business_api_key DROP CONSTRAINT business_api_key_scopes_check;
ALTER TABLE business_api_key ADD CONSTRAINT business_api_key_scopes_check
    CHECK (cardinality(scopes) > 0 AND scopes <@ ARRAY['sessions:read', 'waitlist:read', 'risks:read']);
