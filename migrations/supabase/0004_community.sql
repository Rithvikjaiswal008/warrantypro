-- WarrantyPro Supabase / PostgreSQL Migration 0004: Community (gated OFF until moderation operational)
CREATE TABLE public.community_reviews (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  author_user_id UUID REFERENCES public.profiles(id) ON DELETE SET NULL,
  author_display TEXT NOT NULL,
  center_name TEXT NOT NULL,
  rating INT NOT NULL CHECK (rating BETWEEN 1 AND 5),
  body TEXT NOT NULL,
  moderation_status TEXT NOT NULL DEFAULT 'pending' CHECK (moderation_status IN ('pending','published','hidden')),
  is_sandbox_fixture BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE public.community_tips (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  author_user_id UUID REFERENCES public.profiles(id) ON DELETE SET NULL,
  title TEXT NOT NULL,
  body TEXT NOT NULL,
  is_sandbox_fixture BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

ALTER TABLE public.community_reviews ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.community_tips ENABLE ROW LEVEL SECURITY;
CREATE POLICY reviews_read_pub ON public.community_reviews FOR SELECT USING (moderation_status = 'published' AND is_sandbox_fixture = FALSE);
CREATE POLICY reviews_insert_auth ON public.community_reviews FOR INSERT WITH CHECK (author_user_id = auth.uid());
CREATE POLICY tips_read_pub ON public.community_tips FOR SELECT USING (is_sandbox_fixture = FALSE);
