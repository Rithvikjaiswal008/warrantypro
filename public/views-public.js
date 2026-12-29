import { el, clear, fieldGroup, statusBadge } from "./ui.js";
import { icon, logoMark } from "./icons.js";
import { api } from "./api.js";

const SAMPLE_PREVIEW_ITEMS = [
  {
    name: "LG OLED TV 55\"",
    brand: "LG",
    category: "TV",
    status: "expiring",
    statusLabel: "Expiring soon",
    end: "18 Aug 2026",
    countdown: "7 days left",
    source: "Printed end date",
    docs: "Purchase invoice (PDF, 2 pages)",
    checklist: ["Purchase invoice saved", "Model OLED55C4 recorded", "Defect photo recommended before visit"],
  },
  {
    name: "Samsung Galaxy S24",
    brand: "Samsung",
    category: "Mobile",
    status: "active",
    statusLabel: "Active",
    end: "15 Jan 2028",
    countdown: "523 days left",
    source: "Estimated (24 mo, clamped)",
    docs: "Tax invoice (PDF, 1 page)",
    checklist: ["Back up device before service", "Warranty card not yet uploaded"],
  },
  {
    name: "Sony WH-1000XM5",
    brand: "Sony",
    category: "Audio",
    status: "unknown",
    statusLabel: "Needs review",
    end: "Unknown",
    countdown: "Add warranty terms",
    source: "Unknown terms",
    docs: "No document attached yet",
    checklist: ["Upload warranty card to check coverage dates"],
  },
];

function publicShell(app, activePath, content) {
  const header = el("header", { class: "pub-header" },
    el("div", { class: "pub-header-inner" },
      el("a", { href: "/", class: "brand", onClick: (e) => { e.preventDefault(); app.navigate("/"); } },
        logoMark(32), el("span", { text: "WarrantyPro" })
      ),
      el("nav", { class: "pub-nav", "aria-label": "Public navigation" },
        el("a", { href: "/help", class: "btn btn-ghost btn-sm hide-xs", "aria-current": activePath === "/help" ? "page" : null, text: "Help", onClick: (e) => { e.preventDefault(); app.navigate("/help"); } }),
        el("button", { type: "button", class: "btn-icon", "aria-label": "Toggle color theme", onClick: () => app.toggleTheme() }, icon(app.theme === "dark" ? "sun" : "moon", 20)),
        app.user
          ? el("a", { href: "/app", class: "btn btn-primary btn-sm", text: "Open vault", onClick: (e) => { e.preventDefault(); app.navigate("/app"); } })
          : [
              el("a", { href: "/login", class: "btn btn-secondary btn-sm", text: "Sign in", onClick: (e) => { e.preventDefault(); app.navigate("/login"); } }),
              el("a", { href: "/signup", class: "btn btn-primary btn-sm hide-xs", text: "Add your first product", onClick: (e) => { e.preventDefault(); app.navigate("/signup?next=/products/new"); } }),
            ]
      )
    )
  );

  const footer = el("footer", { class: "pub-footer" },
    el("div", { class: "pub-footer-inner" },
      el("div", {}, el("strong", { text: "WarrantyPro" }), el("span", { text: " — Private household warranty vault. Default locale: en-IN · INR · Asia/Kolkata." })),
      el("nav", { class: "pub-footer-links", "aria-label": "Footer navigation" },
        el("a", { href: "/help", text: "Help & FAQ", onClick: (e) => { e.preventDefault(); app.navigate("/help"); } }),
        el("a", { href: "/contact", text: "Contact", onClick: (e) => { e.preventDefault(); app.navigate("/contact"); } }),
        el("a", { href: "/privacy", text: "Privacy", onClick: (e) => { e.preventDefault(); app.navigate("/privacy"); } }),
        el("a", { href: "/terms", text: "Terms", onClick: (e) => { e.preventDefault(); app.navigate("/terms"); } })
      )
    )
  );

  return el("div", {}, header, el("main", { id: "main-content", class: "pub-main", tabindex: "-1" }, content), footer);
}

