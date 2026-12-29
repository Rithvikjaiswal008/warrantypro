-- WarrantyPro Supabase / PostgreSQL Migration 0005: Outbox Audit (optional staging sink)
CREATE TABLE public.sandbox_outbox (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
  channel TEXT NOT NULL CHECK (channel IN ('email','sms','whatsapp')),
  recipient TEXT NOT NULL,
  subject TEXT,
  body TEXT NOT NULL,
  delivery_mode TEXT NOT NULL DEFAULT 'sandbox_captured' CHECK (delivery_mode IN ('sandbox_captured','sent_live')),
  provider_message_id TEXT,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
ALTER TABLE public.sandbox_outbox ENABLE ROW LEVEL SECURITY;
CREATE POLICY outbox_self ON public.sandbox_outbox FOR SELECT USING (user_id = auth.uid());
