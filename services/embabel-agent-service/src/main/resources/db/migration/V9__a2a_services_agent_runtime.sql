-- An A2A service can also be an OpenJCockpit agent runtime that is called directly: it has no API key,
-- only the caller identity's token.
ALTER TABLE a2a_services ALTER COLUMN api_key_encrypted DROP NOT NULL;
ALTER TABLE a2a_services DROP CONSTRAINT a2a_services_type;
ALTER TABLE a2a_services ADD CONSTRAINT a2a_services_type CHECK (type IN ('litellm', 'agent-runtime'));
ALTER TABLE a2a_services ADD CONSTRAINT a2a_services_api_key CHECK (type <> 'litellm' OR api_key_encrypted IS NOT NULL);
