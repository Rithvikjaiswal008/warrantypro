-- WarrantyPro SQLite Migration 0001: Stage 1 — Private Product Vault & Reminders
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS schema_migrations (
  version TEXT PRIMARY KEY,
  applied_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS profiles (
  id TEXT PRIMARY KEY,
  email TEXT NOT NULL UNIQUE COLLATE NOCASE,
  password_hash TEXT NOT NULL,
  full_name TEXT NOT NULL DEFAULT '',
  phone TEXT,
  region TEXT NOT NULL DEFAULT 'IN',
  locale TEXT NOT NULL DEFAULT 'en-IN',
  currency TEXT NOT NULL DEFAULT 'INR',
  timezone TEXT NOT NULL DEFAULT 'Asia/Kolkata',
  theme TEXT NOT NULL DEFAULT 'light' CHECK (theme IN ('light','dark','system')),
  email_verified_at TEXT,
  is_operator INTEGER NOT NULL DEFAULT 0 CHECK (is_operator IN (0,1)),
  mfa_enabled INTEGER NOT NULL DEFAULT 0 CHECK (mfa_enabled IN (0,1)),
  mfa_secret_enc TEXT,
  deleted_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS sessions (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  token_hash TEXT NOT NULL UNIQUE,
  csrf_token TEXT NOT NULL,
  mfa_verified_at TEXT,
  user_agent TEXT,
  ip_prefix TEXT,
  expires_at TEXT NOT NULL,
  revoked_at TEXT,
  created_at TEXT NOT NULL,
  last_seen_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_sessions_user ON sessions(user_id);
CREATE INDEX IF NOT EXISTS idx_sessions_token ON sessions(token_hash);

CREATE TABLE IF NOT EXISTS auth_tokens (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  purpose TEXT NOT NULL CHECK (purpose IN ('email_verify','password_reset')),
  token_hash TEXT NOT NULL UNIQUE,
  expires_at TEXT NOT NULL,
  used_at TEXT,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_auth_tokens_hash ON auth_tokens(token_hash);

CREATE TABLE IF NOT EXISTS mfa_recovery_codes (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  code_hash TEXT NOT NULL,
  used_at TEXT,
  created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS households (
  id TEXT PRIMARY KEY,
  name TEXT NOT NULL,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS household_memberships (
  id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  role TEXT NOT NULL CHECK (role IN ('owner','editor','viewer')),
  relationship TEXT,
  invited_by TEXT REFERENCES profiles(id) ON DELETE SET NULL,
  revoked_at TEXT,
  created_at TEXT NOT NULL,
  UNIQUE(household_id, user_id)
);
CREATE INDEX IF NOT EXISTS idx_hm_user ON household_memberships(user_id);

CREATE TABLE IF NOT EXISTS household_invitations (
  id TEXT PRIMARY KEY,
  household_id TEXT NOT NULL REFERENCES households(id) ON DELETE CASCADE,
  invited_by TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  recipient_email TEXT NOT NULL COLLATE NOCASE,
  role TEXT NOT NULL CHECK (role IN ('editor','viewer')),
  relationship TEXT,
  token_hash TEXT NOT NULL UNIQUE,
  status TEXT NOT NULL DEFAULT 'pending' CHECK (status IN ('pending','accepted','revoked','expired')),
  expires_at TEXT NOT NULL,
  accepted_by TEXT REFERENCES profiles(id) ON DELETE SET NULL,
  accepted_at TEXT,
  revoked_at TEXT,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_hi_email ON household_invitations(recipient_email);
CREATE INDEX IF NOT EXISTS idx_hi_token ON household_invitations(token_hash);

-- Products are private by default (owner_id only). Household sharing uses explicit grants.
CREATE TABLE IF NOT EXISTS products (
  id TEXT PRIMARY KEY,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  household_id TEXT REFERENCES households(id) ON DELETE SET NULL,
  name TEXT NOT NULL,
  brand TEXT NOT NULL,
  category TEXT NOT NULL,
  model_number TEXT,
  serial_number TEXT,
  retailer TEXT,
  purchase_date TEXT, -- Calendar DATE YYYY-MM-DD (nullable if unknown)
  purchase_price_minor INTEGER CHECK (purchase_price_minor IS NULL OR purchase_price_minor >= 0),
  currency TEXT NOT NULL DEFAULT 'INR',
  notes TEXT,
  archived_at TEXT,
  deleted_at TEXT,
  idempotency_key TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL,
  UNIQUE(owner_id, idempotency_key)
);
CREATE INDEX IF NOT EXISTS idx_products_owner ON products(owner_id);
CREATE INDEX IF NOT EXISTS idx_products_archived ON products(owner_id, archived_at, deleted_at);

CREATE TABLE IF NOT EXISTS warranties (
  id TEXT PRIMARY KEY,
  product_id TEXT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  coverage_type TEXT NOT NULL DEFAULT 'standard' CHECK (coverage_type IN ('standard','extended','accidental','component','other')),
  provider_name TEXT,
  term_mode TEXT NOT NULL CHECK (term_mode IN ('explicit_end','duration_months','unknown')),
  start_date TEXT,            -- Calendar DATE YYYY-MM-DD
  duration_months INTEGER CHECK (duration_months IS NULL OR (duration_months >= 1 AND duration_months <= 240)),
  explicit_end_date TEXT,     -- Calendar DATE YYYY-MM-DD (takes precedence when present)
  effective_end_date TEXT,    -- Computed clamped end DATE YYYY-MM-DD (NULL when unknown)
  date_source TEXT NOT NULL DEFAULT 'manual' CHECK (date_source IN ('printed_explicit','estimated_from_months','manual','ocr_reviewed','unknown')),
  coverage_summary TEXT,
  exclusions TEXT,
  revision INTEGER NOT NULL DEFAULT 1,
  is_primary INTEGER NOT NULL DEFAULT 1 CHECK (is_primary IN (0,1)),
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_warranties_product ON warranties(product_id);
CREATE INDEX IF NOT EXISTS idx_warranties_owner_end ON warranties(owner_id, effective_end_date);

CREATE TABLE IF NOT EXISTS documents (
  id TEXT PRIMARY KEY,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  storage_area TEXT NOT NULL CHECK (storage_area IN ('quarantine','vault','deleted')),
  object_key TEXT NOT NULL UNIQUE,
  original_filename TEXT NOT NULL,
  mime_type TEXT NOT NULL,
  byte_size INTEGER NOT NULL CHECK (byte_size > 0 AND byte_size <= 20971520),
  sha256 TEXT NOT NULL,
  page_count INTEGER,
  doc_kind TEXT NOT NULL DEFAULT 'invoice' CHECK (doc_kind IN ('invoice','warranty_card','service_receipt','claim_file','ticket_attachment','other')),
  scan_status TEXT NOT NULL DEFAULT 'pending' CHECK (scan_status IN ('pending','clean','rejected','failed')),
  scan_notes TEXT,
  extracted_text_preview TEXT,
  deleted_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_documents_owner ON documents(owner_id);

-- Many-to-many: supports several products per invoice & several documents per product.
CREATE TABLE IF NOT EXISTS document_links (
  id TEXT PRIMARY KEY,
  document_id TEXT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
  product_id TEXT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  page_hint INTEGER,
  created_at TEXT NOT NULL,
  UNIQUE(document_id, product_id)
);
CREATE INDEX IF NOT EXISTS idx_doclinks_product ON document_links(product_id);
CREATE INDEX IF NOT EXISTS idx_doclinks_doc ON document_links(document_id);

-- Explicit sharing grants: sharing a product NEVER implicitly shares its household invoice.
CREATE TABLE IF NOT EXISTS product_access_grants (
  id TEXT PRIMARY KEY,
  product_id TEXT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  grantee_user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  role TEXT NOT NULL CHECK (role IN ('viewer','editor')),
  revoked_at TEXT,
  created_at TEXT NOT NULL,
  UNIQUE(product_id, grantee_user_id)
);
CREATE INDEX IF NOT EXISTS idx_pag_grantee ON product_access_grants(grantee_user_id);

CREATE TABLE IF NOT EXISTS document_access_grants (
  id TEXT PRIMARY KEY,
  document_id TEXT NOT NULL REFERENCES documents(id) ON DELETE CASCADE,
  product_id TEXT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  grantee_user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  revoked_at TEXT,
  created_at TEXT NOT NULL,
  UNIQUE(document_id, product_id, grantee_user_id)
);
CREATE INDEX IF NOT EXISTS idx_dag_grantee ON document_access_grants(grantee_user_id);

CREATE TABLE IF NOT EXISTS reminder_preferences (
  user_id TEXT PRIMARY KEY REFERENCES profiles(id) ON DELETE CASCADE,
  in_app_enabled INTEGER NOT NULL DEFAULT 1 CHECK (in_app_enabled IN (0,1)),
  email_enabled INTEGER NOT NULL DEFAULT 0 CHECK (email_enabled IN (0,1)),
  push_enabled INTEGER NOT NULL DEFAULT 0 CHECK (push_enabled IN (0,1)),
  sms_enabled INTEGER NOT NULL DEFAULT 0 CHECK (sms_enabled IN (0,1)),
  whatsapp_enabled INTEGER NOT NULL DEFAULT 0 CHECK (whatsapp_enabled IN (0,1)),
  threshold_30 INTEGER NOT NULL DEFAULT 1 CHECK (threshold_30 IN (0,1)),
  threshold_14 INTEGER NOT NULL DEFAULT 1 CHECK (threshold_14 IN (0,1)),
  threshold_7 INTEGER NOT NULL DEFAULT 1 CHECK (threshold_7 IN (0,1)),
  threshold_1 INTEGER NOT NULL DEFAULT 1 CHECK (threshold_1 IN (0,1)),
  ai_extraction_consent INTEGER NOT NULL DEFAULT 0 CHECK (ai_extraction_consent IN (0,1)),
  ai_chat_consent INTEGER NOT NULL DEFAULT 0 CHECK (ai_chat_consent IN (0,1)),
  updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS consent_events (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  consent_type TEXT NOT NULL,
  granted INTEGER NOT NULL CHECK (granted IN (0,1)),
  source TEXT NOT NULL,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_consent_user ON consent_events(user_id);

-- Durable DB job queue for OCR scans & reminder delivery
CREATE TABLE IF NOT EXISTS scheduled_jobs (
  id TEXT PRIMARY KEY,
  job_type TEXT NOT NULL CHECK (job_type IN ('reminder_delivery','ocr_extraction','quarantine_cleanup')),
  dedup_key TEXT NOT NULL UNIQUE,
  owner_id TEXT REFERENCES profiles(id) ON DELETE CASCADE,
  payload_json TEXT NOT NULL,
  run_after TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'queued' CHECK (status IN ('queued','processing','completed','cancelled','failed')),
  attempts INTEGER NOT NULL DEFAULT 0,
  max_attempts INTEGER NOT NULL DEFAULT 3,
  last_error TEXT,
  locked_at TEXT,
  completed_at TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_jobs_due ON scheduled_jobs(status, run_after);

-- Reminder delivery ledger enforces UNIQUE delivery key per recipient, warranty revision, threshold & channel
CREATE TABLE IF NOT EXISTS delivery_attempts (
  id TEXT PRIMARY KEY,
  delivery_key TEXT NOT NULL UNIQUE,
  recipient_user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  product_id TEXT REFERENCES products(id) ON DELETE SET NULL,
  warranty_id TEXT REFERENCES warranties(id) ON DELETE SET NULL,
  warranty_revision INTEGER NOT NULL,
  threshold_days INTEGER NOT NULL,
  channel TEXT NOT NULL CHECK (channel IN ('in_app','email','push','sms','whatsapp')),
  state TEXT NOT NULL CHECK (state IN ('queued','accepted','delivered','failed','cancelled')),
  provider_message_id TEXT,
  idempotency_key TEXT,
  attempt_count INTEGER NOT NULL DEFAULT 1,
  error_message TEXT,
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_delivery_recipient ON delivery_attempts(recipient_user_id);
CREATE INDEX IF NOT EXISTS idx_delivery_provider_msg ON delivery_attempts(provider_message_id);

CREATE TABLE IF NOT EXISTS notifications (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  delivery_key TEXT UNIQUE,
  kind TEXT NOT NULL CHECK (kind IN ('warranty_expiry','ticket_update','household_invite','scan_complete','system')),
  title TEXT NOT NULL,
  body TEXT NOT NULL,
  link_path TEXT,
  read_at TEXT,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_notif_user ON notifications(user_id, read_at);

CREATE TABLE IF NOT EXISTS provider_events (
  id TEXT PRIMARY KEY,
  provider TEXT NOT NULL,
  event_id TEXT NOT NULL UNIQUE,
  event_type TEXT NOT NULL,
  provider_message_id TEXT,
  signature_valid INTEGER NOT NULL CHECK (signature_valid IN (0,1)),
  payload_redacted TEXT,
  processed_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS audit_events (
  id TEXT PRIMARY KEY,
  actor_user_id TEXT REFERENCES profiles(id) ON DELETE SET NULL,
  action TEXT NOT NULL,
  entity_type TEXT NOT NULL,
  entity_id TEXT,
  metadata_redacted TEXT,
  created_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_audit_created ON audit_events(created_at);
