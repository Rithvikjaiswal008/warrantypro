import { el, clear, fieldGroup, statusBadge, toast, confirmDialog, loadingCard, openModal, openCameraModal } from "./ui.js";
import { icon } from "./icons.js";
import { api, uploadRaw } from "./api.js";
import { addClampedMonths, formatEnIn, formatMoneyMinor } from "./dates.js";

const CATEGORIES = ["Mobile", "TV", "Laptop", "Refrigerator", "Washing Machine", "AC", "Tablet", "Camera", "Audio", "Kitchen Appliance", "Other"];

export async function renderDashboard(app) {
  const wrap = el("div", {}, loadingCard("Loading your vault…"));
  const res = await api("/api/dashboard");
  clear(wrap);
  if (!res.ok) {
    wrap.appendChild(el("div", { class: "callout callout-danger", text: res.data.error || "Could not load dashboard." }));
    return wrap;
  }
  const d = res.data.data;
  const c = d.counts;
  app.setUnreadCount(c.unreadNotifications || 0);

  const firstName = (app.user?.fullName || "").trim().split(/\s+/)[0];
  wrap.appendChild(el("div", { class: "page-head" },
    el("div", {},
      el("h1", { class: "page-title", text: firstName ? `Welcome back, ${firstName}` : "Your warranty vault" }),
      el("p", { class: "page-sub", text: `Local date: ${formatEnIn(d.localDate)} (${d.timezone})` })
    ),
    el("button", { type: "button", class: "btn btn-primary", onClick: () => app.openAddSheet() }, icon("plus", 20), "Add product")
  ));

  // Empty vault state
  if (c.total === 0) {
    wrap.appendChild(el("div", { class: "card" },
      el("div", { class: "empty-state" },
        icon("package", 32),
        el("h2", { text: "Your vault is empty" }),
        el("p", { text: "Add your first product by scanning an invoice or entering the purchase and warranty dates manually." }),
        el("div", { class: "row mt-2" },
          el("button", { type: "button", class: "btn btn-primary", onClick: () => app.navigate("/scan") }, icon("scanLine", 20), "Scan invoice"),
          el("button", { type: "button", class: "btn btn-secondary", onClick: () => app.navigate("/products/new") }, icon("fileText", 20), "Enter manually")
        )
      )
    ));
    return wrap;
  }

  // "Needs attention" card ONLY when real matching records exist (never shows phantom alerts!)
  if (d.nearestDeadline) {
    const n = d.nearestDeadline;
    const isUrgent = n.status === "expires_today";
    const isUnknown = n.status === "unknown";
    wrap.appendChild(el("section", { class: `attention-card${isUrgent ? " urgent" : isUnknown ? " unknown" : ""}`, "aria-label": "Needs attention" },
      el("div", {},
        el("div", { class: "attention-kicker", text: isUnknown ? "Needs review" : "Needs attention" }),
        el("div", { class: "attention-main", text: `${n.name} · ${isUnknown ? "Warranty terms unknown" : `Expires ${n.formatted_end}`} · ${n.countdown_text}` }),
        el("div", { class: "attention-sub", text: `${n.brand} · ${n.date_source_label}` })
      ),
      el("div", { class: "row" },
        n.doc_count > 0
          ? el("button", { type: "button", class: "btn btn-secondary btn-sm", onClick: () => app.navigate(`/products/${n.id}?tab=documents`) }, icon("fileText", 18), "View invoice")
          : el("button", { type: "button", class: "btn btn-secondary btn-sm", onClick: () => app.navigate(`/products/${n.id}?tab=documents`) }, icon("upload", 18), "Add invoice"),
        el("button", { type: "button", class: "btn btn-primary btn-sm", onClick: () => app.navigate(`/products/${n.id}?tab=claim`) }, icon("wrench", 18), "Prepare claim")
      )
    ));
  }

  // Clickable summary counters opening their exact matching filtered list
  const expiringTotal = (c.expiring || 0) + (c.expiresToday || 0);
  wrap.appendChild(el("div", { class: "stats-grid" },
    statTile("Active", c.active, "More than 30 days left", () => app.navigate("/products?status=active")),
    statTile("Expiring soon", expiringTotal, c.expiresToday ? `${c.expiresToday} expires today` : "Within 30 days", () => app.navigate(c.expiresToday && !c.expiring ? "/products?status=expires_today" : "/products?status=expiring")),
    statTile("Missing invoice", c.missingDocs, "Add proof of purchase", () => app.navigate("/products?status=missing_docs")),
    statTile("Recorded repairs", d.totalServiceCostFormatted || "₹0", `${c.openTickets || 0} open ticket(s)`, () => app.navigate("/help/tickets"))
  ));

  // Recent products
  const card = el("section", { class: "card", "aria-label": "Recent products" },
    el("div", { class: "card-head" },
      el("h2", { class: "card-title" }, icon("package", 20), "Recent products"),
      el("a", { href: "/products", class: "btn btn-ghost btn-sm", text: `View all (${c.total})`, onClick: (e) => { e.preventDefault(); app.navigate("/products"); } })
    ),
    renderProductCollection(app, d.recentProducts || [])
  );
  wrap.appendChild(card);
  return wrap;
}

function statTile(label, value, meta, onClick) {
  return el("button", { type: "button", class: "stat-tile", onClick },
    el("span", { class: "stat-label", text: label }),
    el("span", { class: "stat-value", text: String(value) }),
    el("span", { class: "stat-meta", text: meta })
  );
}

function renderProductCollection(app, list) {
  if (!list.length) {
    return el("div", { class: "empty-state" }, el("p", { text: "No products match the current filter." }));
  }
  const cards = el("div", { class: "product-cards" });
  const tbody = el("tbody");

  for (const p of list) {
    const link = () => app.navigate(`/products/${p.id}`);
    cards.appendChild(el("article", { class: "product-card-row" },
      el("div", { class: "product-card-top" },
        el("a", { href: `/products/${p.id}`, class: "product-card-title", text: p.name, onClick: (e) => { e.preventDefault(); link(); } }),
        statusBadge(p.status, p.status_label)
      ),
      el("div", { class: "product-card-meta" },
        el("span", { text: `${p.brand} · ${p.category}` }),
        el("span", { text: p.formatted_end === "Unknown" ? "End date unknown" : `Ends ${p.formatted_end}` }),
        el("span", { text: p.countdown_text }),
        el("span", { text: p.doc_count > 0 ? `${p.doc_count} file(s)` : "No invoice" })
      ),
      el("div", { class: "row" },
        el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Open", onClick: link }),
        p.access_role && p.access_role !== "owner" ? el("span", { class: "badge badge-info", text: `Shared (${p.access_role})` }) : null
      )
    ));

    tbody.appendChild(el("tr", {},
      el("td", {},
        el("a", { href: `/products/${p.id}`, class: "product-card-title", text: p.name, onClick: (e) => { e.preventDefault(); link(); } }),
        p.access_role && p.access_role !== "owner" ? el("div", { class: "mt-2" }, el("span", { class: "badge badge-info", text: `Shared (${p.access_role})` })) : null
      ),
      el("td", { text: p.brand }),
      el("td", { text: p.category }),
      el("td", {},
        el("div", { text: p.formatted_end || "Unknown" }),
        el("div", { class: "text-sm text-muted", text: p.date_source_label || "" })
      ),
      el("td", { text: p.countdown_text || "" }),
      el("td", {}, statusBadge(p.status, p.status_label)),
      el("td", { text: p.doc_count > 0 ? `${p.doc_count}` : "Missing" })
    ));
  }

  return el("div", {},
    cards,
    el("div", { class: "table-wrap" },
      el("table", {},
        el("thead", {}, el("tr", {},
          el("th", { text: "Product" }), el("th", { text: "Brand" }), el("th", { text: "Category" }),
          el("th", { text: "Ends" }), el("th", { text: "Remaining" }), el("th", { text: "Status" }), el("th", { text: "Files" })
        )),
        tbody
      )
    )
  );
}

