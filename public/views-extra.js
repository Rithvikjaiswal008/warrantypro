import { el, clear, fieldGroup, statusBadge, toast, loadingCard, openModal } from "./ui.js";
import { icon } from "./icons.js";
import { api } from "./api.js";
import { formatEnIn, formatMoneyMinor, todayInZone } from "./dates.js";

const SVG_NS = "http://www.w3.org/2000/svg";

function buildDonutSvg(segments) {
  const total = segments.reduce((a, s) => a + s.value, 0);
  const r = 46, cx = 64, cy = 64;
  const svg = document.createElementNS(SVG_NS, "svg");
  svg.setAttribute("viewBox", "0 0 128 128");
  svg.setAttribute("width", "148");
  svg.setAttribute("height", "148");
  svg.setAttribute("role", "img");
  svg.setAttribute("aria-label", "Warranty status distribution chart");

  const track = document.createElementNS(SVG_NS, "circle");
  track.setAttribute("cx", String(cx)); track.setAttribute("cy", String(cy)); track.setAttribute("r", String(r));
  track.setAttribute("fill", "none"); track.setAttribute("stroke", "var(--surface-2)"); track.setAttribute("stroke-width", "16");
  svg.appendChild(track);

  const nonZero = segments.filter((s) => s.value > 0);
  if (total > 0 && nonZero.length === 1) {
    const full = document.createElementNS(SVG_NS, "circle");
    full.setAttribute("cx", String(cx)); full.setAttribute("cy", String(cy)); full.setAttribute("r", String(r));
    full.setAttribute("fill", "none"); full.setAttribute("stroke", nonZero[0].color); full.setAttribute("stroke-width", "16");
    svg.appendChild(full);
  } else if (total > 0) {
    let angle = -Math.PI / 2;
    for (const seg of nonZero) {
      const slice = (seg.value / total) * Math.PI * 2;
      const endAngle = angle + slice;
      const x1 = cx + r * Math.cos(angle);
      const y1 = cy + r * Math.sin(angle);
      const x2 = cx + r * Math.cos(endAngle);
      const y2 = cy + r * Math.sin(endAngle);
      const largeArc = slice > Math.PI ? 1 : 0;
      const p = document.createElementNS(SVG_NS, "path");
      p.setAttribute("d", `M ${x1.toFixed(3)} ${y1.toFixed(3)} A ${r} ${r} 0 ${largeArc} 1 ${x2.toFixed(3)} ${y2.toFixed(3)}`);
      p.setAttribute("fill", "none");
      p.setAttribute("stroke", seg.color);
      p.setAttribute("stroke-width", "16");
      svg.appendChild(p);
      angle = endAngle;
    }
  }

  const txt = document.createElementNS(SVG_NS, "text");
  txt.setAttribute("x", String(cx)); txt.setAttribute("y", String(cy + 7));
  txt.setAttribute("text-anchor", "middle"); txt.setAttribute("fill", "var(--text)");
  txt.setAttribute("font-size", "22"); txt.setAttribute("font-weight", "700");
  txt.textContent = String(total);
  svg.appendChild(txt);
  return svg;
}

