import { el, clear, fieldGroup, toast, confirmDialog, loadingCard } from "./ui.js";
import { icon } from "./icons.js";
import { api } from "./api.js";
import { formatEnIn } from "./dates.js";

export async function renderReminders(app) {
  const wrap = el("div", {}, loadingCard("Loading reminders…"));
  const res = await api("/api/notifications");
  clear(wrap);
  if (!res.ok) {
    wrap.appendChild(el("div", { class: "callout callout-danger", text: res.data.error || "Could not load reminders." }));
    return wrap;
  }
  const d = res.data.data;
  app.setUnreadCount(d.unreadCount || 0);

  const list = el("div", { class: "stack" });
  if (!(d.notifications || []).length) {
    list.appendChild(el("div", { class: "empty-state" },
      icon("bell", 28),
      el("h3", { text: "No alerts yet" }),
      el("p", { text: "Expiry alerts appear here at your enabled 30, 14, 7, and 1 day thresholds. Unknown dates never schedule alerts." })
    ));
  } else {
    for (const n of d.notifications) {
      list.appendChild(el("div", { class: "kv-box row-between" },
        el("div", {},
          el("div", { class: "row mb-2" },
            !n.read_at ? el("span", { class: "badge badge-info", text: "New" }) : null,
            el("strong", { text: n.title })
          ),
          el("p", { class: "text-sm text-muted", text: n.body })
        ),
        n.link_path ? el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Open", onClick: async () => {
          if (!n.read_at) await api(`/api/notifications/${n.id}/read`, { method: "POST" });
          app.navigate(n.link_path);
        } }) : null
      ));
    }
  }

  const deliveries = d.deliveryLog || [];
  const delWrap = el("div", { class: "stack" });
  if (!deliveries.length) {
    delWrap.appendChild(el("p", { class: "text-sm text-muted", text: "No delivery attempts logged yet." }));
  } else {
    for (const dl of deliveries) {
      const cls = dl.state === "delivered" ? "badge-active" : dl.state === "failed" ? "badge-danger" : "badge-warn";
      delWrap.appendChild(el("div", { class: "kv-box row-between" },
        el("div", {},
          el("strong", { text: `${dl.product_name || "Product"} · ${dl.threshold_days}d · ${dl.channel}` }),
          dl.error_message ? el("div", { class: "text-sm text-muted", text: dl.error_message }) : null
        ),
        el("span", { class: `badge ${cls}`, text: dl.state })
      ));
    }
  }

  const outbox = d.outbox || [];
  const outWrap = el("div", { class: "stack" });
  if (!outbox.length) {
    outWrap.appendChild(el("p", { class: "text-sm text-muted", text: "No email or SMS messages generated yet. Click \"Send test Email & SMS\" to preview exact delivery output." }));
  } else {
    for (const o of outbox) {
      outWrap.appendChild(el("div", { class: "kv-box stack", style: "gap:4px" },
        el("div", { class: "row-between" },
          el("strong", { text: `${String(o.channel).toUpperCase()} → ${o.recipient}` }),
          el("span", { class: `badge ${o.delivery_mode === "sent_live" ? "badge-active" : "badge-warn"}`, text: o.delivery_mode === "sent_live" ? "Sent live" : "Sandbox captured" })
        ),
        o.subject ? el("div", { class: "text-sm", style: "font-weight:600", text: o.subject }) : null,
        el("div", { class: "text-sm text-muted", style: "white-space:pre-wrap", text: o.body }),
        o.waLink ? el("a", { href: o.waLink, target: "_blank", rel: "noopener", class: "btn btn-secondary btn-sm", style: "width:fit-content;margin-top:4px", text: "Open in WhatsApp" }) : null
      ));
    }
  }

  wrap.append(
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: "Reminders" }), el("p", { class: "page-sub", text: `In-app: active · Email: ${d.emailConfigured ? "live" : "sandbox"} · SMS: ${d.smsConfigured ? "live" : "sandbox"} · WhatsApp: ${d.whatsappConfigured ? "live" : "sandbox + wa.me"}` })),
      el("div", { class: "row" },
        el("a", { href: "/api/calendar/export.ics", class: "btn btn-secondary btn-sm", text: "Export calendar (.ics)" }),
        el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Send test Email, SMS & WhatsApp", onClick: async () => {
          const r = await api("/api/reminders/send-test", { method: "POST" });
          if (r.ok) {
            toast(`Email: ${r.data.emailMode} · SMS: ${r.data.smsMode} · WhatsApp: ${r.data.whatsappMode}`, "ok");
            app.navigate("/reminders");
          } else toast(r.data.error || "Failed.", "error");
        } }),
        el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Run check now", onClick: async () => {
          const r = await api("/api/reminders/run-now", { method: "POST" });
          if (r.ok) {
            const x = r.data.result || {};
            toast(`Checked: ${x.enqueued || 0} queued, ${x.delivered || 0} delivered, ${x.failed || 0} failed.`, "ok");
            app.navigate("/reminders");
          } else toast(r.data.error || "Forbidden.", "error");
        } }),
        d.unreadCount > 0 ? el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Mark all read", onClick: async () => {
          await api("/api/notifications/read-all", { method: "POST" });
          toast("All notifications marked read.", "ok");
          app.navigate("/reminders");
        } }) : null,
        el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Preferences", onClick: () => app.navigate("/settings") })
      )
    ),
    el("div", { class: "card" }, el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Inbox" })), el("div", { class: "card-body" }, list)),
    el("div", { class: "card" }, el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Email, SMS & WhatsApp Outbox" })), el("div", { class: "card-body" }, outWrap)),
    el("div", { class: "card" }, el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Delivery status log" })), el("div", { class: "card-body" }, delWrap))
  );
  return wrap;
}

export async function renderHousehold(app) {
  const wrap = el("div", {}, loadingCard("Loading household…"));
  const res = await api("/api/household");
  clear(wrap);
  if (!res.ok) {
    wrap.appendChild(el("div", { class: "callout callout-danger", text: res.data.error || "Could not load household." }));
    return wrap;
  }
  const d = res.data.data;

  const invEmail = el("input", { id: "hh-email", type: "email", class: "input", required: true, placeholder: "member@example.com" });
  const invRole = el("select", { id: "hh-role", class: "select" }, el("option", { value: "viewer", text: "Viewer" }), el("option", { value: "editor", text: "Editor" }));
  const invMsg = el("div", {});
  const invForm = el("form", { class: "stack" },
    el("div", { class: "form-grid cols-2" },
      fieldGroup({ id: "hh-email", label: "Invite by email", control: invEmail }),
      fieldGroup({ id: "hh-role", label: "Default role", control: invRole })
    ),
    el("button", { type: "submit", class: "btn btn-primary btn-sm", text: "Create invitation" }),
    invMsg
  );
  invForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const r = await api("/api/household/invitations", { method: "POST", body: { email: invEmail.value.trim(), role: invRole.value } });
    clear(invMsg);
    if (r.ok) {
      invMsg.appendChild(el("div", { class: "callout callout-ok stack" },
        el("span", { text: r.data.deliveryNote || "Invitation created." }),
        r.data.inviteTokenDev ? el("code", { class: "font-mono", text: r.data.inviteTokenDev }) : null
      ));
    } else {
      invMsg.appendChild(el("div", { class: "callout callout-danger", text: r.data.error || "Failed." }));
    }
  });

  const acceptTok = el("input", { id: "hh-acc", class: "input font-mono", placeholder: "Paste one-time invite token" });
  const acceptForm = el("form", { class: "row" },
    el("div", { style: "flex:1;min-width:200px" }, fieldGroup({ id: "hh-acc", label: "Accept an invitation", control: acceptTok })),
    el("button", { type: "submit", class: "btn btn-secondary", style: "margin-top:26px", text: "Accept" })
  );
  acceptForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const r = await api("/api/household/invitations/accept", { method: "POST", body: { token: acceptTok.value.trim() } });
    if (r.ok) { toast("Joined household.", "ok"); app.navigate("/household"); }
    else toast(r.data.error || "Could not accept invitation.", "error");
  });

  wrap.append(
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: "Household" }), el("p", { class: "page-sub", text: "Products remain private until you explicitly share an item and choose which documents to include." }))
    ),
    el("div", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Members" })),
      el("div", { class: "card-body stack" },
        ...(d.members || []).map((m) => el("div", { class: "kv-box row-between" },
          el("div", {}, el("strong", { text: m.full_name || m.email }), el("div", { class: "text-sm text-muted", text: m.email })),
          el("span", { class: "badge badge-neutral", text: m.role })
        ))
      )
    ),
    el("div", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Invite & join" })),
      el("div", { class: "card-body stack-lg" }, invForm, acceptForm)
    ),
    el("div", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Shared with me" })),
      el("div", { class: "card-body stack" },
        (d.sharedWithMe || []).length
          ? d.sharedWithMe.map((p) => el("div", { class: "kv-box row-between" },
              el("div", {}, el("strong", { text: p.name }), el("div", { class: "text-sm text-muted", text: `${p.brand} · ${p.status_label} · ${p.doc_count} file(s) granted` })),
              el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Open", onClick: () => app.navigate(`/products/${p.id}`) })
            ))
          : el("p", { class: "text-sm text-muted", text: "No products have been shared with your account." })
      )
    )
  );
  return wrap;
}