export async function renderProductsList(app, params) {
  const qVal = params.get("q") || "";
  const statusVal = params.get("status") || "all";
  const catVal = params.get("category") || "all";
  const sortVal = params.get("sort") || "expiry_asc";
  const archVal = params.get("archived") === "true";

  const search = el("input", { type: "search", class: "input", style: "max-width:240px", placeholder: "Search name, brand, model…", value: qVal, "aria-label": "Search products" });
  const catSel = el("select", { class: "select", style: "width:auto", "aria-label": "Filter by category" },
    el("option", { value: "all", text: "All categories", selected: catVal === "all" }),
    ...CATEGORIES.map((c) => el("option", { value: c, text: c, selected: catVal === c }))
  );
  const sortSel = el("select", { class: "select", style: "width:auto", "aria-label": "Sort products" },
    el("option", { value: "expiry_asc", text: "Soonest expiry", selected: sortVal === "expiry_asc" }),
    el("option", { value: "expiry_desc", text: "Latest expiry", selected: sortVal === "expiry_desc" }),
    el("option", { value: "recent", text: "Recently added", selected: sortVal === "recent" }),
    el("option", { value: "name_asc", text: "Name A–Z", selected: sortVal === "name_asc" })
  );
  const listWrap = el("div", {}, loadingCard("Loading products…"));

  function updateUrl(nextQ, nextStatus, nextCat, nextSort, nextArch) {
    const sp = new URLSearchParams();
    if (nextQ) sp.set("q", nextQ);
    if (nextStatus && nextStatus !== "all") sp.set("status", nextStatus);
    if (nextCat && nextCat !== "all") sp.set("category", nextCat);
    if (nextSort && nextSort !== "expiry_asc") sp.set("sort", nextSort);
    if (nextArch) sp.set("archived", "true");
    const qs = sp.toString();
    app.navigate(`/products${qs ? `?${qs}` : ""}`);
  }

  let deb;
  search.addEventListener("input", () => {
    clearTimeout(deb);
    deb = setTimeout(() => updateUrl(search.value.trim(), statusVal, catSel.value, sortSel.value, archVal), 260);
  });
  catSel.addEventListener("change", () => updateUrl(search.value.trim(), statusVal, catSel.value, sortSel.value, archVal));
  sortSel.addEventListener("change", () => updateUrl(search.value.trim(), statusVal, catSel.value, sortSel.value, archVal));

  const filters = [
    ["all", "All"],
    ["active", "Active"],
    ["expiring", "Expiring"],
    ["expires_today", "Today"],
    ["expired", "Expired"],
    ["unknown", "Needs review"],
    ["missing_docs", "Missing invoice"],
  ];

  const apiQs = new URLSearchParams();
  if (qVal) apiQs.set("q", qVal);
  if (statusVal !== "all") apiQs.set("status", statusVal);
  if (catVal !== "all") apiQs.set("category", catVal);
  apiQs.set("sort", sortVal);
  if (archVal) apiQs.set("archived", "true");

  const res = await api(`/api/products?${apiQs.toString()}`);
  clear(listWrap);
  if (!res.ok) {
    listWrap.appendChild(el("div", { class: "callout callout-danger", text: res.data.error || "Could not load products." }));
  } else {
    listWrap.appendChild(renderProductCollection(app, res.data.products || []));
  }

  return el("div", {},
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: "Products" }), el("p", { class: "page-sub", text: "Search, filter, export, and manage all saved warranties." })),
      el("div", { class: "row" },
        el("a", { href: `/api/products/export.csv?${apiQs.toString()}`, class: "btn btn-secondary btn-sm", text: "Export CSV" }),
        el("a", { href: "/api/calendar/export.ics", class: "btn btn-secondary btn-sm", text: "Calendar (.ics)" }),
        el("button", { type: "button", class: "btn btn-secondary btn-sm", text: archVal ? "Hide archived" : "Show archived", onClick: () => updateUrl(qVal, statusVal, catVal, sortVal, !archVal) }),
        el("button", { type: "button", class: "btn btn-primary", onClick: () => app.openAddSheet() }, icon("plus", 20), "Add product")
      )
    ),
    el("div", { class: "card" },
      el("div", { class: "toolbar" },
        search,
        catSel,
        sortSel,
        el("div", { class: "pill-bar", role: "group", "aria-label": "Status filters" },
          ...filters.map(([key, label]) => el("button", {
            type: "button",
            class: `pill${statusVal === key ? " active" : ""}`,
            "aria-pressed": String(statusVal === key),
            text: label,
            onClick: () => updateUrl(qVal, key, catVal, sortVal, archVal),
          }))
        )
      ),
      listWrap
    )
  );
}