export async function renderInsights(app) {
  const wrap = el("div", {}, loadingCard("Computing insights from your real records…"));
  const res = await api("/api/insights");
  clear(wrap);
  if (!res.ok) {
    wrap.appendChild(el("div", { class: "callout callout-danger", text: res.data.error || "Could not load insights." }));
    return wrap;
  }
  const d = res.data.data;
  const st = d.byStatus || {};
  const expiring = (st.expiring || 0) + (st.expires_today || 0);
  const segs = [
    { label: "Active", value: st.active || 0, color: "#15803D" },
    { label: "Expiring / Today", value: expiring, color: "#C27400" },
    { label: "Expired", value: st.expired || 0, color: "#B91C1C" },
    { label: "Unknown / Review", value: st.unknown || 0, color: "#475569" },
  ];

  const catEntries = Object.entries(d.byCategory || {}).sort((a, b) => b[1] - a[1]);
  const maxCat = Math.max(1, ...catEntries.map((x) => x[1]));

  // Live AI action plan area
  const aiOut = el("div", { class: "stack mt-2" });
  const aiBtn = el("button", { type: "button", class: "btn btn-primary btn-sm" }, icon("messageCircle", 18), "Generate AI Action Plan");
  aiBtn.addEventListener("click", async () => {
    aiBtn.disabled = true;
    clear(aiOut);
    aiOut.appendChild(el("p", { class: "text-sm text-muted", text: "Asking WarrantyPro AI using your real product dates…" }));
    const r = await api("/api/ai/insights-brief", { method: "POST" });
    aiBtn.disabled = false;
    clear(aiOut);
    const payload = r.data || {};
    if (payload.aiUsed) {
      aiOut.appendChild(el("div", { class: "kv-box stack" },
        el("span", { class: "badge badge-info", text: `Live AI Summary · ${payload.model || "openllm"}` }),
        el("p", { style: "white-space:pre-wrap;line-height:1.6", text: payload.message })
      ));
    } else {
      aiOut.appendChild(el("div", { class: "callout callout-warn stack" },
        el("strong", { text: payload.status === "ai_unavailable" ? "AI unavailable" : "AI notice" }),
        el("span", { text: payload.message || "Enable AI consent in Settings." }),
        payload.fallbackLookup ? el("p", { class: "text-sm", text: payload.fallbackLookup }) : null
      ));
    }
    if (Array.isArray(payload.citations) && payload.citations.length) {
      aiOut.appendChild(el("div", { class: "row" },
        ...payload.citations.map((c) => el("button", { type: "button", class: "btn btn-secondary btn-sm", text: c.label, onClick: () => app.navigate(c.path) }))
      ));
    }
  });

  wrap.append(
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: "Insights" }), el("p", { class: "page-sub", text: "Traceable counts, recorded spend, and upcoming deadlines — zero fabricated scores or predictions." })),
      aiBtn
    ),
    el("div", { class: "stats-grid" },
      metricTile("Total products", String(d.totalProducts), `${st.active || 0} active`),
      metricTile("Recorded purchase value", d.totalPurchaseFormatted || "₹0", "Sum of saved prices"),
      metricTile("Recorded repair spend", d.totalServiceFormatted || "₹0", "From service history"),
      metricTile("Missing invoices", String(d.missingDocuments), "Upload proof of purchase")
    ),
    aiOut,
    el("div", { class: "grid-2 mt-3" },
      el("section", { class: "card" },
        el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Coverage status" })),
        el("div", { class: "card-body row", style: "gap:24px;align-items:center" },
          buildDonutSvg(segs),
          el("div", { class: "stack", style: "flex:1;min-width:160px" },
            ...segs.map((s) => el("div", { class: "row-between text-sm" },
              el("span", { class: "row" },
                el("span", { style: `width:12px;height:12px;border-radius:3px;background:${s.color};display:inline-block` }),
                s.label
              ),
              el("strong", { text: String(s.value) })
            ))
          )
        )
      ),
      el("section", { class: "card" },
        el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "By category" })),
        el("div", { class: "card-body stack" },
          catEntries.length ? catEntries.map(([cat, count]) => el("div", { class: "stack", style: "gap:4px" },
            el("div", { class: "row-between text-sm" }, el("span", { text: cat }), el("strong", { text: String(count) })),
            el("div", { class: "progress" }, el("div", { style: `width:${Math.round((count / maxCat) * 100)}%` }))
          )) : el("p", { class: "text-sm text-muted", text: "Add products to see category breakdown." })
        )
      )
    ),
    el("section", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Upcoming renewals (next 90 days)" })),
      el("div", { class: "card-body stack" },
        (d.upcoming90 || []).length
          ? d.upcoming90.map((u) => el("div", { class: "kv-box row-between" },
              el("div", {},
                el("strong", { text: u.name }),
                el("div", { class: "text-sm text-muted", text: `${u.brand} · Ends ${u.formattedEnd} · ${u.daysRemaining} day(s) left` })
              ),
              el("div", { class: "row" },
                statusBadge(u.status, u.statusLabel),
                el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Open", onClick: () => app.navigate(`/products/${u.id}`) })
              )
            ))
          : el("p", { class: "text-sm text-muted", text: "No warranties expiring in the next 90 days." })
      )
    )
  );
  return wrap;
}

