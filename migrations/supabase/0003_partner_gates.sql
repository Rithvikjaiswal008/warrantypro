-- WarrantyPro Supabase / PostgreSQL Migration 0003: Stage 3 Partner Boundaries
CREATE TABLE public.verified_service_centers (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  brand TEXT NOT NULL,
  name TEXT NOT NULL,
  address TEXT NOT NULL,
  city TEXT NOT NULL,
  phone TEXT,
  directions_url TEXT,
  source_url TEXT NOT NULL,
  last_checked_at TIMESTAMPTZ NOT NULL,
  partner_booking_enabled BOOLEAN NOT NULL DEFAULT FALSE,
  is_sandbox_fixture BOOLEAN NOT NULL DEFAULT FALSE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE TABLE public.booking_requests (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_id UUID NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
  product_id UUID NOT NULL REFERENCES public.products(id) ON DELETE CASCADE,
  service_center_id UUID NOT NULL REFERENCES public.verified_service_centers(id),
  requested_date DATE NOT NULL,
  requested_slot TEXT NOT NULL,
  issue TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending_partner' CHECK (status IN ('pending_partner','confirmed','rejected','failed','cancelled')),
  partner_reference TEXT,
  failure_reason TEXT,
  is_sandbox BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);
CREATE UNIQUE INDEX idx_booking_no_double
  ON public.booking_requests(service_center_id, requested_date, requested_slot)
  WHERE status IN ('pending_partner','confirmed');

CREATE TABLE public.extension_orders (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_id UUID NOT NULL REFERENCES public.profiles(id) ON DELETE CASCADE,
  product_id UUID NOT NULL REFERENCES public.products(id) ON DELETE CASCADE,
  provider_name TEXT NOT NULL,
  plan_code TEXT NOT NULL,
  duration_months INT NOT NULL CHECK (duration_months >= 1),
  amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
  currency TEXT NOT NULL DEFAULT 'INR',
  eligibility_checked BOOLEAN NOT NULL DEFAULT FALSE,
  terms_accepted_at TIMESTAMPTZ,
  payment_status TEXT NOT NULL DEFAULT 'unpaid' CHECK (payment_status IN ('unpaid','pending','verified_paid','failed','refunded')),
  payment_event_id TEXT UNIQUE,
  policy_status TEXT NOT NULL DEFAULT 'not_issued' CHECK (policy_status IN ('not_issued','pending_issuance','issued','cancelled')),
  policy_reference TEXT,
  is_sandbox BOOLEAN NOT NULL DEFAULT TRUE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

ALTER TABLE public.verified_service_centers ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.booking_requests ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.extension_orders ENABLE ROW LEVEL SECURITY;
CREATE POLICY vsc_read_verified ON public.verified_service_centers FOR SELECT USING (is_sandbox_fixture = FALSE);
CREATE POLICY booking_owner ON public.booking_requests FOR ALL USING (owner_id = auth.uid()) WITH CHECK (owner_id = auth.uid());
CREATE POLICY extension_owner ON public.extension_orders FOR ALL USING (owner_id = auth.uid()) WITH CHECK (owner_id = auth.uid());