export async function renderLanding(app) {
  let selectedIdx = 0;
  const detailBox = el("div", { class: "preview-detail" });
  const itemBtns = [];

  function syncPreview() {
    const it = SAMPLE_PREVIEW_ITEMS[selectedIdx];
    itemBtns.forEach((b, idx) => b.setAttribute("aria-pressed", String(idx === selectedIdx)));
    clear(detailBox);
    detailBox.append(
      el("div", { class: "row-between mb-2" },
        el("strong", { text: `${it.name} · ${it.brand}` }),
        statusBadge(it.status, it.statusLabel)
      ),
      el("p", { class: "text-sm", text: `Warranty ends: ${it.end} (${it.countdown}) — Source: ${it.source}` }),
      el("p", { class: "text-sm mt-2", text: `Documents: ${it.docs}` }),
      el("p", { class: "text-sm mt-2", text: `Claim checklist: ${it.checklist.join(" · ")}` })
    );
  }

  SAMPLE_PREVIEW_ITEMS.forEach((it, idx) => {
    const btn = el("button", {
      type: "button",
      class: "preview-item",
      "aria-pressed": String(idx === 0),
      onClick: () => { selectedIdx = idx; syncPreview(); },
    },
      el("div", {},
        el("div", { style: "font-weight:700", text: it.name }),
        el("div", { class: "text-sm text-muted", text: `${it.brand} · ${it.countdown}` })
      ),
      statusBadge(it.status, it.statusLabel)
    );
    itemBtns.push(btn);
  });
  syncPreview();

  const previewCard = el("section", { id: "how-it-works-preview", class: "preview-shell", "aria-label": "Interactive sample warranty vault preview" },
    el("div", { class: "preview-banner" },
      el("span", { text: "Sample Preview (Illustrative Data Only)" }),
      el("span", { class: "badge badge-info", text: "Demo" })
    ),
    el("div", { class: "preview-body" }, ...itemBtns, detailBox)
  );

  const faqWrap = el("div", { class: "mt-3" });
  const faqResp = await api("/api/help/faqs");
  const faqs = faqResp.ok ? (faqResp.data.faqs || []).slice(0, 5) : [];
  faqs.forEach((f) => {
    faqWrap.appendChild(el("details", { class: "faq-item" },
      el("summary", { text: f.q }),
      el("p", { text: f.a })
    ));
  });

  const body = el("div", {},
    el("section", { class: "hero" },
      el("div", {},
        el("h1", { text: "Find your invoice before you need a repair." }),
        el("p", { class: "hero-sub", text: "Keep receipts together, check warranty dates and get a reminder before coverage ends." }),
        el("div", { class: "hero-actions" },
          el("a", {
            href: "/signup?next=/products/new",
            class: "btn btn-primary",
            text: "Add your first product",
            onClick: (e) => { e.preventDefault(); app.navigate(app.user ? "/products/new" : "/signup?next=/products/new"); },
          }),
          el("button", {
            type: "button",
            class: "btn btn-secondary",
            text: "See how it works",
            onClick: () => document.getElementById("how-it-works-preview")?.scrollIntoView({ behavior: "smooth" }),
          })
        ),
        el("p", { class: "text-sm text-muted mt-3", text: "Private by default. New accounts start empty — add your own items manually or by uploading a bill." })
      ),
      previewCard
    ),

    el("section", { class: "section", "aria-labelledby": "steps-heading" },
      el("h2", { id: "steps-heading", class: "section-title", text: "Three simple steps" }),
      el("p", { class: "section-sub", text: "Built to answer three questions quickly on your phone: when coverage ends, where the invoice is, and what to take to the service centre." }),
      el("div", { class: "grid-3" },
        el("div", { class: "card" }, el("div", { class: "card-body stack" },
          icon("upload", 24),
          el("h3", { text: "1. Save the receipt" }),
          el("p", { class: "text-sm text-muted", text: "Upload a JPG, PNG, or PDF invoice (up to 20 MB) or enter purchase and warranty dates manually. Every source date stays clearly labelled." })
        )),
        el("div", { class: "card" }, el("div", { class: "card-body stack" },
          icon("bell", 24),
          el("h3", { text: "2. Get timely reminders" }),
          el("p", { class: "text-sm text-muted", text: "Track coverage in your local timezone with configurable 30, 14, 7, and 1 day alerts. Unknown terms prompt review instead of guessing 12 months." })
        )),
        el("div", { class: "card" }, el("div", { class: "card-body stack" },
          icon("wrench", 24),
          el("h3", { text: "3. Prepare for service" }),
          el("p", { class: "text-sm text-muted", text: "Open your invoice in seconds, log repair costs, and download a claim checklist before visiting an authorised service centre." })
        ))
      )
    ),

    el("section", { class: "section", "aria-labelledby": "privacy-heading" },
      el("div", { class: "card" }, el("div", { class: "card-body grid-2" },
        el("div", { class: "stack" },
          icon("shield", 24),
          el("h2", { id: "privacy-heading", class: "section-title", text: "Private by design" }),
          el("p", { class: "text-muted", text: "Your products and invoices belong only to you. Sharing one item with a household member never exposes the full invoice unless you grant explicit access to that file." })
        ),
        el("div", { class: "stack text-sm text-muted" },
          el("p", { text: "• Manual entry, document storage, search, and reminders work independently of AI." }),
          el("p", { text: "• Optional AI features require explicit opt-in consent and redact unnecessary contact and serial details." }),
          el("p", { text: "• Export your records as JSON or delete your account and linked files anytime after password re-authentication." })
        )
      ))
    ),

    el("section", { class: "section", "aria-labelledby": "faq-heading" },
      el("h2", { id: "faq-heading", class: "section-title", text: "Frequently asked questions" }),
      faqWrap,
      el("div", { class: "mt-3" },
        el("a", { href: "/help", class: "btn btn-secondary btn-sm", text: "Visit full Help Center", onClick: (e) => { e.preventDefault(); app.navigate("/help"); } })
      )
    )
  );

  return publicShell(app, "/", body);
}