function metricTile(l, v, s) {
  return el("div", { class: "stat-tile", style: "cursor:default" },
    el("span", { class: "stat-label", text: l }),
    el("span", { class: "stat-value", style: "font-size:1.5rem", text: v }),
    el("span", { class: "stat-meta", text: s })
  );
}

export async function renderServiceCenters(app) {
  const wrap = el("div", {}, loadingCard("Loading service centres…"));
  const res = await api("/api/partners/service-centers");
  clear(wrap);
  const centers = res.ok ? (res.data.centers || []) : [];
  const sandbox = res.data?.sandboxMode;

  const qInput = el("input", { type: "search", class: "input", style: "max-width:260px", placeholder: "Search brand or area…" });
  const brSel = el("select", { class: "select", style: "width:auto" },
    el("option", { value: "", text: "All brands" }),
    ...[...new Set(centers.map((c) => c.brand))].map((b) => el("option", { value: b, text: b }))
  );
  const grid = el("div", { class: "grid-2" });

  function draw() {
    clear(grid);
    const q = qInput.value.trim().toLowerCase();
    const br = brSel.value;
    const filtered = centers.filter((c) => (!br || c.brand === br) && (!q || `${c.name} ${c.brand} ${c.address} ${c.city}`.toLowerCase().includes(q)));
    if (!filtered.length) {
      grid.appendChild(el("p", { class: "text-muted", text: "No service centres match your filter." }));
      return;
    }
    for (const c of filtered) {
      grid.appendChild(el("article", { class: "card", style: "margin-bottom:0" },
        el("div", { class: "card-body stack" },
          el("div", { class: "row-between" },
            el("span", { class: "badge badge-info", text: c.brand }),
            c.is_sandbox_fixture ? el("span", { class: "badge badge-warn", text: "Demo / verify first" }) : el("span", { class: "badge badge-active", text: "Verified" })
          ),
          el("h2", { style: "font-size:1.05rem;font-weight:700", text: c.name }),
          el("p", { class: "text-sm text-muted", text: c.address }),
          el("p", { class: "text-sm text-muted", text: `Last checked: ${formatEnIn((c.last_checked_at || "").slice(0, 10))}` }),
          el("div", { class: "row mt-2" },
            c.phone ? el("a", { href: `tel:${c.phone}`, class: "btn btn-secondary btn-sm", text: "Call" }) : null,
            c.directions_url ? el("a", { href: c.directions_url, target: "_blank", rel: "noopener", class: "btn btn-secondary btn-sm", text: "Directions" }) : null,
            el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Book slot", onClick: () => app.navigate(`/booking?center=${encodeURIComponent(c.id)}`) })
          )
        )
      ));
    }
  }
  qInput.addEventListener("input", draw);
  brSel.addEventListener("change", draw);
  draw();

  wrap.append(
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: "Service Centres" }), el("p", { class: "page-sub", text: "Find brand support centres with direct phone, map directions, and source links." }))
    ),
    sandbox ? el("div", { class: "callout callout-warn", text: "Sandbox directory active for local testing. Always verify phone numbers and operating hours with the brand's official support page before visiting." }) : null,
    el("div", { class: "card" }, el("div", { class: "toolbar" }, qInput, brSel)),
    grid
  );
  return wrap;
}