export async function renderTickets(app) {
  const wrap = el("div", {}, loadingCard("Loading tickets…"));
  const [tkRes, prodRes] = await Promise.all([api("/api/tickets"), api("/api/products")]);
  clear(wrap);

  const products = prodRes.ok ? (prodRes.data.products || []) : [];
  const tickets = tkRes.ok ? (tkRes.data.tickets || []) : [];

  const subj = el("input", { id: "tk-subj", class: "input", required: true, placeholder: "Brief summary" });
  const cat = el("select", { id: "tk-cat", class: "select" }, ...["Warranty Claim", "Document Upload", "Reminders", "Sharing", "Account"].map((c) => el("option", { value: c, text: c })));
  const pri = el("select", { id: "tk-pri", class: "select" }, ...["low", "medium", "high", "critical"].map((p) => el("option", { value: p, text: p, selected: p === "medium" })));
  const prodSel = el("select", { id: "tk-prod", class: "select" },
    el("option", { value: "", text: "No linked product (optional)" }),
    ...products.map((p) => el("option", { value: p.id, text: `${p.name} (${p.brand})` }))
  );
  const desc = el("textarea", { id: "tk-desc", class: "textarea", required: true, placeholder: "Describe what you need help with…" });

  const form = el("form", { class: "card" },
    el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Create support ticket" })),
    el("div", { class: "card-body stack" },
      el("div", { class: "form-grid cols-2" },
        fieldGroup({ id: "tk-cat", label: "Category", control: cat }),
        fieldGroup({ id: "tk-pri", label: "Priority", control: pri }),
        fieldGroup({ id: "tk-prod", label: "Linked product", control: prodSel }),
        fieldGroup({ id: "tk-subj", label: "Subject *", control: subj })
      ),
      fieldGroup({ id: "tk-desc", label: "Description *", control: desc }),
      el("button", { type: "submit", class: "btn btn-primary btn-sm", text: "Submit ticket" })
    )
  );
  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    const r = await api("/api/tickets", {
      method: "POST",
      body: { category: cat.value, priority: pri.value, productId: prodSel.value || null, subject: subj.value.trim(), description: desc.value.trim() },
    });
    if (r.ok) { toast(`Ticket ${r.data.ticket.ticket_code} created.`, "ok"); app.navigate("/help/tickets"); }
    else toast(r.data.error || "Could not create ticket.", "error");
  });

  const list = el("div", { class: "stack" });
  if (!tickets.length) {
    list.appendChild(el("p", { class: "text-muted text-sm", text: "No support tickets yet." }));
  } else {
    for (const t of tickets) {
      const replyBox = el("div", { class: "stack mt-2", style: "display:none" });
      const toggleBtn = el("button", {
        type: "button", class: "btn btn-secondary btn-sm", text: "View thread",
        onClick: async () => {
          if (replyBox.style.display === "flex") { replyBox.style.display = "none"; return; }
          const det = await api(`/api/tickets/${t.id}`);
          clear(replyBox);
          if (det.ok) {
            (det.data.ticket.messages || []).forEach((m) => replyBox.appendChild(
              el("div", { class: "evidence-box" },
                el("strong", { text: `${m.author_role === "staff" ? "Support" : "You"}: ` }),
                el("span", { text: m.body })
              )
            ));
            const rInput = el("input", { class: "input", placeholder: "Write a reply…" });
            replyBox.appendChild(el("form", { class: "row", onSubmit: async (ev) => {
              ev.preventDefault();
              if (!rInput.value.trim()) return;
              const rr = await api(`/api/tickets/${t.id}/messages`, { method: "POST", body: { body: rInput.value.trim() } });
              if (rr.ok) { toast("Reply sent.", "ok"); app.navigate("/help/tickets"); }
            } }, el("div", { style: "flex:1" }, rInput), el("button", { type: "submit", class: "btn btn-primary btn-sm", text: "Send" })));
            replyBox.style.display = "flex";
          }
        },
      });
      list.appendChild(el("div", { class: "kv-box stack" },
        el("div", { class: "row-between" },
          el("div", {},
            el("span", { class: "font-mono text-muted", text: `${t.ticket_code} ` }),
            el("strong", { text: t.subject })
          ),
          el("div", { class: "row" },
            el("span", { class: `badge ${t.status === "resolved" ? "badge-active" : "badge-warn"}`, text: t.status }),
            el("span", { class: "badge badge-neutral", text: t.priority })
          )
        ),
        el("div", { class: "text-sm text-muted", text: `${t.category}${t.product_name ? ` · Product: ${t.product_name}` : ""}` }),
        el("div", { class: "row" },
          toggleBtn,
          el("button", {
            type: "button", class: "btn btn-secondary btn-sm",
            text: t.status === "resolved" ? "Reopen" : "Mark resolved",
            onClick: async () => {
              const nextSt = t.status === "resolved" ? "reopened" : "resolved";
              const r = await api(`/api/tickets/${t.id}/status`, { method: "PATCH", body: { status: nextSt } });
              if (r.ok) { toast(`Ticket ${nextSt}.`, "ok"); app.navigate("/help/tickets"); }
            },
          })
        ),
        replyBox
      ));
    }
  }

  wrap.append(
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: "Support Tickets" }), el("p", { class: "page-sub", text: "Your requests keep their linked product association and full reply history." })),
      el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Help FAQs", onClick: () => app.navigate("/help") })
    ),
    form,
    el("div", { class: "card" }, el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Your tickets" })), el("div", { class: "card-body" }, list))
  );
  return wrap;
}

