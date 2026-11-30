CREATE TABLE IF NOT EXISTS kinnect_core.push_devices (
 user_id text NOT NULL REFERENCES kinnect_core.users(id) ON DELETE CASCADE,
 kind text NOT NULL CHECK (kind IN ('fcm', 'apns', 'voip')),
 token text NOT NULL,
 updated bigint NOT NULL,
 PRIMARY KEY (user_id, kind, token)
);

CREATE INDEX IF NOT EXISTS core_push_devices_token ON kinnect_core.push_devices(kind, token);

ALTER TABLE kinnect_core.push_devices ENABLE ROW LEVEL SECURITY;

DO $$
BEGIN
 IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'kinnect_api') THEN
  GRANT SELECT, INSERT, UPDATE, DELETE ON kinnect_core.push_devices TO kinnect_api;
  IF NOT EXISTS (
   SELECT 1 FROM pg_policies
   WHERE schemaname = 'kinnect_core' AND tablename = 'push_devices' AND policyname = 'backend_runtime'
  ) THEN
   CREATE POLICY backend_runtime ON kinnect_core.push_devices
    FOR ALL TO kinnect_api USING (true) WITH CHECK (true);
  END IF;
 END IF;
END $$;