export async function renderBooking(app, params) {
  const wrap = el("div", {}, loadingCard("Loading booking form…"));
  const [prodRes, scRes, bkRes] = await Promise.all([api("/api/products"), api("/api/partners/service-centers"), api("/api/partners/bookings")]);
  clear(wrap);
  const products = prodRes.ok ? (prodRes.data.products || []) : [];
  const centers = scRes.ok ? (scRes.data.centers || []) : [];
  const bookings = bkRes.ok ? (bkRes.data.bookings || []) : [];

  const prodSel = el("select", { id: "bk-prod", class: "select", required: true },
    el("option", { value: "", text: "Choose product…" }),
    ...products.map((p) => el("option", { value: p.id, text: `${p.name} (${p.status_label})`, selected: params.get("product") === p.id }))
  );
  const ctrSel = el("select", { id: "bk-ctr", class: "select", required: true },
    ...centers.map((c) => el("option", { value: c.id, text: c.name, selected: params.get("center") === c.id }))
  );
  const dtInput = el("input", { id: "bk-date", type: "date", class: "input", value: todayInZone(app.user?.timezone || "Asia/Kolkata"), required: true });
  const issue = el("textarea", { id: "bk-issue", class: "textarea", required: true, placeholder: "Describe the issue clearly for the technician…" });
  const SLOTS = ["09:00", "10:00", "11:00", "12:00", "14:00", "15:00", "16:00", "17:00"];
  let pickedSlot = null;
  const slotBar = el("div", { class: "pill-bar" });

  async function refreshSlots() {
    clear(slotBar);
    pickedSlot = null;
    if (!ctrSel.value || !dtInput.value) return;
    const r = await api(`/api/partners/slots?centerId=${encodeURIComponent(ctrSel.value)}&date=${encodeURIComponent(dtInput.value)}`);
    const taken = new Set((r.ok ? r.data.booked || [] : []).map((x) => x.requested_slot));
    for (const s of SLOTS) {
      const isTaken = taken.has(s);
      const b = el("button", {
        type: "button", class: "pill", disabled: isTaken, "aria-pressed": "false",
        text: isTaken ? `${s} (taken)` : s,
        onClick: () => {
          pickedSlot = s;
          slotBar.querySelectorAll(".pill").forEach((p) => { p.classList.remove("active"); p.setAttribute("aria-pressed", "false"); });
          b.classList.add("active"); b.setAttribute("aria-pressed", "true");
        },
      });
      slotBar.appendChild(b);
    }
  }
  ctrSel.addEventListener("change", refreshSlots);
  dtInput.addEventListener("change", refreshSlots);
  await refreshSlots();

  const form = el("form", { class: "card" },
    el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Request a repair slot" })),
    el("div", { class: "card-body stack" },
      el("div", { class: "form-grid cols-2" },
        fieldGroup({ id: "bk-prod", label: "1. Product *", control: prodSel }),
        fieldGroup({ id: "bk-ctr", label: "2. Service centre *", control: ctrSel }),
        fieldGroup({ id: "bk-date", label: "3. Preferred date *", control: dtInput })
      ),
      el("div", { class: "field" }, el("label", { text: "4. Choose time slot (double-booking protected)" }), slotBar),
      fieldGroup({ id: "bk-issue", label: "5. Issue description *", control: issue }),
      el("button", { type: "submit", class: "btn btn-primary", style: "width:fit-content", text: "Submit booking request" })
    )
  );
  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!pickedSlot) { toast("Pick an available time slot.", "warn"); return; }
    const r = await api("/api/partners/bookings", {
      method: "POST",
      body: { productId: prodSel.value, serviceCenterId: ctrSel.value, requestedDate: dtInput.value, requestedSlot: pickedSlot, issue: issue.value.trim() },
    });
    if (r.ok) { toast("Request saved as Pending partner confirmation.", "ok"); app.navigate("/booking"); }
    else toast(r.data.error || "Could not submit booking.", "error");
  });

  wrap.append(
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: "Book Repair" }), el("p", { class: "page-sub", text: "Requests remain pending until a real partner confirms the appointment and returns a reference." }))
    ),
    el("div", { class: "callout callout-warn", text: "Sandbox mode: no external service centre receives this request. Slots are persisted in your database with double-booking prevention." }),
    form,
    el("div", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: `Your booking requests (${bookings.length})` })),
      el("div", { class: "card-body stack" },
        bookings.length ? bookings.map((b) => el("div", { class: "kv-box row-between" },
          el("div", {},
            el("strong", { text: `${b.product_name} · ${b.center_name}` }),
            el("div", { class: "text-sm text-muted", text: `${formatEnIn(b.requested_date)} at ${b.requested_slot} · ${b.issue}` })
          ),
          el("span", { class: "badge badge-warn", text: b.status === "pending_partner" ? "Pending partner" : b.status })
        )) : el("p", { class: "text-sm text-muted", text: "No repair requests yet." })
      )
    )
  );
  return wrap;
}