export async function renderProductForm(app, productId = null) {
  let existing = null;
  if (productId) {
    const r = await api(`/api/products/${productId}`);
    if (!r.ok) return el("div", { class: "callout callout-danger", text: r.data.error || "Product not found." });
    existing = r.data.product;
  }
  const w = existing?.warranties?.[0] || {};
  const name = el("input", { id: "pf-name", class: "input", required: true, value: existing?.name || "", placeholder: "e.g. LG OLED TV 55\"" });
  const brand = el("input", { id: "pf-brand", class: "input", required: true, value: existing?.brand || "", placeholder: "e.g. LG" });
  const category = el("select", { id: "pf-cat", class: "select", required: true },
    el("option", { value: "", text: "Select category…" }),
    ...CATEGORIES.map((c) => el("option", { value: c, text: c, selected: existing?.category === c }))
  );
  const purchaseDate = el("input", { id: "pf-pd", type: "date", class: "input", value: existing?.purchase_date || "" });
  const termMode = el("select", { id: "pf-mode", class: "select" },
    el("option", { value: "explicit_end", text: "Confirmed end date (recommended)", selected: (w.term_mode || "explicit_end") === "explicit_end" }),
    el("option", { value: "duration_months", text: "Duration in months (estimated, clamped)", selected: w.term_mode === "duration_months" }),
    el("option", { value: "unknown", text: "Unknown (needs review — never guesses 12 mo)", selected: w.term_mode === "unknown" })
  );
  const explicitEnd = el("input", { id: "pf-exp", type: "date", class: "input", value: w.explicit_end_date || "" });
  const durationMonths = el("input", { id: "pf-dur", type: "number", min: 1, max: 240, class: "input", value: w.duration_months || "", placeholder: "e.g. 12 or 24" });
  const calcPreview = el("div", { class: "text-sm text-muted" });
  const model = el("input", { id: "pf-model", class: "input", value: existing?.model_number || "" });
  const serial = el("input", { id: "pf-serial", class: "input", value: existing?.serial_number || "" });
  const retailer = el("input", { id: "pf-retailer", class: "input", value: existing?.retailer || "" });
  const priceRupees = el("input", { id: "pf-price", type: "number", step: "0.01", min: 0, class: "input", value: existing?.purchase_price_minor != null ? (existing.purchase_price_minor / 100).toString() : "", placeholder: "0.00" });
  const covSummary = el("textarea", { id: "pf-cov", class: "textarea", placeholder: "Optional: paste exact warranty coverage clauses (e.g. manufacturing defects only)." }, w.coverage_summary || "");
  const exclusions = el("textarea", { id: "pf-exc", class: "textarea", placeholder: "Optional: exclusions (e.g. physical/liquid damage excluded)." }, w.exclusions || "");
  const notes = el("textarea", { id: "pf-notes", class: "textarea", placeholder: "Store notes, invoice number, etc." }, existing?.notes || "");
  const docFile = el("input", { id: "pf-file", type: "file", accept: ".jpg,.jpeg,.png,.webp,.pdf,image/jpeg,image/png,image/webp,application/pdf", class: "input" });
  const errBox = el("div", { class: "callout callout-danger", role: "alert", style: "display:none" });
  const submitBtn = el("button", { type: "submit", class: "btn btn-primary", text: existing ? "Save changes" : "Save product" });

  const explicitWrap = fieldGroup({ id: "pf-exp", label: "Printed warranty end date", hint: "Takes precedence over estimated durations.", control: explicitEnd });
  const durWrap = fieldGroup({ id: "pf-dur", label: "Warranty duration (months)", hint: "Clamped to the last valid calendar day (e.g. 31 Jan + 1 mo = 28 Feb).", control: durationMonths });

  function syncMode() {
    const m = termMode.value;
    explicitWrap.style.display = m === "explicit_end" ? "flex" : "none";
    durWrap.style.display = m === "duration_months" ? "flex" : "none";
    if (m === "duration_months" && purchaseDate.value && durationMonths.value) {
      const est = addClampedMonths(purchaseDate.value, Number(durationMonths.value));
      calcPreview.textContent = est ? `Estimated end date (subject to contract terms): ${formatEnIn(est)} (${est})` : "";
    } else if (m === "unknown") {
      calcPreview.textContent = "No expiry reminders will be scheduled until warranty terms are added.";
    } else {
      calcPreview.textContent = "";
    }
  }
  termMode.addEventListener("change", syncMode);
  purchaseDate.addEventListener("change", syncMode);
  durationMonths.addEventListener("input", syncMode);
  syncMode();

  const form = el("form", { class: "card", novalidate: true },
    el("div", { class: "card-body stack-lg" },
      errBox,
      el("div", { class: "form-grid cols-2" },
        fieldGroup({ id: "pf-name", label: "Product name *", control: name }),
        fieldGroup({ id: "pf-brand", label: "Brand *", control: brand }),
        fieldGroup({ id: "pf-cat", label: "Category *", control: category }),
        fieldGroup({ id: "pf-pd", label: "Purchase date", control: purchaseDate }),
        fieldGroup({ id: "pf-mode", label: "Warranty term *", control: termMode }),
        explicitWrap,
        durWrap
      ),
      calcPreview,
      el("div", { class: "form-grid cols-2" },
        fieldGroup({ id: "pf-model", label: "Model number", control: model }),
        fieldGroup({ id: "pf-serial", label: "Serial number", control: serial }),
        fieldGroup({ id: "pf-retailer", label: "Retailer / store", control: retailer }),
        fieldGroup({ id: "pf-price", label: `Purchase price (${app.user?.currency || "INR"})`, control: priceRupees })
      ),
      fieldGroup({ id: "pf-cov", label: "Warranty coverage terms", control: covSummary }),
      fieldGroup({ id: "pf-exc", label: "Warranty exclusions", control: exclusions }),
      fieldGroup({ id: "pf-notes", label: "Notes", control: notes }),
      !existing ? fieldGroup({ id: "pf-file", label: "Proof of purchase (optional)", hint: "JPG, PNG, WEBP, or PDF up to 20 MB. Auto-extracts fields if Product name & Brand are empty.", control: docFile }) : null,
      el("div", { class: "row" },
        submitBtn,
        el("button", { type: "button", class: "btn btn-secondary", text: "Cancel", onClick: () => app.navigate(existing ? `/products/${existing.id}` : "/products") })
      )
    )
  );

  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    errBox.style.display = "none";
    const payload = {
      name: name.value.trim(),
      brand: brand.value.trim(),
      category: category.value,
      purchaseDate: purchaseDate.value || null,
      termMode: termMode.value,
      explicitEndDate: termMode.value === "explicit_end" ? (explicitEnd.value || null) : null,
      durationMonths: termMode.value === "duration_months" ? (Number(durationMonths.value) || null) : null,
      modelNumber: model.value.trim() || null,
      serialNumber: serial.value.trim() || null,
      retailer: retailer.value.trim() || null,
      purchasePriceMinor: priceRupees.value ? Math.round(Number(priceRupees.value) * 100) : null,
      coverageSummary: covSummary.value.trim() || null,
      exclusions: exclusions.value.trim() || null,
      notes: notes.value.trim() || null,
    };
    if (!payload.name || !payload.brand || !payload.category) {
      errBox.textContent = "Product name, brand, and category are required.";
      errBox.style.display = "flex";
      return;
    }
    submitBtn.disabled = true;
    const res = existing
      ? await api(`/api/products/${existing.id}`, { method: "PATCH", body: payload })
      : await api("/api/products", { method: "POST", body: payload });
    if (!res.ok) {
      submitBtn.disabled = false;
      errBox.textContent = res.data.error || "Could not save product.";
      errBox.style.display = "flex";
      return;
    }
    const savedId = res.data.product.id;
    if (!existing && docFile.files?.[0]) {
      const up = await uploadRaw("/api/documents/upload", docFile.files[0], { "X-Product-Id": savedId, "X-Doc-Kind": "invoice" });
      if (!up.ok) toast(`Product saved, but file failed: ${up.data.error}`, "warn");
    }
    if (res.data.registrationConfirmation) {
      const rc = res.data.registrationConfirmation;
      const phoneLabel = app.user?.phone || "your phone";
      const closeModal = openModal({
        title: "Product registered in database",
        body: el("div", { class: "stack" },
          el("p", { class: "text-sm text-muted", text: `"${payload.name}" is saved durably in SQLite. Expiry reminders are scheduled at 30, 14, 7, and 1 day before coverage ends.` }),
          el("div", { class: "evidence-box stack", style: "gap:6px" },
            el("div", { class: "row-between text-sm" }, el("span", { text: "In-App notification" }), el("span", { class: "badge badge-active", text: rc.inApp })),
            el("div", { class: "row-between text-sm" }, el("span", { text: `Email (${app.user?.email || ""})` }), el("span", { class: `badge ${rc.email === "sent_live" ? "badge-active" : "badge-warn"}`, text: rc.email === "sent_live" ? "Sent live" : "Sandbox outbox" })),
            el("div", { class: "row-between text-sm" }, el("span", { text: `SMS (${phoneLabel})` }), el("span", { class: `badge ${rc.sms === "sent_live" ? "badge-active" : "badge-warn"}`, text: rc.sms === "sent_live" ? "Sent live" : "Sandbox outbox" })),
            el("div", { class: "row-between text-sm" }, el("span", { text: `WhatsApp (${phoneLabel})` }), el("span", { class: `badge ${rc.whatsapp === "sent_live" ? "badge-active" : "badge-warn"}`, text: rc.whatsapp === "sent_live" ? "Sent live" : "Sandbox outbox" }))
          ),
          rc.whatsapp !== "sent_live" || rc.sms !== "sent_live"
            ? el("p", { class: "text-sm text-muted", text: "To deliver SMS/WhatsApp automatically without clicking, connect Twilio/MSG91 or Meta Cloud API keys locally via ./scripts/configure-channels.sh." })
            : null
        ),
        footer: (close) => [
          rc.waLink ? el("a", { href: rc.waLink, target: "_blank", rel: "noopener", class: "btn btn-primary btn-sm", text: "Open in WhatsApp" }) : null,
          el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "View Outbox", onClick: () => { close(); app.navigate("/reminders"); } }),
          el("button", { type: "button", class: "btn btn-ghost btn-sm", text: "Open product", onClick: () => { close(); app.navigate(`/products/${savedId}`); } }),
        ],
      });
      app.navigate(`/products/${savedId}`);
      return;
    } else if (res.data.duplicateWarning) {
      toast("Saved. Heads-up: a product with the same name and brand already exists.", "warn");
    } else {
      toast(existing ? "Product updated." : "Product saved.", "ok");
    }
    app.navigate(`/products/${savedId}`);
  });

  // ---- AI Autofill from Uploaded Bill OR Pasted Text (new product mode) ----
  let autofillPanel = null;
  if (!existing) {
    const afText = el("textarea", {
      id: "af-text",
      class: "textarea",
      style: "min-height:110px",
      placeholder: "Paste invoice text, order email, or warranty card notes (e.g. \"Reliance Digital · Invoice Date: 2026-06-15 · Bosch Front Load Washer WAB2026 · Rs. 34,990 · Warranty: 24 months · Physical damage excluded\")…",
    });
    const afFile = el("input", { id: "af-file", type: "file", accept: ".jpg,.jpeg,.png,.webp,.pdf,image/jpeg,image/png,image/webp,application/pdf", class: "input" });
    const afStatus = el("div", { class: "stack" });
    const afBtn = el("button", { type: "button", class: "btn btn-primary btn-sm" }, icon("scanLine", 18), "AI Autofill fields");

    function applyItemToForm(it) {
      if (it.productName) name.value = it.productName;
      if (it.brand) brand.value = it.brand;
      if (it.category) {
        const match = [...category.options].find((o) => o.value.toLowerCase() === String(it.category).toLowerCase());
        category.value = match ? match.value : "Other";
      }
      if (it.purchaseDate) purchaseDate.value = it.purchaseDate;
      if (it.termMode && ["explicit_end", "duration_months", "unknown"].includes(it.termMode)) {
        termMode.value = it.termMode;
      }
      if (it.explicitEndDate) explicitEnd.value = it.explicitEndDate;
      if (it.durationMonths != null) durationMonths.value = String(it.durationMonths);
      if (it.modelNumber) model.value = it.modelNumber;
      if (it.serialNumber) serial.value = it.serialNumber;
      if (it.retailer) retailer.value = it.retailer;
      if (it.purchasePriceMinor != null) priceRupees.value = (Number(it.purchasePriceMinor) / 100).toFixed(2).replace(/\.00$/, "");
      if (it.coverageSummary) covSummary.value = it.coverageSummary;
      if (it.exclusions) exclusions.value = it.exclusions;
      syncMode();
    }

    function showAutofillResult(d) {
      clear(afStatus);
      if (!d.ok) {
        afStatus.appendChild(el("div", { class: "callout callout-warn", style: "margin:0", text: d.error || "Could not autofill from that input." }));
        return;
      }
      const items = d.items || [];
      if (!items.length) {
        afStatus.appendChild(el("div", { class: "callout callout-warn", style: "margin:0", text: "No fields found. Fill the form manually below." }));
        return;
      }
      applyItemToForm(items[0]);
      if (d.extractedText && !afText.value.trim()) afText.value = d.extractedText;
      const badgeLabel = d.aiUsed ? `Autofilled via AI (${d.model || "openllm"})` : `Autofilled via parser (${d.engine})`;
      const picker = items.length > 1
        ? el("div", { class: "row mt-2" },
            el("span", { class: "text-sm", text: "Multiple items found — click one to fill:" }),
            ...items.map((it, idx) => el("button", {
              type: "button", class: "btn btn-secondary btn-sm",
              text: it.productName || `Item ${idx + 1}`,
              onClick: () => { applyItemToForm(it); toast(`Filled ${it.productName || `item ${idx + 1}`}.`, "ok"); },
            }))
          )
        : null;
      afStatus.appendChild(el("div", { class: "callout callout-ok stack", style: "margin:0" },
        el("div", { class: "row" },
          el("span", { class: "badge badge-active", text: badgeLabel }),
          el("span", { class: "text-sm", text: "Review every field carefully before saving." })
        ),
        picker,
        d.extractedText ? el("details", { class: "mt-2" },
          el("summary", { class: "text-sm", style: "cursor:pointer;font-weight:600", text: "View extracted bill text" }),
          el("pre", { class: "evidence-box font-mono", style: "white-space:pre-wrap;margin-top:6px;max-height:180px;overflow:auto", text: d.extractedText })
        ) : null
      ));
      toast("Fields autofilled — review before saving.", "ok");
    }

    afBtn.addEventListener("click", async () => {
      clear(afStatus);
      const file = afFile.files?.[0];
      const text = afText.value.trim();
      if (!file && !text) {
        toast("Upload a bill file or paste bill text first.", "warn");
        return;
      }
      afBtn.disabled = true;
      afStatus.appendChild(el("div", { class: "callout callout-info", style: "margin:0", text: app.meta?.aiConfigured ? "Extracting fields with WarrantyPro AI…" : "Extracting fields with document parser…" }));
      let res;
      if (text) {
        res = await api("/api/ai/autofill", { method: "POST", body: { text, allowAi: true } });
      } else {
        // Also attach uploaded file to the form's Proof of Purchase input so it saves automatically!
        try {
          const dt = new DataTransfer();
          dt.items.add(file);
          docFile.files = dt.files;
        } catch {}
        res = await uploadRaw("/api/ai/autofill-file", file, { "X-Allow-AI": "true" });
      }
      afBtn.disabled = false;
      showAutofillResult(res.data || {});
    });

    afFile.addEventListener("change", async () => {
      const file = afFile.files?.[0];
      if (!file) return;
      try {
        const dt = new DataTransfer();
        dt.items.add(file);
        docFile.files = dt.files;
      } catch {}
      afBtn.disabled = true;
      clear(afStatus);
      afStatus.appendChild(el("div", { class: "callout callout-info", style: "margin:0", text: `Reading ${file.name} and running AI autofill…` }));
      const res = await uploadRaw("/api/ai/autofill-file", file, { "X-Allow-AI": "true" });
      afBtn.disabled = false;
      showAutofillResult(res.data || {});
    });

    // If user picks a file in "Proof of purchase" directly while Name & Brand are empty, auto-run extraction too!
    docFile.addEventListener("change", async () => {
      const file = docFile.files?.[0];
      if (!file) return;
      if (name.value.trim() || brand.value.trim()) return;
      afBtn.disabled = true;
      clear(afStatus);
      afStatus.appendChild(el("div", { class: "callout callout-info", style: "margin:0", text: `Reading ${file.name} and extracting fields…` }));
      const res = await uploadRaw("/api/ai/autofill-file", file, { "X-Allow-AI": "true" });
      afBtn.disabled = false;
      showAutofillResult(res.data || {});
    });

    autofillPanel = el("section", { class: "card", "aria-label": "AI Autofill" },
      el("div", { class: "card-head" },
        el("h2", { class: "card-title" }, icon("scanLine", 20), "AI Autofill from Bill or Text"),
        el("span", { class: `badge ${app.meta?.aiConfigured ? "badge-info" : "badge-neutral"}`, text: app.meta?.aiConfigured ? "Live AI enabled" : "Parser mode" })
      ),
      el("div", { class: "card-body stack" },
        el("p", { class: "text-sm text-muted", text: "Upload a PDF, JPG, PNG, or WEBP bill OR paste receipt/email text below to auto-fill every field. Uploaded files are kept attached to your product when you save." }),
        fieldGroup({ id: "af-file", label: "Upload bill / invoice (auto-extracts PDF, JPG, PNG & WEBP)", hint: "JPG, PNG, WEBP, or PDF up to 20 MB.", control: afFile }),
        fieldGroup({ id: "af-text", label: "Or paste bill / receipt / warranty email text", control: afText }),
        el("div", { class: "row" },
          afBtn,
          el("button", {
            type: "button", class: "btn btn-secondary btn-sm",
            onClick: () => openCameraModal(async (file) => {
              try { const dt = new DataTransfer(); dt.items.add(file); docFile.files = dt.files; afFile.files = dt.files; } catch {}
              clear(afStatus);
              afStatus.appendChild(el("div", { class: "callout callout-info", style: "margin:0", text: "Running OCR + AI autofill on camera photo…" }));
              const res = await uploadRaw("/api/ai/autofill-file", file, { "X-Allow-AI": "true" });
              showAutofillResult(res.data || {});
            }),
          }, icon("scanLine", 18), "Use camera"),
          el("button", { type: "button", class: "btn btn-ghost btn-sm", text: "Clear", onClick: () => { afText.value = ""; afFile.value = ""; clear(afStatus); } })
        ),
        afStatus
      )
    );
  }

  return el("div", {},
    el("button", { type: "button", class: "btn btn-ghost btn-sm mb-2", onClick: () => app.navigate(existing ? `/products/${existing.id}` : "/products") }, icon("arrowLeft", 18), "Back"),
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: existing ? "Edit product" : "Add product" }), el("p", { class: "page-sub", text: existing ? "Update warranty dates and details." : "Use AI autofill from a bill/text above, or enter details manually below." }))
    ),
    autofillPanel,
    form
  );
}

