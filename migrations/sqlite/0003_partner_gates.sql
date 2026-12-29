-- WarrantyPro SQLite Migration 0003: Stage 3 — Partner Integration Boundaries (Gated OFF by default)
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS verified_service_centers (
  id TEXT PRIMARY KEY,
  brand TEXT NOT NULL,
  name TEXT NOT NULL,
  address TEXT NOT NULL,
  city TEXT NOT NULL,
  phone TEXT,
  directions_url TEXT,
  source_url TEXT NOT NULL,
  last_checked_at TEXT NOT NULL,
  partner_booking_enabled INTEGER NOT NULL DEFAULT 0 CHECK (partner_booking_enabled IN (0,1)),
  is_sandbox_fixture INTEGER NOT NULL DEFAULT 0 CHECK (is_sandbox_fixture IN (0,1)),
  created_at TEXT NOT NULL
);

-- Booking stays pending_partner until partner explicitly confirms with a partner_reference.
CREATE TABLE IF NOT EXISTS booking_requests (
  id TEXT PRIMARY KEY,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  product_id TEXT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
  service_center_id TEXT NOT NULL REFERENCES verified_service_centers(id) ON DELETE RESTRICT,
  requested_date TEXT NOT NULL,
  requested_slot TEXT NOT NULL,
  issue TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending_partner' CHECK (status IN ('pending_partner','confirmed','rejected','failed','cancelled')),
  partner_reference TEXT,
  failure_reason TEXT,
  is_sandbox INTEGER NOT NULL DEFAULT 1 CHECK (is_sandbox IN (0,1)),
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
-- Prevent double booking for active/pending slots at the same center
CREATE UNIQUE INDEX IF NOT EXISTS idx_booking_no_double
  ON booking_requests(service_center_id, requested_date, requested_slot)
  WHERE status IN ('pending_partner','confirmed');

-- Extension coverage is NEVER shown active until verified payment AND policy_reference exist.
CREATE TABLE IF NOT EXISTS extension_orders (
  id TEXT PRIMARY KEY,
  owner_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  product_id TEXT NOT NULL REFERENCES products(id) ON DELETE CASCADE,
  provider_name TEXT NOT NULL,
  plan_code TEXT NOT NULL,
  duration_months INTEGER NOT NULL CHECK (duration_months >= 1),
  amount_minor INTEGER NOT NULL CHECK (amount_minor > 0),
  currency TEXT NOT NULL DEFAULT 'INR',
  eligibility_checked INTEGER NOT NULL DEFAULT 0 CHECK (eligibility_checked IN (0,1)),
  terms_accepted_at TEXT,
  payment_status TEXT NOT NULL DEFAULT 'unpaid' CHECK (payment_status IN ('unpaid','pending','verified_paid','failed','refunded')),
  payment_event_id TEXT UNIQUE,
  policy_status TEXT NOT NULL DEFAULT 'not_issued' CHECK (policy_status IN ('not_issued','pending_issuance','issued','cancelled')),
  policy_reference TEXT,
  is_sandbox INTEGER NOT NULL DEFAULT 1 CHECK (is_sandbox IN (0,1)),
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

-- Community stays disabled behind COMMUNITY_ENABLED=false until moderation is operational
CREATE TABLE IF NOT EXISTS community_reports (
  id TEXT PRIMARY KEY,
  reporter_user_id TEXT NOT NULL REFERENCES profiles(id) ON DELETE CASCADE,
  target_type TEXT NOT NULL,
  target_id TEXT NOT NULL,
  reason TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'open' CHECK (status IN ('open','reviewed','actioned','dismissed')),
  created_at TEXT NOT NULL
);