export async function renderExtensions(app) {
  const wrap = el("div", {}, loadingCard("Loading warranty extension options…"));
  const [prodRes, ordRes] = await Promise.all([api("/api/products"), api("/api/partners/extensions")]);
  clear(wrap);
  const products = (prodRes.ok ? (prodRes.data.products || []) : []).filter((p) => p.status !== "future");
  const orders = ordRes.ok ? (ordRes.data.orders || []) : [];

  const plans = [
    { code: "EXT_1Y", label: "1 Year Plan", months: 12, amountMinor: 129900, note: "Illustrative sandbox quote — parts & labour" },
    { code: "EXT_2Y", label: "2 Year Plan", months: 24, amountMinor: 219900, note: "Illustrative sandbox quote — extended coverage" },
    { code: "EXT_3Y", label: "3 Year Plan", months: 36, amountMinor: 299900, note: "Illustrative sandbox quote — comprehensive" },
  ];

  const cards = products.slice(0, 6).map((p, idx) => {
    const pl = plans[idx % plans.length];
    const eligCb = el("input", { type: "checkbox" });
    const termsCb = el("input", { type: "checkbox" });
    return el("div", { class: "card" }, el("div", { class: "card-body stack" },
      el("div", { class: "row-between" },
        el("div", {},
          el("strong", { text: p.name }),
          el("div", { class: "text-sm text-muted", text: `${p.brand} · Ends ${p.formatted_end} (${p.countdown_text})` })
        ),
        statusBadge(p.status, p.status_label)
      ),
      el("div", { class: "kv-box row-between" },
        el("div", {}, el("strong", { text: pl.label }), el("div", { class: "text-sm text-muted", text: pl.note })),
        el("strong", { style: "font-size:1.25rem", text: formatMoneyMinor(pl.amountMinor, "INR") })
      ),
      el("label", { class: "check-row" }, eligCb, el("span", { class: "text-sm", text: "I confirm device eligibility check (sandbox)" })),
      el("label", { class: "check-row" }, termsCb, el("span", { class: "text-sm", text: "I acknowledge this creates an UNPAID sandbox order only (no real policy issued)" })),
      el("button", {
        type: "button", class: "btn btn-primary btn-sm", style: "width:fit-content", text: "Create sandbox extension order",
        onClick: async () => {
          const r = await api("/api/partners/extensions", {
            method: "POST",
            body: { productId: p.id, providerName: "Sandbox Protect India", planCode: pl.code, durationMonths: pl.months, amountMinor: pl.amountMinor, eligibilityChecked: eligCb.checked, termsAccepted: termsCb.checked },
          });
          if (r.ok) { toast("Sandbox order created (coverage NOT active until paid & issued).", "ok"); app.navigate("/extensions"); }
          else toast(r.data.error || "Check both confirmations first.", "warn");
        },
      })
    ));
  });

  wrap.append(
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: "Warranty Extensions" }), el("p", { class: "page-sub", text: "Coverage is never shown active until payment is verified and a policy reference is issued." }))
    ),
    el("div", { class: "callout callout-warn", text: "Sandbox boundary: live insurer/payment integrations are not connected yet. Orders stay unpaid / not_issued." }),
    ...cards,
    el("div", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: `Extension orders (${orders.length})` })),
      el("div", { class: "card-body stack" },
        orders.length ? orders.map((o) => el("div", { class: "kv-box row-between" },
          el("div", {},
            el("strong", { text: `${o.product_name} · ${o.plan_code}` }),
            el("div", { class: "text-sm text-muted", text: `${formatMoneyMinor(o.amount_minor, o.currency)} · Payment: ${o.payment_status} · Policy: ${o.policy_status}` })
          ),
          el("span", { class: `badge ${o.coverageActive ? "badge-active" : "badge-neutral"}`, text: o.coverageActive ? "Active policy" : "Not issued" })
        )) : el("p", { class: "text-sm text-muted", text: "No extension orders yet." })
      )
    )
  );
  return wrap;
}

