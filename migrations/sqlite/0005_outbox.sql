-- WarrantyPro SQLite Migration 0005: Local Sandbox Outbox for Email & SMS previews
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS sandbox_outbox (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  channel TEXT NOT NULL CHECK (channel IN ('email','sms','whatsapp')),
  recipient TEXT NOT NULL,
  subject TEXT,
  body TEXT NOT NULL,
  delivery_mode TEXT NOT NULL DEFAULT 'sandbox_captured' CHECK (delivery_mode IN ('sandbox_captured','sent_live')),
  provider_message_id TEXT,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_outbox_user ON sandbox_outbox(user_id, created_at);