export async function renderProductDetail(app, productId, params) {
  const wrap = el("div", {}, loadingCard("Loading product…"));
  const res = await api(`/api/products/${productId}`);
  clear(wrap);
  if (!res.ok) {
    wrap.appendChild(el("div", { class: "callout callout-danger", text: res.data.error || "Product not found or access denied." }));
    return wrap;
  }
  const p = res.data.product;
  const isOwner = p.accessRole === "owner";
  const canEdit = isOwner || p.accessRole === "editor";
  let activeTab = params.get("tab") || "overview";

  const tabContent = el("div", {});
  const tabDefs = [
    ["overview", "Overview"],
    ["documents", `Documents (${(p.documents || []).length})`],
    ["service", `Service (${(p.serviceRecords || []).length})`],
    ["centers", `${p.brand} Centres`],
    ["claim", "Prepare claim"],
    ["assistant", "Ask about this product"],
  ];
  if (isOwner) tabDefs.push(["sharing", "Sharing"]);

  const tabBtns = [];
  function renderTab() {
    tabBtns.forEach(([k, b]) => b.setAttribute("aria-selected", String(k === activeTab)));
    clear(tabContent);
    if (activeTab === "overview") tabContent.appendChild(buildOverviewTab(app, p, isOwner));
    else if (activeTab === "documents") tabContent.appendChild(buildDocumentsTab(app, p, isOwner, () => app.navigate(`/products/${p.id}?tab=documents`)));
    else if (activeTab === "service") tabContent.appendChild(buildServiceTab(app, p, canEdit));
    else if (activeTab === "centers") tabContent.appendChild(buildBrandCentersTab(app, p));
    else if (activeTab === "claim") tabContent.appendChild(buildClaimTab(app, p));
    else if (activeTab === "assistant") tabContent.appendChild(buildAssistantTab(app, p));
    else if (activeTab === "sharing" && isOwner) tabContent.appendChild(buildSharingTab(app, p));
  }

  const tabsBar = el("div", { class: "tabs", role: "tablist", "aria-label": "Product sections" });
  for (const [k, label] of tabDefs) {
    const b = el("button", {
      type: "button", class: "tab", role: "tab", "aria-selected": String(k === activeTab), text: label,
      onClick: () => { activeTab = k; renderTab(); },
    });
    tabBtns.push([k, b]);
    tabsBar.appendChild(b);
  }
  renderTab();

  wrap.append(
    el("button", { type: "button", class: "btn btn-ghost btn-sm mb-2", onClick: () => app.navigate("/products") }, icon("arrowLeft", 18), "Back to products"),
    el("div", { class: "page-head" },
      el("div", {},
        el("div", { class: "row mb-2" }, statusBadge(p.status, p.status_label), p.accessRole !== "owner" ? el("span", { class: "badge badge-info", text: `Shared (${p.accessRole})` }) : null),
        el("h1", { class: "page-title", text: p.name }),
        el("p", { class: "page-sub", text: `${p.brand} · ${p.category} · ${p.countdown_text}` })
      ),
      el("div", { class: "row no-print" },
        p.effective_end_date ? el("a", { href: `/api/products/${p.id}/calendar.ics`, class: "btn btn-secondary btn-sm", text: "Add to calendar" }) : null,
        el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Print card", onClick: () => window.print() }),
        canEdit ? el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Edit", onClick: () => app.navigate(`/products/${p.id}/edit`) }) : null,
        isOwner ? el("button", {
          type: "button", class: "btn btn-secondary btn-sm", text: p.archived_at ? "Restore" : "Archive",
          onClick: async () => {
            const r = await api(`/api/products/${p.id}/archive`, { method: "POST", body: { archived: !p.archived_at } });
            if (r.ok) { toast(p.archived_at ? "Product restored." : "Product archived.", "ok"); app.navigate(`/products/${p.id}`); }
          },
        }) : null,
        isOwner ? el("button", {
          type: "button", class: "btn btn-danger btn-sm", text: "Delete",
          onClick: () => confirmDialog({
            title: "Delete product?",
            message: `This permanently deletes "${p.name}" and cancels queued reminders.`,
            confirmLabel: "Delete product",
            danger: true,
            onConfirm: async () => {
              const del = await api(`/api/products/${p.id}`, { method: "DELETE" });
              if (del.ok) { toast("Product deleted.", "ok"); app.navigate("/products"); }
              else toast(del.data.error || "Delete failed.", "error");
            },
          }),
        }) : null
      )
    ),
    tabsBar,
    tabContent
  );
  return wrap;
}

