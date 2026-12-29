-- WarrantyPro Supabase / PostgreSQL Migration 0002: Row-Level Security & Private Storage Policies
-- Zero client-trusted owner IDs: all policies derive identity from auth.uid().
-- Founders/operators do NOT have SELECT access to customer products, documents, or raw invoices.

ALTER TABLE public.profiles ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.households ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.household_memberships ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.household_invitations ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.products ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.warranties ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.documents ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.document_links ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.product_access_grants ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.document_access_grants ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.extraction_jobs ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.extraction_items ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.service_records ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.claim_drafts ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.reminder_preferences ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.consent_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.scheduled_jobs ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.delivery_attempts ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.notifications ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.provider_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.tickets ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ticket_messages ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ticket_attachments ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.ai_usage_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.analytics_events ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.audit_events ENABLE ROW LEVEL SECURITY;

-- Profiles: user owns their row only
CREATE POLICY profiles_self_select ON public.profiles FOR SELECT USING (id = auth.uid());
CREATE POLICY profiles_self_update ON public.profiles FOR UPDATE USING (id = auth.uid()) WITH CHECK (id = auth.uid() AND is_operator = FALSE);

-- Products: private by default; shared only via non-revoked product_access_grants
CREATE POLICY products_select ON public.products FOR SELECT USING (
  owner_id = auth.uid()
  OR EXISTS (
    SELECT 1 FROM public.product_access_grants g
    WHERE g.product_id = products.id
      AND g.grantee_user_id = auth.uid()
      AND g.revoked_at IS NULL
  )
);
CREATE POLICY products_insert ON public.products FOR INSERT WITH CHECK (owner_id = auth.uid());
CREATE POLICY products_update ON public.products FOR UPDATE USING (
  owner_id = auth.uid()
  OR EXISTS (
    SELECT 1 FROM public.product_access_grants g
    WHERE g.product_id = products.id
      AND g.grantee_user_id = auth.uid()
      AND g.role = 'editor'
      AND g.revoked_at IS NULL
  )
);
CREATE POLICY products_delete ON public.products FOR DELETE USING (owner_id = auth.uid());

-- Warranties follow explicit product ownership / access grants
CREATE POLICY warranties_select ON public.warranties FOR SELECT USING (
  owner_id = auth.uid()
  OR EXISTS (
    SELECT 1 FROM public.product_access_grants g
    WHERE g.product_id = warranties.product_id
      AND g.grantee_user_id = auth.uid()
      AND g.revoked_at IS NULL
  )
);
CREATE POLICY warranties_write ON public.warranties FOR ALL USING (owner_id = auth.uid()) WITH CHECK (owner_id = auth.uid());

-- Documents: explicit document_access_grants ONLY (sharing a product never leaks the invoice)
CREATE POLICY documents_select ON public.documents FOR SELECT USING (
  owner_id = auth.uid()
  OR EXISTS (
    SELECT 1 FROM public.document_access_grants dg
    WHERE dg.document_id = documents.id
      AND dg.grantee_user_id = auth.uid()
      AND dg.revoked_at IS NULL
  )
);
CREATE POLICY documents_insert ON public.documents FOR INSERT WITH CHECK (owner_id = auth.uid());
CREATE POLICY documents_update ON public.documents FOR UPDATE USING (owner_id = auth.uid()) WITH CHECK (owner_id = auth.uid());
CREATE POLICY documents_delete ON public.documents FOR DELETE USING (owner_id = auth.uid());

-- Product & document grants controlled strictly by owner
CREATE POLICY pag_owner_all ON public.product_access_grants FOR ALL USING (owner_id = auth.uid()) WITH CHECK (owner_id = auth.uid());
CREATE POLICY pag_grantee_read ON public.product_access_grants FOR SELECT USING (grantee_user_id = auth.uid());
CREATE POLICY dag_owner_all ON public.document_access_grants FOR ALL USING (owner_id = auth.uid()) WITH CHECK (owner_id = auth.uid());
CREATE POLICY dag_grantee_read ON public.document_access_grants FOR SELECT USING (grantee_user_id = auth.uid());

-- Notifications & preferences: strictly owner
CREATE POLICY notif_self ON public.notifications FOR ALL USING (user_id = auth.uid()) WITH CHECK (user_id = auth.uid());
CREATE POLICY prefs_self ON public.reminder_preferences FOR ALL USING (user_id = auth.uid()) WITH CHECK (user_id = auth.uid());
CREATE POLICY consent_self_read ON public.consent_events FOR SELECT USING (user_id = auth.uid());
CREATE POLICY consent_self_insert ON public.consent_events FOR INSERT WITH CHECK (user_id = auth.uid());

-- Service records & claim drafts
CREATE POLICY service_owner ON public.service_records FOR ALL USING (owner_id = auth.uid()) WITH CHECK (owner_id = auth.uid());
CREATE POLICY claims_owner ON public.claim_drafts FOR ALL USING (owner_id = auth.uid()) WITH CHECK (owner_id = auth.uid());

-- Tickets: owner sees own tickets; MFA-verified operators can read/reply to assigned support queue ONLY
CREATE POLICY tickets_owner ON public.tickets FOR ALL USING (owner_id = auth.uid()) WITH CHECK (owner_id = auth.uid());
CREATE POLICY ticket_messages_owner ON public.ticket_messages FOR SELECT USING (
  EXISTS (SELECT 1 FROM public.tickets t WHERE t.id = ticket_messages.ticket_id AND t.owner_id = auth.uid())
);
CREATE POLICY ticket_messages_insert ON public.ticket_messages FOR INSERT WITH CHECK (
  author_user_id = auth.uid()
  AND EXISTS (SELECT 1 FROM public.tickets t WHERE t.id = ticket_messages.ticket_id AND t.owner_id = auth.uid())
);

-- Private Supabase Storage buckets (create via dashboard or CLI)
INSERT INTO storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
VALUES
  ('warranty-quarantine', 'warranty-quarantine', FALSE, 20971520, ARRAY['image/jpeg','image/png','application/pdf']),
  ('warranty-private', 'warranty-private', FALSE, 20971520, ARRAY['image/jpeg','image/png','application/pdf'])
ON CONFLICT (id) DO NOTHING;

-- Storage objects policy: prefix objects with <owner_id>/...
CREATE POLICY storage_vault_owner_read ON storage.objects FOR SELECT USING (
  bucket_id = 'warranty-private'
  AND (
    (storage.foldername(name))[1] = auth.uid()::text
    OR EXISTS (
      SELECT 1 FROM public.documents d
      JOIN public.document_access_grants dg ON dg.document_id = d.id
      WHERE d.object_key = storage.objects.name
        AND dg.grantee_user_id = auth.uid()
        AND dg.revoked_at IS NULL
    )
  )
);
CREATE POLICY storage_quarantine_owner_upload ON storage.objects FOR INSERT WITH CHECK (
  bucket_id = 'warranty-quarantine'
  AND (storage.foldername(name))[1] = auth.uid()::text
);
CREATE POLICY storage_vault_owner_delete ON storage.objects FOR DELETE USING (
  bucket_id IN ('warranty-private','warranty-quarantine')
  AND (storage.foldername(name))[1] = auth.uid()::text
);

-- Service-role only tables (no end-user direct access):
-- scheduled_jobs, provider_events, analytics_events, audit_events, delivery_attempts (read-own optional)
CREATE POLICY delivery_self_read ON public.delivery_attempts FOR SELECT USING (recipient_user_id = auth.uid());
