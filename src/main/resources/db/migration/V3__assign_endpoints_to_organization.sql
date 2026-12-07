ALTER TABLE webhook_endpoints ADD COLUMN organization_id BIGINT;

DO $$
DECLARE
    v_default_org_id BIGINT;
BEGIN
    SELECT id
      INTO v_default_org_id
      FROM organizations
     WHERE name = 'Default Organization'
     ORDER BY id ASC
     LIMIT 1;

    IF v_default_org_id IS NULL THEN
        INSERT INTO organizations (name, created_at)
        VALUES ('Default Organization', NOW())
        RETURNING id INTO v_default_org_id;
    END IF;

    UPDATE webhook_endpoints
       SET organization_id = v_default_org_id
     WHERE organization_id IS NULL;
END $$;

ALTER TABLE webhook_endpoints ALTER COLUMN organization_id SET NOT NULL;

ALTER TABLE webhook_endpoints
    ADD CONSTRAINT fk_webhook_endpoints_organization
    FOREIGN KEY (organization_id) REFERENCES organizations (id);

CREATE INDEX idx_webhook_endpoints_organization_id ON webhook_endpoints (organization_id);