function buildOverviewTab(app, p, isOwner) {
  const warranties = p.warranties || [];
  const wrap = el("div", { class: "stack-lg" },
    el("div", { class: "card" }, el("div", { class: "card-body" },
      el("div", { class: "kv-grid" },
        kv("Purchase date", formatEnIn(p.purchase_date)),
        kv("Warranty ends", p.formatted_end || "Unknown"),
        kv("Date source", p.date_source_label || "Unknown"),
        kv("Price", p.priceFormatted || "—"),
        kv("Retailer", p.retailer || "—"),
        kv("Model", p.model_number || "—")
      ),
      p.serial_number ? el("p", { class: "text-sm text-muted mt-3", text: `Serial number: ${p.serial_number}` }) : null,
      p.notes ? el("p", { class: "text-sm mt-3", text: `Notes: ${p.notes}` }) : null
    )),
    el("div", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: `Coverage periods (${warranties.length})` })),
      el("div", { class: "card-body stack" },
        ...warranties.map((w) => el("div", { class: "kv-box row-between" },
          el("div", {},
            el("strong", { text: `${w.coverage_type} coverage${w.provider_name ? ` · ${w.provider_name}` : ""}` }),
            el("div", { class: "text-sm text-muted", text: `Ends ${w.evaluation?.formattedEnd || "Unknown"} · ${w.evaluation?.dateSourceLabel || ""}` }),
            w.coverage_summary ? el("div", { class: "text-sm mt-2", text: `Terms: ${w.coverage_summary}` }) : null,
            w.exclusions ? el("div", { class: "text-sm text-muted", text: `Exclusions: ${w.exclusions}` }) : null
          ),
          statusBadge(w.evaluation?.status, w.evaluation?.statusLabel)
        ))
      )
    )
  );
  if (isOwner) {
    const addType = el("select", { id: "nw-type", class: "select" }, ...["extended", "accidental", "component", "other"].map((t) => el("option", { value: t, text: t })));
    const addEnd = el("input", { id: "nw-end", type: "date", class: "input", required: true });
    const addProv = el("input", { id: "nw-prov", class: "input", placeholder: "Provider name" });
    const f = el("form", { class: "card" },
      el("div", { class: "card-head" }, el("h3", { class: "card-title", text: "Add additional coverage period" })),
      el("div", { class: "card-body stack" },
        el("div", { class: "form-grid cols-2" },
          fieldGroup({ id: "nw-type", label: "Coverage type", control: addType }),
          fieldGroup({ id: "nw-end", label: "End date", control: addEnd }),
          fieldGroup({ id: "nw-prov", label: "Provider", control: addProv })
        ),
        el("button", { type: "submit", class: "btn btn-secondary btn-sm", text: "Add coverage" })
      )
    );
    f.addEventListener("submit", async (e) => {
      e.preventDefault();
      const res = await api(`/api/products/${p.id}/warranties`, {
        method: "POST",
        body: { coverageType: addType.value, providerName: addProv.value.trim() || null, termMode: "explicit_end", explicitEndDate: addEnd.value },
      });
      if (res.ok) { toast("Coverage added.", "ok"); app.navigate(`/products/${p.id}`); }
      else toast(res.data.error || "Failed.", "error");
    });
    wrap.appendChild(f);
  }
  return wrap;
}

function kv(l, v) {
  return el("div", { class: "kv-box" }, el("div", { class: "kv-label", text: l }), el("div", { class: "kv-val", text: v }));
}

function buildDocumentsTab(app, p, isOwner, onRefresh) {
  const docs = p.documents || [];
  const list = el("div", { class: "stack" });
  if (!docs.length) {
    list.appendChild(el("p", { class: "text-muted", text: "No documents attached or granted for this product yet." }));
  } else {
    for (const d of docs) {
      list.appendChild(el("div", { class: "kv-box row-between" },
        el("div", {},
          el("div", { style: "font-weight:700", text: d.original_filename }),
          el("div", { class: "text-sm text-muted", text: `${d.doc_kind} · ${Math.max(1, Math.round(d.byte_size / 1024))} KB · ${d.scan_status}` })
        ),
        el("div", { class: "row" },
          el("button", {
            type: "button", class: "btn btn-secondary btn-sm", text: "View",
            onClick: () => {
              const url = `/api/documents/${d.id}?inline=true`;
              const preview = (d.mime_type || "").startsWith("image/")
                ? el("img", { src: url, alt: d.original_filename, class: "doc-preview-img" })
                : el("iframe", { src: url, title: d.original_filename, class: "doc-preview-frame" });
              openModal({
                title: d.original_filename,
                body: preview,
                footer: (close) => [
                  el("a", { href: `/api/documents/${d.id}`, class: "btn btn-primary btn-sm", text: "Download" }),
                  el("a", { href: url, target: "_blank", rel: "noopener", class: "btn btn-secondary btn-sm", text: "Open in tab" }),
                  el("button", { type: "button", class: "btn btn-ghost btn-sm", text: "Close", onClick: close }),
                ],
              });
            },
          }),
          el("a", { href: `/api/documents/${d.id}`, class: "btn btn-secondary btn-sm", text: "Download" }),
          isOwner ? (() => {
            const repIn = el("input", { type: "file", accept: ".jpg,.jpeg,.png,.pdf", class: "sr-only" });
            repIn.addEventListener("change", async () => {
              if (!repIn.files?.[0]) return;
              const r = await uploadRaw(`/api/documents/${d.id}/replace`, repIn.files[0]);
              if (r.ok) { toast("Document replaced.", "ok"); onRefresh(); }
              else toast(r.data.error || "Replace failed.", "error");
            });
            return el("label", { class: "btn btn-secondary btn-sm", style: "cursor:pointer" }, "Replace", repIn);
          })() : null,
          isOwner ? el("button", {
            type: "button", class: "btn btn-danger btn-sm", text: "Delete",
            onClick: () => confirmDialog({
              title: "Delete file?",
              message: `Permanently delete ${d.original_filename}?`,
              confirmLabel: "Delete",
              danger: true,
              onConfirm: async () => {
                const del = await api(`/api/documents/${d.id}`, { method: "DELETE" });
                if (del.ok) { toast("File deleted.", "ok"); onRefresh(); }
                else toast(del.data.error || "Failed.", "error");
              },
            }),
          }) : null
        )
      ));
    }
  }

  const wrap = el("div", { class: "card" },
    el("div", { class: "card-head" }, el("h2", { class: "card-title" }, icon("fileText", 20), "Private documents")),
    el("div", { class: "card-body stack" }, list)
  );

  if (isOwner) {
    const fileInput = el("input", { id: "doc-up", type: "file", accept: ".jpg,.jpeg,.png,.pdf", class: "input" });
    const kindSel = el("select", { id: "doc-kind", class: "select", style: "max-width:220px" },
      el("option", { value: "invoice", text: "Purchase invoice" }),
      el("option", { value: "warranty_card", text: "Warranty card" }),
      el("option", { value: "service_receipt", text: "Service receipt" })
    );
    const upBtn = el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Upload document" });
    upBtn.addEventListener("click", async () => {
      if (!fileInput.files?.[0]) { toast("Choose a file first.", "warn"); return; }
      upBtn.disabled = true;
      const up = await uploadRaw("/api/documents/upload", fileInput.files[0], { "X-Product-Id": p.id, "X-Doc-Kind": kindSel.value });
      upBtn.disabled = false;
      if (up.ok) { toast("Document uploaded privately.", "ok"); onRefresh(); }
      else toast(up.data.error || "Upload failed.", "error");
    });
    wrap.querySelector(".card-body").appendChild(el("div", { class: "stack mt-3" },
      el("h3", { style: "font-size:0.9375rem;font-weight:700", text: "Attach document" }),
      el("div", { class: "row" }, kindSel, fileInput, upBtn)
    ));
  }
  return wrap;
}

function buildBrandCentersTab(app, p) {
  const wrap = el("div", { class: "card" },
    el("div", { class: "card-head" }, el("h2", { class: "card-title" }, icon("wrench", 20), `${p.brand} Authorised Service Centres`)),
    el("div", { class: "card-body stack" }, el("p", { class: "text-sm text-muted", text: `Loading ${p.brand} service centres…` }))
  );
  const body = wrap.querySelector(".card-body");
  api(`/api/products/${p.id}/service-centers`).then((res) => {
    clear(body);
    if (!res.ok) {
      body.appendChild(el("div", { class: "callout callout-danger", text: res.data.error || "Could not load service centres." }));
      return;
    }
    const d = res.data;
    if (d.sandboxMode) {
      body.appendChild(el("div", { class: "callout callout-warn", style: "margin:0", text: `Matched strictly to ${d.brand}. Sandbox directory entries are for testing — always confirm phone & hours via the official ${d.brand} portal before visiting.` }));
    }
    if (d.officialSupportUrl) {
      body.appendChild(el("a", { href: d.officialSupportUrl, target: "_blank", rel: "noopener", class: "btn btn-secondary btn-sm", style: "width:fit-content", text: `Open official ${d.brand} service locator` }));
    }
    const centers = d.centers || [];
    if (!centers.length) {
      body.appendChild(el("p", { class: "text-sm text-muted", text: `No local ${d.brand} centres are stored in this directory yet. Use the official ${d.brand} locator above to find the nearest authorised centre.` }));
      return;
    }
    for (const c of centers) {
      body.appendChild(el("div", { class: "kv-box stack" },
        el("div", { class: "row-between" },
          el("strong", { text: c.name }),
          c.is_sandbox_fixture ? el("span", { class: "badge badge-warn", text: "Demo / verify first" }) : el("span", { class: "badge badge-active", text: "Verified" })
        ),
        el("div", { class: "text-sm text-muted", text: c.address }),
        el("div", { class: "row" },
          c.phone ? el("a", { href: `tel:${c.phone}`, class: "btn btn-secondary btn-sm", text: `Call ${c.phone}` }) : null,
          c.directions_url ? el("a", { href: c.directions_url, target: "_blank", rel: "noopener", class: "btn btn-secondary btn-sm", text: "Directions" }) : null,
          el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Book repair slot", onClick: () => app.navigate(`/booking?product=${encodeURIComponent(p.id)}&center=${encodeURIComponent(c.id)}`) })
        )
      ));
    }
  });
  return wrap;
}

