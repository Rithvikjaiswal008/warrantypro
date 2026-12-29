-- WarrantyPro SQLite Migration 0004: Community Reviews & Tips (gated behind COMMUNITY_ENABLED)
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS community_reviews (
  id TEXT PRIMARY KEY,
  author_user_id TEXT REFERENCES profiles(id) ON DELETE SET NULL,
  author_display TEXT NOT NULL,
  center_name TEXT NOT NULL,
  rating INTEGER NOT NULL CHECK (rating >= 1 AND rating <= 5),
  body TEXT NOT NULL,
  moderation_status TEXT NOT NULL DEFAULT 'published' CHECK (moderation_status IN ('pending','published','hidden')),
  is_sandbox_fixture INTEGER NOT NULL DEFAULT 0 CHECK (is_sandbox_fixture IN (0,1)),
  created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS community_tips (
  id TEXT PRIMARY KEY,
  author_user_id TEXT REFERENCES profiles(id) ON DELETE SET NULL,
  title TEXT NOT NULL,
  body TEXT NOT NULL,
  is_sandbox_fixture INTEGER NOT NULL DEFAULT 0 CHECK (is_sandbox_fixture IN (0,1)),
  created_at TEXT NOT NULL
);