export async function renderStaticDoc(app, kind) {
  const titles = {
    "/privacy": ["Privacy Notice", "How WarrantyPro handles your records, receipts, and privacy choices."],
    "/terms": ["Terms of Service", "Draft pilot terms — flagged for qualified Indian legal review prior to public launch."],
    "/contact": ["Contact WarrantyPro", "Reach the team using configured support channels only."],
  };
  const [title, subtitle] = titles[kind] || ["Information", ""];
  let body;

  if (kind === "/privacy") {
    body = el("div", { class: "stack-lg" },
      el("div", { class: "callout callout-info", text: "Review notice: India-specific privacy disclosures (DPDP Act 2023) should be reviewed by qualified legal counsel before public launch." }),
      el("div", { class: "card" }, el("div", { class: "card-body stack" },
        el("h2", { text: "What we store" }),
        el("p", { class: "text-muted", text: "Account credentials (PBKDF2-SHA256 hashed), profile preferences (region, locale, currency, timezone), products, warranty dates, uploaded documents stored privately, service records, claim checklists, and support tickets you choose to create." }),
        el("h2", { text: "What we keep out of analytics and logs" }),
        el("p", { class: "text-muted", text: "Invoice text, uploaded file contents, chat messages, serial numbers, and personal contact details are excluded from operational analytics and redacted from error logs." }),
        el("h2", { text: "Retention, export, and deletion" }),
        el("p", { class: "text-muted", text: "You can toggle channel and AI consents, export your records as JSON, or permanently delete your account and linked files from Settings after confirming your password." })
      ))
    );
  } else if (kind === "/terms") {
    body = el("div", { class: "stack-lg" },
      el("div", { class: "callout callout-warn", text: "Pre-launch draft: Have qualified counsel review consumer protection, warranty disclaimer, and partner terms for India before going live." }),
      el("div", { class: "card" }, el("div", { class: "card-body stack" },
        el("h2", { text: "Informational warranty tracking" }),
        el("p", { class: "text-muted", text: "WarrantyPro helps you organize receipts and track warranty deadlines. Estimated dates computed from purchase duration are subject to actual manufacturer or retailer contract terms." }),
        el("h2", { text: "Claims and repairs" }),
        el("p", { class: "text-muted", text: "WarrantyPro never promises claim approval. Preparing a claim generates a draft checklist and summary for you to submit directly to the manufacturer or authorised service centre." })
      ))
    );
  } else {
    const email = app.meta?.supportContactEmail;
    body = el("div", { class: "card" }, el("div", { class: "card-body stack" },
      el("h2", { text: "Support channels" }),
      email
        ? el("p", {}, el("strong", { text: "Email: " }), el("a", { href: `mailto:${email}`, text: email }))
        : el("p", { class: "text-muted", text: "A public support email address has not been configured yet in this environment. Set SUPPORT_CONTACT_EMAIL in deployment configuration before launch." }),
      el("p", { class: "text-sm text-muted", text: "Signed-in users can also submit a support ticket directly from Help -> Support Tickets with a linked product and attachments." }),
      el("div", { class: "row mt-2" },
        el("a", { href: "/help", class: "btn btn-secondary btn-sm", text: "Search Help Center", onClick: (e) => { e.preventDefault(); app.navigate("/help"); } }),
        el("a", { href: app.user ? "/help/tickets" : "/login", class: "btn btn-primary btn-sm", text: app.user ? "Open Support Tickets" : "Sign in for Tickets", onClick: (e) => { e.preventDefault(); app.navigate(app.user ? "/help/tickets" : "/login"); } })
      )
    ));
  }

  return publicShell(app, kind, el("div", {},
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: title }), el("p", { class: "page-sub", text: subtitle }))
    ),
    body
  ));
}

export async function renderPublicHelp(app) {
  const input = el("input", { id: "pub-help-q", type: "search", class: "input", placeholder: "Search FAQs (e.g. expiry, invoice, sharing, delete)…" });
  const results = el("div", { class: "stack mt-3" });

  async function runSearch() {
    const resp = await api(`/api/help/faqs?q=${encodeURIComponent(input.value.trim())}`);
    clear(results);
    const list = resp.ok ? resp.data.faqs || [] : [];
    if (!list.length) {
      results.appendChild(el("p", { class: "text-muted", text: "No matching help articles found." }));
      return;
    }
    list.forEach((f) => results.appendChild(
      el("details", { class: "faq-item", open: Boolean(input.value.trim()) },
        el("summary", { text: f.q }),
        el("p", { text: f.a })
      )
    ));
  }
  input.addEventListener("input", runSearch);
  await runSearch();

  const content = el("div", {},
    el("div", { class: "page-head" },
      el("div", {}, el("h1", { class: "page-title", text: "Help Center" }), el("p", { class: "page-sub", text: "Search guides and frequently asked questions." })),
      app.user ? el("a", { href: "/help/tickets", class: "btn btn-primary btn-sm", text: "Support Tickets", onClick: (e) => { e.preventDefault(); app.navigate("/help/tickets"); } }) : null
    ),
    fieldGroup({ id: "pub-help-q", label: "Search help", control: input }),
    results
  );
  return app.user ? content : publicShell(app, "/help", content);
}