function buildServiceTab(app, p, canEdit) {
  const recs = p.serviceRecords || [];
  const list = el("div", { class: "stack" });
  if (!recs.length) {
    list.appendChild(el("p", { class: "text-muted", text: "No repair or service visits recorded yet." }));
  } else {
    for (const r of recs) {
      list.appendChild(el("div", { class: "kv-box" },
        el("div", { class: "row-between" },
          el("strong", { text: `${r.provider_name} · ${formatEnIn(r.service_date)}` }),
          el("div", { class: "row" },
            el("span", { class: "badge badge-neutral", text: formatMoneyMinor(r.cost_minor, r.currency) }),
            canEdit ? el("button", {
              type: "button", class: "btn btn-ghost btn-sm", "aria-label": "Delete service record", text: "Delete",
              onClick: () => confirmDialog({
                title: "Delete service record?",
                message: `Remove repair entry from ${r.provider_name}?`,
                confirmLabel: "Delete",
                danger: true,
                onConfirm: async () => {
                  const del = await api(`/api/service-records/${r.id}`, { method: "DELETE" });
                  if (del.ok) { toast("Service record removed.", "ok"); app.navigate(`/products/${p.id}?tab=service`); }
                  else toast(del.data.error || "Failed.", "error");
                },
              }),
            }) : null
          )
        ),
        el("p", { class: "text-sm mt-2", text: `Issue: ${r.issue}` }),
        el("p", { class: "text-sm text-muted", text: `Outcome: ${r.outcome}${r.notes ? ` · ${r.notes}` : ""}` })
      ));
    }
  }

  const card = el("div", { class: "card" },
    el("div", { class: "card-head" }, el("h2", { class: "card-title" }, icon("wrench", 20), "Service history")),
    el("div", { class: "card-body stack" }, list)
  );

  if (canEdit) {
    const dt = el("input", { id: "sr-date", type: "date", class: "input", required: true });
    const prov = el("input", { id: "sr-prov", class: "input", required: true, placeholder: "Service centre / provider" });
    const issue = el("input", { id: "sr-issue", class: "input", required: true, placeholder: "Issue reported" });
    const cost = el("input", { id: "sr-cost", type: "number", min: 0, step: "0.01", class: "input", placeholder: "0.00" });
    const outcome = el("input", { id: "sr-out", class: "input", value: "Completed" });
    const form = el("form", { class: "stack mt-3" },
      el("h3", { style: "font-size:0.9375rem;font-weight:700", text: "Record a repair or service visit" }),
      el("div", { class: "form-grid cols-2" },
        fieldGroup({ id: "sr-date", label: "Service date *", control: dt }),
        fieldGroup({ id: "sr-prov", label: "Provider *", control: prov }),
        fieldGroup({ id: "sr-issue", label: "Issue *", control: issue }),
        fieldGroup({ id: "sr-cost", label: `Cost (${p.currency || "INR"})`, control: cost }),
        fieldGroup({ id: "sr-out", label: "Outcome", control: outcome })
      ),
      el("button", { type: "submit", class: "btn btn-primary btn-sm", text: "Add service record" })
    );
    form.addEventListener("submit", async (e) => {
      e.preventDefault();
      const res = await api(`/api/products/${p.id}/service-records`, {
        method: "POST",
        body: { serviceDate: dt.value, providerName: prov.value.trim(), issue: issue.value.trim(), costMinor: Math.round((Number(cost.value) || 0) * 100), outcome: outcome.value.trim() },
      });
      if (res.ok) { toast("Service record added.", "ok"); app.navigate(`/products/${p.id}?tab=service`); }
      else toast(res.data.error || "Could not save record.", "error");
    });
    card.querySelector(".card-body").appendChild(form);
  }
  return card;
}

function buildClaimTab(app, p) {
  const drafts = p.claimDrafts || [];
  const issue = el("textarea", { id: "cl-issue", class: "textarea", placeholder: "Describe the fault clearly before visiting the service centre…" });
  const aiTipBox = el("div", { class: "stack" });
  const tailorBtn = el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "AI: Tailor pre-visit checklist" });
  tailorBtn.addEventListener("click", async () => {
    tailorBtn.disabled = true;
    clear(aiTipBox);
    aiTipBox.appendChild(el("p", { class: "text-sm text-muted", text: "Asking WarrantyPro AI…" }));
    const r = await api("/api/ai/tailor-checklist", { method: "POST", body: { productId: p.id, issueSummary: issue.value.trim() } });
    tailorBtn.disabled = false;
    clear(aiTipBox);
    const d = r.data || {};
    aiTipBox.appendChild(el("div", { class: "kv-box stack" },
      el("span", { class: "badge badge-info", text: d.aiUsed ? `AI Checklist · ${d.model || "openllm"}` : "Fallback notice" }),
      el("p", { class: "text-sm", style: "white-space:pre-wrap", text: d.aiUsed ? d.message : (d.fallbackLookup || d.message || "Unavailable.") })
    ));
  });

  const form = el("form", { class: "stack" },
    el("div", { class: "callout callout-info", text: "Preparing a claim creates an editable DRAFT checklist and summary to take to the service centre. It does NOT submit a claim to the manufacturer." }),
    fieldGroup({ id: "cl-issue", label: "Issue summary *", control: issue }),
    el("div", { class: "row" },
      el("button", { type: "submit", class: "btn btn-primary btn-sm", text: "Create claim draft" }),
      tailorBtn
    ),
    aiTipBox
  );
  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    const res = await api(`/api/products/${p.id}/claim-drafts`, {
      method: "POST",
      body: { issueSummary: issue.value.trim(), selectedDocumentIds: (p.documents || []).map((d) => d.id) },
    });
    if (res.ok) { toast("Claim draft created.", "ok"); app.navigate(`/products/${p.id}?tab=claim`); }
    else toast(res.data.error || "Failed.", "error");
  });

  const list = el("div", { class: "stack mt-3" });
  drafts.forEach((d) => {
    let items = [];
    try { items = JSON.parse(d.checklist_json || "[]"); } catch {}
    const checklistWrap = el("div", { class: "stack", style: "gap:2px" });
    items.forEach((ci, idx) => {
      const cb = el("input", { type: "checkbox", checked: Boolean(ci.done) });
      cb.addEventListener("change", async () => {
        items[idx] = { ...ci, done: cb.checked };
        await api(`/api/claim-drafts/${d.id}`, { method: "PATCH", body: { status: d.status, checklist: items } });
        toast("Checklist saved.", "ok");
      });
      checklistWrap.appendChild(el("label", { class: "check-row", style: "min-height:36px;padding:4px 0" }, cb, el("span", { class: "text-sm", text: ci.item })));
    });

    const refInput = el("input", { class: "input", placeholder: "Manufacturer reference # (if filed)", value: d.manufacturer_ref || "" });
    list.appendChild(el("div", { class: "kv-box stack" },
      el("div", { class: "row-between" },
        el("strong", { text: d.issue_summary }),
        el("span", { class: `badge ${d.status === "draft" ? "badge-warn" : "badge-active"}`, text: d.status === "draft" ? "Draft (not filed)" : d.status })
      ),
      checklistWrap,
      el("div", { class: "row" },
        el("a", { href: `/api/claim-drafts/${d.id}/summary`, class: "btn btn-secondary btn-sm", text: "Download summary (.txt)" }),
        d.status === "draft" ? el("button", {
          type: "button", class: "btn btn-secondary btn-sm", text: "Mark filed externally",
          onClick: async () => {
            const u = await api(`/api/claim-drafts/${d.id}`, { method: "PATCH", body: { status: "filed_externally", manufacturerRef: refInput.value.trim() || null } });
            if (u.ok) { toast("Updated to filed externally.", "ok"); app.navigate(`/products/${p.id}?tab=claim`); }
          },
        }) : null,
        el("button", {
          type: "button", class: "btn btn-danger btn-sm", text: "Delete draft",
          onClick: () => confirmDialog({
            title: "Delete claim draft?",
            message: "Remove this preparation checklist?",
            confirmLabel: "Delete",
            danger: true,
            onConfirm: async () => {
              const del = await api(`/api/claim-drafts/${d.id}`, { method: "DELETE" });
              if (del.ok) { toast("Draft deleted.", "ok"); app.navigate(`/products/${p.id}?tab=claim`); }
            },
          }),
        })
      ),
      d.status === "draft" ? refInput : (d.manufacturer_ref ? el("p", { class: "text-sm text-muted", text: `Ref: ${d.manufacturer_ref}` }) : null)
    ));
  });

  return el("div", { class: "card" },
    el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Prepare claim checklist" })),
    el("div", { class: "card-body stack" }, form, list)
  );
}

