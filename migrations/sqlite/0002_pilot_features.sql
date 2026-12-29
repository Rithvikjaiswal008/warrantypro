-- WarrantyPro SQLite Migration 0002: Stage 2 — OCR, Service, Claims, Support Tickets, Ops
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS extraction_jobs (
  id TEXT PRIMARY KEY,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  document_id TEXT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
  status TEXT NOT NULL CHECK (status IN ('queued','processing','needs_review','completed','failed','ocr_unavailable','committed')),
  engine TEXT NOT NULL DEFAULT 'none',
  llm_used INTEGER NOT NULL DEFAULT 0 CHECK (llm_used IN (0,1)),
  llm_consent_snapshot INTEGER NOT NULL DEFAULT 0 CHECK (llm_consent_snapshot IN (0,1)),
  raw_text_extracted TEXT,
  page_count INTEGER,
  error_message TEXT,
  commit_idempotency_key TEXT UNIQUE,
  attempts INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_extract_owner ON extraction_jobs(owner_id);

CREATE TABLE IF NOT EXISTS extraction_items (
  id TEXT PRIMARY KEY,
  job_id TEXT NOT NULL REFERENCES extraction_jobs(id) ON DELETE CASCADE,
  selected INTEGER NOT NULL DEFAULT 1 CHECK (selected IN (0,1)),
  product_name TEXT,
  brand TEXT,
  category TEXT,
  model_number TEXT,
  serial_number TEXT,
  retailer TEXT,
  purchase_date TEXT,
  purchase_price_minor INTEGER,
  term_mode TEXT NOT NULL DEFAULT 'unknown' CHECK (term_mode IN ('explicit_end','duration_months','unknown')),
  duration_months INTEGER,
  explicit_end_date TEXT,
  needs_review INTEGER NOT NULL DEFAULT 1 CHECK (needs_review IN (0,1)),
  review_reasons_json TEXT NOT NULL DEFAULT '[]',
  evidence_json TEXT NOT NULL DEFAULT '{}',
  committed_product_id TEXT REFERENCES products(id) ON DELETE SET NULL,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_ext_items_job ON extraction_items(job_id);

CREATE TABLE IF NOT EXISTS service_records (
  id TEXT PRIMARY KEY,
  product_id TEXT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  service_date TEXT NOT NULL, -- Calendar DATE YYYY-MM-DD
  provider_name TEXT NOT NULL,
  issue TEXT NOT NULL,
  cost_minor INTEGER NOT NULL DEFAULT 0 CHECK (cost_minor >= 0),
  currency TEXT NOT NULL DEFAULT 'INR',
  outcome TEXT NOT NULL DEFAULT 'completed',
  notes TEXT,
  supporting_document_id TEXT REFERENCES documents(id) ON DELETE SET NULL,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_service_product ON service_records(product_id);

CREATE TABLE IF NOT EXISTS claim_drafts (
  id TEXT PRIMARY KEY,
  product_id TEXT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  status TEXT NOT NULL DEFAULT 'draft' CHECK (status IN ('draft','filed_externally','closed')),
  issue_summary TEXT NOT NULL,
  checklist_json TEXT NOT NULL DEFAULT '[]',
  selected_document_ids_json TEXT NOT NULL DEFAULT '[]',
  manufacturer_ref TEXT,
  filed_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_claims_product ON claim_drafts(product_id);

CREATE TABLE IF NOT EXISTS tickets (
  id TEXT PRIMARY KEY,
  ticket_code TEXT NOT NULL UNIQUE,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  product_id TEXT REFERENCES products(id) ON DELETE SET NULL,
  category TEXT NOT NULL,
  priority TEXT NOT NULL CHECK (priority IN ('low','medium','high','critical')),
  status TEXT NOT NULL DEFAULT 'open' CHECK (status IN ('open','in_progress','waiting_user','resolved','reopened')),
  subject TEXT NOT NULL,
  description TEXT NOT NULL,
  assigned_to_user_id TEXT REFERENCES profiles(id) ON DELETE SET NULL,
  resolved_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_tickets_owner ON tickets(owner_id);
CREATE INDEX IF NOT EXISTS idx_tickets_status ON tickets(status);

CREATE TABLE IF NOT EXISTS ticket_messages (
  id TEXT PRIMARY KEY,
  ticket_id TEXT NOT NULL REFERENCES tickets(id) ON DELETE CASCADE,
  author_user_id TEXT REFERENCES profiles(id) ON DELETE SET NULL,
  author_role TEXT NOT NULL CHECK (author_role IN ('user','staff','system')),
  body TEXT NOT NULL,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_ticket_msg_ticket ON ticket_messages(ticket_id);

CREATE TABLE IF NOT EXISTS ticket_attachments (
  id TEXT PRIMARY KEY,
  ticket_id TEXT NOT NULL REFERENCES tickets(id) ON DELETE CASCADE,
  document_id TEXT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
  created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS ai_usage_events (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  feature TEXT NOT NULL CHECK (feature IN ('invoice_interpret','warranty_chat')),
  provider TEXT NOT NULL,
  model TEXT,
  status TEXT NOT NULL CHECK (status IN ('ok','unavailable','error','quota_exceeded','timeout','invalid_output')),
  input_chars INTEGER NOT NULL DEFAULT 0,
  output_chars INTEGER NOT NULL DEFAULT 0,
  estimated_cost_micros_usd INTEGER NOT NULL DEFAULT 0,
  latency_ms INTEGER NOT NULL DEFAULT 0,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_ai_usage_user_date ON ai_usage_events(user_id, created_at);

-- Minimal aggregate analytics (NO invoice text, files, chat, serial numbers, or personal contact details)
CREATE TABLE IF NOT EXISTS analytics_events (
  id TEXT PRIMARY KEY,
  event_name TEXT NOT NULL,
  user_bucket TEXT, -- hashed anonymous ID
  numeric_value INTEGER,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_analytics_name_date ON analytics_events(event_name, created_at);