export async function renderCommunity(app) {
  const wrap = el("div", {}, loadingCard("Loading community…"));
  const res = await api("/api/community");
  clear(wrap);
  const reviews = res.ok ? (res.data.reviews || []) : [];
  const tips = res.ok ? (res.data.tips || []) : [];

  const ctr = el("input", { id: "rv-ctr", class: "input", required: true, placeholder: "Service centre name" });
  const rat = el("select", { id: "rv-rat", class: "select" }, ...[5, 4, 3, 2, 1].map((n) => el("option", { value: n, text: `${n} / 5` })));
  const body = el("textarea", { id: "rv-body", class: "textarea", required: true, placeholder: "Share your real service experience…" });

  const form = el("form", { class: "card" },
    el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Write a service centre review" })),
    el("div", { class: "card-body stack" },
      el("div", { class: "form-grid cols-2" },
        fieldGroup({ id: "rv-ctr", label: "Service centre *", control: ctr }),
        fieldGroup({ id: "rv-rat", label: "Rating", control: rat })
      ),
      fieldGroup({ id: "rv-body", label: "Your experience *", control: body }),
      el("button", { type: "submit", class: "btn btn-primary btn-sm", style: "width:fit-content", text: "Post review" })
    )
  );
  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    const r = await api("/api/community/reviews", { method: "POST", body: { centerName: ctr.value.trim(), rating: Number(rat.value), body: body.value.trim() } });
    if (r.ok) { toast("Review posted.", "ok"); app.navigate("/community"); }
    else toast(r.data.error || "Could not post review.", "error");
  });

  wrap.append(
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: "Community" }), el("p", { class: "page-sub", text: "Service reviews with built-in reporting and practical warranty tips." }))
    ),
    res.data?.sandboxMode ? el("div", { class: "callout callout-info", text: "Local preview enabled. Keep community reviews off in production until moderation workflows are staffed." }) : null,
    form,
    el("div", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Service centre reviews" })),
      el("div", { class: "card-body stack" },
        ...reviews.map((r) => el("div", { class: "kv-box stack" },
          el("div", { class: "row-between" },
            el("div", {}, el("strong", { text: r.author_display }), el("div", { class: "text-sm text-muted", text: r.center_name })),
            el("span", { class: "badge badge-warn", text: `${r.rating}/5` })
          ),
          el("p", { class: "text-sm", text: r.body }),
          el("button", {
            type: "button", class: "btn btn-ghost btn-sm", style: "width:fit-content", text: "Report",
            onClick: () => openModal({
              title: "Report review",
              body: el("p", { class: "text-sm text-muted", text: "Flag this review for moderation review?" }),
              footer: (close) => [
                el("button", { type: "button", class: "btn btn-secondary", text: "Cancel", onClick: close }),
                el("button", {
                  type: "button", class: "btn btn-danger", text: "Submit report",
                  onClick: async () => {
                    close();
                    const rp = await api("/api/community/reports", { method: "POST", body: { targetType: "review", targetId: r.id, reason: "Flagged by user" } });
                    if (rp.ok) toast("Report submitted.", "ok");
                  },
                }),
              ],
            }),
          })
        ))
      )
    ),
    el("div", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Tips" })),
      el("div", { class: "card-body grid-3" },
        ...tips.map((t) => el("div", { class: "kv-box stack" },
          el("strong", { text: t.title }),
          el("p", { class: "text-sm text-muted", text: t.body })
        ))
      )
    )
  );
  return wrap;
}