function buildAssistantTab(app, p) {
  const input = el("input", { id: "ai-q", class: "input", placeholder: "e.g. Is my screen covered? When does this expire?" });
  const output = el("div", { class: "stack mt-3" });
  const consentOn = app.user?.preferences?.aiChatConsent;

  const form = el("form", { class: "stack" },
    !consentOn ? el("div", { class: "callout callout-info" },
      el("span", { text: "AI chat consent is off. You can still run a deterministic database lookup right here, or opt in under Settings." })
    ) : null,
    el("div", { class: "row" },
      el("div", { style: "flex:1;min-width:200px" }, fieldGroup({ id: "ai-q", label: `Ask about ${p.name}`, control: input })),
      el("button", { type: "submit", class: "btn btn-primary", style: "margin-top:26px", text: "Ask" })
    ),
    el("div", { class: "pill-bar" },
      ...["Is my screen covered?", "When does warranty expire?"].map((q) => el("button", { type: "button", class: "pill", text: q, onClick: () => { input.value = q; } }))
    )
  );

  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    if (!input.value.trim()) return;
    clear(output);
    output.appendChild(el("p", { class: "text-muted", text: "Checking authorized records…" }));
    const res = await api("/api/ai/chat", { method: "POST", body: { productId: p.id, question: input.value.trim() } });
    clear(output);
    const d = res.data || {};
    if (d.aiUsed) {
      output.appendChild(el("div", { class: "kv-box stack" },
        el("span", { class: "badge badge-info", text: `AI response (${d.model || "openllm"})` }),
        el("p", { text: d.message })
      ));
    } else {
      output.appendChild(el("div", { class: "callout callout-warn stack" },
        el("strong", { text: d.status === "ai_unavailable" ? "AI unavailable" : "Using database lookup" }),
        el("span", { text: d.message || "AI is unavailable." })
      ));
      if (d.fallbackLookup) {
        output.appendChild(el("div", { class: "kv-box stack" },
          el("span", { class: "badge badge-neutral", text: "Database lookup (non-AI)" }),
          el("p", { text: d.fallbackLookup })
        ));
      }
    }
    if (Array.isArray(d.citations) && d.citations.length) {
      output.appendChild(el("div", { class: "row" },
        el("span", { class: "text-sm text-muted", text: "Source:" }),
        ...d.citations.map((c) => el("a", { href: c.path, class: "btn btn-secondary btn-sm", text: c.label, onClick: (ev) => { ev.preventDefault(); app.navigate(c.path); } }))
      ));
    }
  });

  return el("div", { class: "card" },
    el("div", { class: "card-head" }, el("h2", { class: "card-title" }, icon("messageCircle", 20), "Ask about this product")),
    el("div", { class: "card-body stack" }, form, output)
  );
}

function buildSharingTab(app, p) {
  const email = el("input", { id: "sh-email", type: "email", class: "input", required: true, placeholder: "household-member@example.com" });
  const role = el("select", { id: "sh-role", class: "select" }, el("option", { value: "viewer", text: "Viewer (read-only)" }), el("option", { value: "editor", text: "Editor (can update & log repairs)" }));
  const docChecks = (p.documents || []).map((d) => {
    const cb = el("input", { type: "checkbox", value: d.id });
    return { id: d.id, node: el("label", { class: "check-row" }, cb, el("span", { text: `Explicitly share file: ${d.original_filename}` })), cb };
  });

  const form = el("form", { class: "stack" },
    el("p", { class: "text-sm text-muted", text: "Sharing this product does NOT automatically reveal your invoices. Select specific files below only if you want to grant access." }),
    el("div", { class: "form-grid cols-2" },
      fieldGroup({ id: "sh-email", label: "Recipient account email", control: email }),
      fieldGroup({ id: "sh-role", label: "Role", control: role })
    ),
    ...docChecks.map((x) => x.node),
    el("button", { type: "submit", class: "btn btn-primary btn-sm", text: "Share product" })
  );
  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    const docIds = docChecks.filter((x) => x.cb.checked).map((x) => x.id);
    const res = await api(`/api/products/${p.id}/share`, { method: "POST", body: { email: email.value.trim(), role: role.value, documentIds: docIds } });
    if (res.ok) { toast("Sharing updated.", "ok"); app.navigate(`/products/${p.id}?tab=sharing`); }
    else toast(res.data.error || "Could not share product.", "error");
  });

  const shares = p.shares || [];
  const shareList = el("div", { class: "stack mt-3" });
  if (!shares.length) shareList.appendChild(el("p", { class: "text-muted text-sm", text: "Private — not shared with anyone." }));
  shares.forEach((s) => shareList.appendChild(el("div", { class: "kv-box row-between" },
    el("div", {},
      el("strong", { text: `${s.full_name || s.email} (${s.role})` }),
      el("div", { class: "text-sm text-muted", text: s.granted_doc_ids ? "Document access explicitly granted" : "Product info only (invoices hidden)" })
    ),
    el("button", {
      type: "button", class: "btn btn-danger btn-sm", text: "Revoke",
      onClick: async () => {
        const r = await api(`/api/products/${p.id}/shares/${s.grantee_user_id}`, { method: "DELETE" });
        if (r.ok) { toast("Access revoked immediately.", "ok"); app.navigate(`/products/${p.id}?tab=sharing`); }
      },
    })
  )));

  return el("div", { class: "card" },
    el("div", { class: "card-head" }, el("h2", { class: "card-title" }, icon("users", 20), "Product & document access")),
    el("div", { class: "card-body stack" }, form, shareList)
  );
}