export async function renderSettings(app) {
  await app.refreshMe();
  const u = app.user;
  const prefs = u.preferences || {};

  const fullName = el("input", { id: "st-name", class: "input", value: u.fullName || "" });
  const emailIn = el("input", { id: "st-email", type: "email", class: "input", value: u.email || "" });
  const phone = el("input", { id: "st-phone", type: "tel", class: "input", value: u.phone || "", placeholder: "+919876543210" });
  const regionSel = el("select", { id: "st-region", class: "select" },
    ...["IN", "US", "GB", "AE", "SG", "EU"].map((c) => el("option", { value: c, text: c, selected: u.region === c }))
  );
  const tz = el("select", { id: "st-tz", class: "select" },
    ...["Asia/Kolkata", "UTC", "Asia/Dubai", "Asia/Singapore", "Europe/London", "America/New_York", "America/Los_Angeles"]
      .map((z) => el("option", { value: z, text: z, selected: u.timezone === z }))
  );
  const currency = el("select", { id: "st-cur", class: "select" },
    ...["INR", "USD", "GBP", "EUR", "SGD", "AED"].map((c) => el("option", { value: c, text: c, selected: u.currency === c }))
  );
  const themeSel = el("select", { id: "st-theme", class: "select" },
    el("option", { value: "light", text: "Light theme", selected: u.theme === "light" }),
    el("option", { value: "dark", text: "Dark navy theme", selected: u.theme === "dark" })
  );
  const profStatus = el("div", {});
  const profBtn = el("button", { type: "submit", class: "btn btn-primary btn-sm", text: "Save profile" });

  const profForm = el("form", { class: "card" },
    el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Profile & locale" }), el("span", { class: `badge ${u.emailVerified ? "badge-active" : "badge-warn"}`, text: u.emailVerified ? "Email verified" : "Email unverified" })),
    el("div", { class: "card-body stack" },
      el("div", { class: "form-grid cols-2" },
        fieldGroup({ id: "st-name", label: "Full name", control: fullName }),
        fieldGroup({ id: "st-email", label: "Email address", hint: "Changing email requires re-verification before email alerts resume.", control: emailIn }),
        fieldGroup({ id: "st-phone", label: "Phone / WhatsApp number", hint: "Include country code, e.g. +919876543210.", control: phone }),
        fieldGroup({ id: "st-region", label: "Region", control: regionSel }),
        fieldGroup({ id: "st-tz", label: "Timezone", control: tz }),
        fieldGroup({ id: "st-cur", label: "Currency", control: currency }),
        fieldGroup({ id: "st-theme", label: "Appearance", control: themeSel })
      ),
      el("div", { class: "row" }, profBtn),
      profStatus
    )
  );
  profForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    profBtn.disabled = true;
    clear(profStatus);
    const r = await api("/api/settings/profile", {
      method: "PATCH",
      body: {
        fullName: fullName.value.trim(),
        email: emailIn.value.trim(),
        phone: phone.value.trim() || null,
        region: regionSel.value,
        timezone: tz.value,
        currency: currency.value,
        theme: themeSel.value,
      },
    });
    profBtn.disabled = false;
    if (r.ok) {
      app.user = r.data.user;
      app.applyTheme(app.user.theme);
      fullName.value = app.user.fullName || "";
      emailIn.value = app.user.email || "";
      phone.value = app.user.phone || "";
      const timeStr = new Date().toLocaleTimeString("en-IN");
      profStatus.appendChild(el("div", { class: "callout callout-ok stack", style: "margin:0" },
        el("span", { text: `Saved to database at ${timeStr}. Stored phone: ${app.user.phone || "none"} · Email: ${app.user.email}` }),
        r.data.verificationTokenDev ? el("code", { class: "font-mono", text: `Verify updated email with token: ${r.data.verificationTokenDev}` }) : null
      ));
      toast("Profile saved to database.", "ok");
    } else {
      profStatus.appendChild(el("div", { class: "callout callout-danger", style: "margin:0", text: r.data.error || "Could not save profile." }));
      toast(r.data.error || "Failed.", "error");
    }
  });

  const chk = (label, checked, disabled = false) => {
    const input = el("input", { type: "checkbox", checked, disabled });
    return { input, node: el("label", { class: "check-row" }, input, el("span", { class: "text-sm", text: label })) };
  };
  const inApp = chk("In-app expiry reminders", prefs.inAppEnabled !== false);
  const emailCh = chk(`Email reminders (${u.emailVerified ? "email verified" : "verify email first"})`, Boolean(prefs.emailEnabled), !u.emailVerified);
  const smsCh = chk(`SMS reminders (${app.meta?.smsConfigured ? "live carrier" : "local sandbox outbox until Twilio/MSG91 configured"})`, Boolean(prefs.smsEnabled));
  const waCh = chk(`WhatsApp reminders (${app.meta?.whatsappConfigured ? "live Cloud API" : "local sandbox outbox + wa.me link until Meta token configured"})`, Boolean(prefs.whatsappEnabled));
  const t30 = chk("30 days before expiry", prefs.threshold30 !== false);
  const t14 = chk("14 days before expiry", prefs.threshold14 !== false);
  const t7 = chk("7 days before expiry", prefs.threshold7 !== false);
  const t1 = chk("1 day before expiry", prefs.threshold1 !== false);
  const aiExt = chk("Allow optional OpenLLM invoice structuring", Boolean(prefs.aiExtractionConsent));
  const aiChat = chk("Allow optional OpenLLM warranty chat assistant", Boolean(prefs.aiChatConsent));

  const prefForm = el("form", { class: "card" },
    el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Reminders & consents" })),
    el("div", { class: "card-body stack" },
      inApp.node, emailCh.node, smsCh.node, waCh.node,
      el("p", { class: "text-sm text-muted", text: "Live Email needs RESEND_API_KEY; live SMS needs Twilio/MSG91 credentials; live WhatsApp needs Meta Cloud API credentials in .env. Save your +91 phone number above for SMS & WhatsApp." }),
      el("div", { class: "form-grid cols-2" }, t30.node, t14.node, t7.node, t1.node),
      aiExt.node, aiChat.node,
      el("button", { type: "submit", class: "btn btn-primary btn-sm", text: "Save preferences" })
    )
  );
  prefForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const r = await api("/api/settings/preferences", {
      method: "PATCH",
      body: {
        inAppEnabled: inApp.input.checked, emailEnabled: emailCh.input.checked, smsEnabled: smsCh.input.checked, whatsappEnabled: waCh.input.checked,
        threshold30: t30.input.checked, threshold14: t14.input.checked, threshold7: t7.input.checked, threshold1: t1.input.checked,
        aiExtractionConsent: aiExt.input.checked, aiChatConsent: aiChat.input.checked,
      },
    });
    if (r.ok) { app.user = r.data.user; toast("Preferences saved.", "ok"); }
    else toast(r.data.error || "Failed.", "error");
  });

  // MFA enrollment card
  const mfaArea = el("div", { class: "stack" });
  const enrollBtn = el("button", { type: "button", class: "btn btn-secondary btn-sm", text: u.mfaEnabled ? "Re-enroll TOTP MFA" : "Set up TOTP MFA" });
  enrollBtn.addEventListener("click", async () => {
    const r = await api("/api/auth/mfa/enroll", { method: "POST" });
    if (!r.ok) { toast(r.data.error || "Failed.", "error"); return; }
    clear(mfaArea);
    const codeIn = el("input", { id: "mfa-confirm", class: "input font-mono", placeholder: "Enter 6-digit code" });
    mfaArea.append(
      el("div", { class: "evidence-box stack" },
        el("strong", { text: "Add this secret key to your authenticator app:" }),
        el("code", { class: "font-mono", text: r.data.secret })
      ),
      el("form", { class: "row", onSubmit: async (ev) => {
        ev.preventDefault();
        const cf = await api("/api/auth/mfa/confirm", { method: "POST", body: { code: codeIn.value.trim() } });
        if (cf.ok) {
          app.mfaVerified = true;
          clear(mfaArea);
          mfaArea.appendChild(el("div", { class: "callout callout-ok stack" },
            el("strong", { text: "MFA enabled. Save these single-use recovery codes:" }),
            el("code", { class: "font-mono", text: (cf.data.recoveryCodes || []).join("  ") })
          ));
          await app.refreshMe();
        } else toast(cf.data.error || "Invalid code.", "error");
      } }, codeIn, el("button", { type: "submit", class: "btn btn-primary btn-sm", text: "Confirm MFA" }))
    );
  });

  // Delete account card (with password reauthentication)
  const delPass = el("input", { id: "del-pass", type: "password", class: "input", placeholder: "Confirm current password" });
  const delBtn = el("button", { type: "button", class: "btn btn-danger btn-sm", text: "Permanently delete account" });
  delBtn.addEventListener("click", () => confirmDialog({
    title: "Delete account permanently?",
    message: "This deletes your profile, products, warranty dates, tickets, and all uploaded document bytes.",
    confirmLabel: "Delete everything",
    danger: true,
    onConfirm: async () => {
      const r = await api("/api/account/delete", { method: "POST", body: { password: delPass.value } });
      if (r.ok) { app.user = null; toast("Account deleted.", "ok"); app.navigate("/"); }
      else toast(r.data.error || "Password verification failed.", "error");
    },
  }));

  return el("div", {},
    el("div", { class: "page-head" }, el("div", {}, el("h1", { class: "page-title", text: "Settings" }), el("p", { class: "page-sub", text: u.email }))),
    profForm,
    prefForm,
    el("div", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Security & MFA" }), el("span", { class: `badge ${u.mfaEnabled ? "badge-active" : "badge-neutral"}`, text: u.mfaEnabled ? "MFA enabled" : "MFA off" })),
      el("div", { class: "card-body stack" }, enrollBtn, mfaArea)
    ),
    el("div", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Data export & deletion" })),
      el("div", { class: "card-body stack" },
        el("a", { href: "/api/account/export", class: "btn btn-secondary btn-sm", style: "width:fit-content", text: "Download JSON export" }),
        el("div", { class: "row mt-2" }, fieldGroup({ id: "del-pass", label: "Re-authenticate to delete account", control: delPass }), delBtn)
      )
    )
  );
}

export async function renderOps(app) {
  const wrap = el("div", {}, loadingCard("Loading aggregate operations metrics…"));
  const [res, dbRes] = await Promise.all([api("/api/ops/summary?days=30"), api("/api/db/stats")]);
  clear(wrap);
  if (!res.ok) {
    const enrolled = Boolean(app.user?.mfaEnabled);
    const isOp = Boolean(app.user?.isOperator);
    wrap.append(
      el("div", { class: "page-head" },
        el("div", {},
          el("h1", { class: "page-title", text: "Operations Console" }),
          el("p", { class: "page-sub", text: "Restricted aggregate telemetry for founders & operators (MFA protected)." })
        )
      ),
      el("div", { class: "callout callout-warn stack" },
        el("strong", { text: "Operations access restricted (MFA protected)" }),
        el("span", { text: res.data.error || "Operator + MFA verification required." }),
        !isOp ? el("span", { class: "text-sm", text: "For security, the public demo account is kept non-operator in production so nobody can inspect other users' support tickets. On your own deployment, add your founder email to OPS_ALLOWED_EMAILS and enroll TOTP MFA in Settings." }) : null,
        el("div", { class: "row", style: "gap:8px;flex-wrap:wrap" },
          enrolled
            ? el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Verify 6-digit MFA code", onClick: () => app.navigate("/mfa?next=/ops") })
            : el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Set up TOTP MFA in Settings", onClick: () => app.navigate("/settings") }),
          el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Open Integrations", onClick: () => app.navigate("/integrations") })
        )
      ),
      el("div", { class: "card mt-3" },
        el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Metrics monitored (aggregate only)" })),
        el("div", { class: "card-body kv-grid" },
          el("div", { class: "kv-box" }, el("div", { class: "kv-label", text: "Activation" }), el("div", { class: "kv-val", text: "Sign-ups, 1st & 2nd product rates" })),
          el("div", { class: "kv-box" }, el("div", { class: "kv-label", text: "Scanning" }), el("div", { class: "kv-val", text: "Scans reviewed & field corrections" })),
          el("div", { class: "kv-box" }, el("div", { class: "kv-label", text: "Reminders" }), el("div", { class: "kv-val", text: "Delivered, accepted & failed rates" })),
          el("div", { class: "kv-box" }, el("div", { class: "kv-label", text: "AI & Support" }), el("div", { class: "kv-val", text: "Est. LLM cost, unresolved tickets, DB rows" }))
        )
      )
    );
    return wrap;
  }
  const d = res.data;
  const m = d.metrics;
  const fmtRate = (r) => r.percent == null ? `— (${r.numerator}/${r.denominator})` : `${r.percent}% (${r.numerator}/${r.denominator})`;
  const dbTables = dbRes.ok ? Object.entries(dbRes.data.tables || {}) : [];

  wrap.append(
    el("div", { class: "page-head" }, el("div", {}, el("h1", { class: "page-title", text: "Operations Console" }), el("p", { class: "page-sub", text: d.reportingPeriod }))),
    el("div", { class: "callout callout-info", text: d.privacyNote }),
    el("div", { class: "stats-grid" },
      box("Sign-ups", String(m.signups), d.reportingPeriod),
      box("First product rate", fmtRate(m.firstProductRate), "First product / sign-ups"),
      box("Second product rate", fmtRate(m.secondProductRate), "Second / first product users"),
      box("Scans reviewed", String(m.scansReviewed), `${m.fieldCorrections} field correction(s)`),
      box("Invoices retrieved", String(m.invoicesRetrieved), d.reportingPeriod),
      box("Reminders delivered", String(m.remindersDelivered), `${m.remindersAccepted} accepted · ${m.remindersFailed} failed`),
      box("Unresolved tickets", String(m.unresolvedTickets), "Current queue"),
      box("Est. AI cost (USD)", `$${m.aiEstimatedCostUsd}`, `${m.aiNonOkCalls} unavailable/error calls`)
    ),
    dbTables.length ? el("div", { class: "card mt-3" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: `Database storage (${dbRes.data.engine})` })),
      el("div", { class: "card-body kv-grid" },
        ...dbTables.map(([tbl, cnt]) => el("div", { class: "kv-box" }, el("div", { class: "kv-label", text: tbl }), el("div", { class: "kv-val", text: `${cnt} row(s)` })))
      )
    ) : null
  );
  return wrap;
}

function box(l, v, s) {
  return el("div", { class: "stat-tile", style: "cursor:default" },
    el("span", { class: "stat-label", text: l }),
    el("span", { class: "stat-value", style: "font-size:1.35rem", text: v }),
    el("span", { class: "stat-meta", text: s })
  );
}