// ---- Scan Invoice Workflow ----
export function renderScanPage(app) {
  const fileInput = el("input", { id: "scan-file", type: "file", accept: ".jpg,.jpeg,.png,.webp,.pdf,image/jpeg,image/png,image/webp,application/pdf", capture: "environment", class: "sr-only" });
  const allowAiCb = el("input", { type: "checkbox", checked: Boolean(app.user?.preferences?.aiExtractionConsent), disabled: !app.user?.preferences?.aiExtractionConsent || !app.meta?.aiConfigured });
  const statusArea = el("div", { class: "stack mt-3" });
  const drop = el("label", { for: "scan-file", class: "dropzone" },
    icon("scanLine", 32),
    el("strong", { text: "Drop an invoice here or click to choose" }),
    el("span", { class: "text-sm text-muted", text: "JPG, PNG, WEBP, or PDF up to 20 MB. Files are validated and stored privately." }),
    el("span", { class: "btn btn-secondary btn-sm", text: "Choose file / camera" })
  );

  let currentJob = null;
  let commitKey = null;

  async function handleFile(file) {
    if (!file) { toast("Attach a file to scan.", "warn"); return; }
    clear(statusArea);
    statusArea.appendChild(el("div", { class: "callout callout-info stack" },
      el("span", { text: `Uploading and validating ${file.name}…` }),
      el("div", { class: "progress" }, el("div", { style: "width:65%" }))
    ));
    const res = await uploadRaw("/api/scans", file, { "X-Allow-AI": String(allowAiCb.checked) });
    clear(statusArea);
    if (!res.ok) {
      statusArea.appendChild(el("div", { class: "callout callout-danger stack" },
        el("strong", { text: "Scan rejected" }),
        el("span", { text: res.data.error || "Could not process file." }),
        el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Enter manually instead", onClick: () => app.navigate("/products/new") })
      ));
      return;
    }
    currentJob = res.data.job;
    commitKey = `scan:${currentJob.id}`;
    renderDraft(res.data);
  }

  function renderDraft(payload) {
    clear(statusArea);
    const job = payload.job;
    const items = payload.items || [];

    if (job.status === "ocr_unavailable" || job.status === "failed") {
      statusArea.appendChild(el("div", { class: "callout callout-warn stack" },
        el("strong", { text: job.status === "ocr_unavailable" ? "OCR engine not installed on this server" : "Could not extract structured fields" }),
        el("p", { text: job.error_message || "Your file is saved safely." }),
        job.raw_text_extracted ? el("details", { open: true, class: "mt-1" },
          el("summary", { class: "text-sm", style: "cursor:pointer;font-weight:600", text: "Text extracted from document (copy into manual entry)" }),
          el("pre", { class: "evidence-box font-mono", style: "white-space:pre-wrap;margin-top:6px;max-height:220px;overflow:auto", text: job.raw_text_extracted })
        ) : null,
        el("div", { class: "row", style: "gap:8px;flex-wrap:wrap" },
          el("a", { href: `/api/documents/${job.document_id}?inline=true`, target: "_blank", rel: "noopener", class: "btn btn-secondary btn-sm", text: "View saved file" }),
          el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Enter details manually", onClick: () => app.navigate("/products/new") })
        )
      ));
      return;
    }

    statusArea.appendChild(el("div", { class: "callout callout-info" },
      el("span", { text: `Extracted using ${job.engine}. Review every field carefully against your original document before saving. No fabricated confidence scores are shown.` })
    ));

    const itemForms = items.map((it, idx) => {
      const sel = el("input", { type: "checkbox", checked: it.selected !== false });
      const pname = el("input", { class: "input", value: it.product_name || "" });
      const brand = el("input", { class: "input", value: it.brand || "" });
      const cat = el("select", { class: "select" },
        el("option", { value: "", text: "Select…" }),
        ...CATEGORIES.map((c) => el("option", { value: c, text: c, selected: it.category === c }))
      );
      const pdate = el("input", { type: "date", class: "input", value: it.purchase_date || "" });
      const mode = el("select", { class: "select" },
        el("option", { value: "explicit_end", text: "Explicit end date", selected: it.term_mode === "explicit_end" }),
        el("option", { value: "duration_months", text: "Duration (months)", selected: it.term_mode === "duration_months" }),
        el("option", { value: "unknown", text: "Unknown terms", selected: it.term_mode === "unknown" })
      );
      const dur = el("input", { type: "number", class: "input", value: it.duration_months || "" });
      const exp = el("input", { type: "date", class: "input", value: it.explicit_end_date || "" });

      const reasons = Array.isArray(it.reviewReasons) ? it.reviewReasons : [];
      const ev = it.evidence || {};
      const evNodes = Object.entries(ev).map(([k, v]) => el("div", { class: "text-sm", text: `${k} (page ${v.page || 1}): "${v.snippet || ""}"` }));

      const card = el("div", { class: "card" },
        el("div", { class: "card-head" },
          el("label", { class: "check-row" }, sel, el("strong", { text: `Item ${idx + 1}` })),
          it.needsReview ? el("span", { class: "badge badge-warn", text: "Needs review" }) : el("span", { class: "badge badge-active", text: "Fields found" })
        ),
        el("div", { class: "card-body stack" },
          reasons.length ? el("div", { class: "callout callout-warn stack" }, ...reasons.map((r) => el("span", { text: r }))) : null,
          el("div", { class: "form-grid cols-2" },
            fieldGroup({ id: `sc-n-${idx}`, label: "Product name *", control: pname }),
            fieldGroup({ id: `sc-b-${idx}`, label: "Brand *", control: brand }),
            fieldGroup({ id: `sc-c-${idx}`, label: "Category *", control: cat }),
            fieldGroup({ id: `sc-d-${idx}`, label: "Purchase date", control: pdate }),
            fieldGroup({ id: `sc-m-${idx}`, label: "Warranty term", control: mode }),
            fieldGroup({ id: `sc-e-${idx}`, label: "Explicit end date", control: exp }),
            fieldGroup({ id: `sc-dur-${idx}`, label: "Duration (months)", control: dur })
          ),
          evNodes.length ? el("div", { class: "evidence-box stack" }, el("strong", { text: "Supporting evidence" }), ...evNodes) : null
        )
      );

      return {
        node: card,
        read: () => ({
          id: it.id,
          selected: sel.checked,
          productName: pname.value.trim() || null,
          brand: brand.value.trim() || null,
          category: cat.value || null,
          modelNumber: it.model_number || null,
          serialNumber: it.serial_number || null,
          retailer: it.retailer || null,
          purchaseDate: pdate.value || null,
          purchasePriceMinor: it.purchase_price_minor ?? null,
          termMode: mode.value,
          durationMonths: dur.value ? Number(dur.value) : null,
          explicitEndDate: exp.value || null,
        }),
      };
    });

    const saveDraftBtn = el("button", { type: "button", class: "btn btn-secondary", text: "Save edits to draft" });
    const commitBtn = el("button", { type: "button", class: "btn btn-primary", text: "Save selected product(s)" });

    saveDraftBtn.addEventListener("click", async () => {
      const edits = itemForms.map((f) => f.read());
      const r = await api(`/api/scans/${job.id}/draft`, { method: "PUT", body: { items: edits } });
      if (r.ok) toast("Draft edits saved — safe across retries.", "ok");
      else toast(r.data.error || "Could not save draft.", "error");
    });

    commitBtn.addEventListener("click", async () => {
      commitBtn.disabled = true;
      const confirmed = itemForms.map((f) => f.read());
      const r = await api(`/api/scans/${job.id}/commit`, { method: "POST", body: { idempotencyKey: commitKey, items: confirmed } });
      commitBtn.disabled = false;
      if (!r.ok) {
        toast(r.data.error || "Could not save product(s). Your edits are preserved.", "error");
        return;
      }
      toast(r.data.deduplicated ? "Already saved (duplicate prevented)." : `Saved ${r.data.productIds.length} product(s) with invoice linked.`, "ok");
      app.navigate(r.data.productIds.length === 1 ? `/products/${r.data.productIds[0]}` : "/products");
    });

    statusArea.append(
      el("div", { class: "row-between" },
        el("a", { href: `/api/documents/${job.document_id}?inline=true`, target: "_blank", rel: "noopener", class: "btn btn-secondary btn-sm", text: "Open original document" }),
        el("div", { class: "row" }, saveDraftBtn, commitBtn)
      ),
      ...itemForms.map((x) => x.node)
    );
  }

  fileInput.addEventListener("change", () => { if (fileInput.files?.[0]) handleFile(fileInput.files[0]); });
  drop.addEventListener("dragover", (e) => { e.preventDefault(); drop.classList.add("drag-over"); });
  drop.addEventListener("dragleave", () => drop.classList.remove("drag-over"));
  drop.addEventListener("drop", (e) => {
    e.preventDefault(); drop.classList.remove("drag-over");
    if (e.dataTransfer?.files?.[0]) handleFile(e.dataTransfer.files[0]);
  });

  // Also allow pasting bill/email text directly on /scan for instant AI extraction!
  const pasteArea = el("textarea", {
    id: "scan-paste",
    class: "textarea",
    style: "min-height:110px",
    placeholder: "Paste invoice text, Amazon/Flipkart order confirmation email, or warranty card terms…",
  });
  const pasteBtn = el("button", { type: "button", class: "btn btn-primary btn-sm" }, icon("scanLine", 18), "Extract from text with AI");
  pasteBtn.addEventListener("click", async () => {
    const raw = pasteArea.value.trim();
    if (!raw) { toast("Paste bill text first.", "warn"); return; }
    pasteBtn.disabled = true;
    clear(statusArea);
    statusArea.appendChild(el("div", { class: "callout callout-info", text: "Extracting items from pasted text…" }));
    const res = await api("/api/ai/autofill", { method: "POST", body: { text: raw, allowAi: true } });
    pasteBtn.disabled = false;
    clear(statusArea);
    const d = res.data || {};
    if (!res.ok || !(d.items || []).length) {
      statusArea.appendChild(el("div", { class: "callout callout-warn", text: d.error || "Could not extract items from text." }));
      return;
    }
    statusArea.appendChild(el("div", { class: "callout callout-ok" },
      el("span", { text: `Extracted ${d.items.length} item(s) via ${d.aiUsed ? `AI (${d.model})` : d.engine}. Review and save each item below.` })
    ));
    d.items.forEach((it, idx) => {
      const pname = el("input", { class: "input", value: it.productName || "" });
      const brand = el("input", { class: "input", value: it.brand || "" });
      const cat = el("select", { class: "select" }, ...CATEGORIES.map((c) => el("option", { value: c, text: c, selected: it.category === c })));
      const pdate = el("input", { type: "date", class: "input", value: it.purchaseDate || "" });
      const mode = el("select", { class: "select" },
        el("option", { value: "explicit_end", text: "Explicit end date", selected: it.termMode === "explicit_end" }),
        el("option", { value: "duration_months", text: "Duration (months)", selected: it.termMode === "duration_months" }),
        el("option", { value: "unknown", text: "Unknown terms", selected: it.termMode === "unknown" })
      );
      const exp = el("input", { type: "date", class: "input", value: it.explicitEndDate || "" });
      const dur = el("input", { type: "number", class: "input", value: it.durationMonths || "" });
      const saveBtn = el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Save product" });
      saveBtn.addEventListener("click", async () => {
        saveBtn.disabled = true;
        const sv = await api("/api/products", {
          method: "POST",
          body: {
            name: pname.value.trim(),
            brand: brand.value.trim(),
            category: cat.value,
            modelNumber: it.modelNumber || null,
            serialNumber: it.serialNumber || null,
            retailer: it.retailer || null,
            purchaseDate: pdate.value || null,
            purchasePriceMinor: it.purchasePriceMinor ?? null,
            termMode: mode.value,
            explicitEndDate: mode.value === "explicit_end" ? (exp.value || null) : null,
            durationMonths: mode.value === "duration_months" ? (Number(dur.value) || null) : null,
            coverageSummary: it.coverageSummary || null,
            exclusions: it.exclusions || null,
          },
        });
        if (sv.ok) {
          saveBtn.textContent = "Saved";
          toast(`Saved ${pname.value.trim()}.`, "ok");
        } else {
          saveBtn.disabled = false;
          toast(sv.data.error || "Could not save item.", "error");
        }
      });
      statusArea.appendChild(el("div", { class: "card" },
        el("div", { class: "card-head" }, el("strong", { text: `Extracted Item ${idx + 1}` }), saveBtn),
        el("div", { class: "card-body form-grid cols-2" },
          fieldGroup({ id: `pt-n-${idx}`, label: "Product name *", control: pname }),
          fieldGroup({ id: `pt-b-${idx}`, label: "Brand *", control: brand }),
          fieldGroup({ id: `pt-c-${idx}`, label: "Category *", control: cat }),
          fieldGroup({ id: `pt-d-${idx}`, label: "Purchase date", control: pdate }),
          fieldGroup({ id: `pt-m-${idx}`, label: "Warranty term", control: mode }),
          fieldGroup({ id: `pt-e-${idx}`, label: "Explicit end date", control: exp }),
          fieldGroup({ id: `pt-dur-${idx}`, label: "Duration (months)", control: dur })
        )
      ));
    });
  });

  return el("div", {},
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: "Scan invoice" }), el("p", { class: "page-sub", text: "Upload a receipt/PDF or paste bill text to extract details with AI and review them." })),
      el("button", { type: "button", class: "btn btn-secondary btn-sm", text: "Enter manually instead", onClick: () => app.navigate("/products/new") })
    ),
    el("div", { class: "card" }, el("div", { class: "card-body stack" },
      fileInput,
      drop,
      el("div", { class: "row" },
        el("button", { type: "button", class: "btn btn-secondary btn-sm", onClick: () => openCameraModal((file) => handleFile(file)) }, icon("scanLine", 18), "Open live camera")
      ),
      el("label", { class: "check-row" },
        allowAiCb,
        el("span", { class: "text-sm", text: app.meta?.aiConfigured
          ? "Allow optional OpenLLM structuring of redacted invoice text (requires AI extraction consent in Settings)."
          : "Optional OpenLLM structuring is unavailable (not configured). Selectable PDF text & OCR still work locally." })
      )
    )),
    el("div", { class: "card" },
      el("div", { class: "card-head" }, el("h2", { class: "card-title", text: "Or paste bill / warranty email text" })),
      el("div", { class: "card-body stack" },
        fieldGroup({ id: "scan-paste", label: "Receipt, invoice, or email text", control: pasteArea }),
        pasteBtn
      )
    ),
    statusArea
  );
}
