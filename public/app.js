import { el, clear, btnIcon, openModal, toast } from "./ui.js";
import { icon, logoMark } from "./icons.js";
import { api, setCsrfToken } from "./api.js";
import { renderLanding, renderPublicHelp, renderStaticDoc } from "./views-public.js";
import { renderLogin, renderSignup, renderVerifyEmail, renderResetPassword, renderMfaChallenge } from "./views-auth.js";
import { renderDashboard, renderProductsList, renderProductForm, renderProductDetail, renderScanPage } from "./views-app.js";
import { renderReminders, renderHousehold, renderTickets, renderSettings, renderOps } from "./views-account.js";
import { renderInsights, renderServiceCenters, renderBooking, renderExtensions, renderCommunity } from "./views-extra.js";
import { renderIntegrations } from "./views-integrations.js";

const app = {
  user: null,
  meta: null,
  mfaVerified: false,
  theme: "light",
  unreadCount: 0,
  notifBadgeEls: [],

  applyTheme(next) {
    this.theme = next === "dark" ? "dark" : "light";
    document.documentElement.setAttribute("data-theme", this.theme);
    try { localStorage.setItem("wp_theme", this.theme); } catch {}
  },

  toggleTheme() {
    this.applyTheme(this.theme === "dark" ? "light" : "dark");
    if (this.user) {
      api("/api/settings/profile", { method: "PATCH", body: { theme: this.theme } });
    }
    this.renderCurrent();
  },

  setUnreadCount(n) {
    this.unreadCount = n || 0;
    this.renderBadgeUpdates();
  },

  renderBadgeUpdates() {
    document.querySelectorAll("[data-unread-badge]").forEach((node) => {
      if (this.unreadCount > 0) {
        node.textContent = this.unreadCount > 99 ? "99+" : String(this.unreadCount);
        node.style.display = "inline-flex";
      } else {
        node.style.display = "none";
      }
    });
  },

  async refreshMe() {
    const res = await api("/api/auth/me");
    if (res.ok && res.data.user) {
      this.user = res.data.user;
      this.mfaVerified = Boolean(res.data.mfaVerified);
      setCsrfToken(res.data.csrfToken);
      if (this.user.theme === "dark" || this.user.theme === "light") this.applyTheme(this.user.theme);
      return true;
    }
    this.user = null;
    setCsrfToken(null);
    return false;
  },

  openAddSheet() {
    let close = () => {};
    close = openModal({
      title: "Add product",
      sheet: window.innerWidth < 960,
      body: el("div", { class: "stack" },
        el("button", {
          type: "button", class: "btn btn-primary btn-block",
          onClick: () => { close(); this.navigate("/scan"); },
        }, icon("scanLine", 20), "Scan invoice"),
        el("button", {
          type: "button", class: "btn btn-secondary btn-block",
          onClick: () => { close(); this.navigate("/products/new"); },
        }, icon("fileText", 20), "Enter manually")
      ),
    });
  },

  navigate(href) {
    window.history.pushState({}, "", href);
    this.renderCurrent();
    window.scrollTo({ top: 0, behavior: "instant" });
  },

  async logout() {
    await api("/api/auth/logout", { method: "POST" });
    this.user = null;
    this.mfaVerified = false;
    setCsrfToken(null);
    toast("Signed out securely.", "ok");
    this.navigate("/");
  },

  async renderCurrent() {
    const root = document.getElementById("root");
    const path = window.location.pathname || "/";
    const params = new URLSearchParams(window.location.search || "");

    const publicOnlyAuth = ["/login", "/signup", "/verify-email", "/reset-password"];
    const publicInfo = ["/", "/privacy", "/terms", "/contact", "/help"];
    const isProtected = !publicInfo.includes(path) && !publicOnlyAuth.includes(path);

    if (isProtected && !this.user) {
      window.history.replaceState({}, "", `/login?next=${encodeURIComponent(path + window.location.search)}`);
      clear(root);
      root.appendChild(renderLogin(this, new URLSearchParams(`next=${encodeURIComponent(path + window.location.search)}`)));
      return;
    }

    let viewNode;
    if (path === "/") viewNode = await renderLanding(this);
    else if (path === "/privacy" || path === "/terms" || path === "/contact") viewNode = await renderStaticDoc(this, path);
    else if (path === "/help") viewNode = await renderPublicHelp(this);
    else if (path === "/login") viewNode = renderLogin(this, params);
    else if (path === "/signup") viewNode = renderSignup(this, params);
    else if (path === "/verify-email") viewNode = renderVerifyEmail(this, params);
    else if (path === "/reset-password") viewNode = renderResetPassword(this, params);
    else if (path === "/mfa") viewNode = renderMfaChallenge(this, params);
    else if (path === "/app") viewNode = await renderDashboard(this);
    else if (path === "/products") viewNode = await renderProductsList(this, params);
    else if (path === "/products/new") viewNode = await renderProductForm(this, null);
    else if (/^\/products\/[^/]+\/edit$/.test(path)) viewNode = await renderProductForm(this, path.split("/")[2]);
    else if (/^\/products\/[^/]+$/.test(path)) viewNode = await renderProductDetail(this, path.split("/")[2], params);
    else if (path === "/scan") viewNode = renderScanPage(this);
    else if (path === "/insights") viewNode = await renderInsights(this);
    else if (path === "/service-centers") viewNode = await renderServiceCenters(this);
    else if (path === "/booking") viewNode = await renderBooking(this, params);
    else if (path === "/extensions") viewNode = await renderExtensions(this);
    else if (path === "/community") viewNode = await renderCommunity(this);
    else if (path === "/integrations") viewNode = await renderIntegrations(this);
    else if (path === "/reminders") viewNode = await renderReminders(this);
    else if (path === "/household") viewNode = await renderHousehold(this);
    else if (path === "/help/tickets") viewNode = await renderTickets(this);
    else if (path === "/settings") viewNode = await renderSettings(this);
    else if (path === "/ops") viewNode = await renderOps(this);
    else viewNode = el("div", { class: "card" }, el("div", { class: "empty-state" },
      el("h1", { text: "Page not found" }),
      el("a", { href: this.user ? "/app" : "/", class: "btn btn-primary", text: "Go home", onClick: (e) => { e.preventDefault(); this.navigate(this.user ? "/app" : "/"); } })
    ));

    clear(root);
    if (!navigator.onLine) {
      root.appendChild(el("div", { class: "offline-bar", role: "alert", text: "You appear to be offline. Saved changes cannot sync until your connection returns." }));
    }

    if (this.user && !publicOnlyAuth.includes(path) && path !== "/mfa" && path !== "/" && path !== "/privacy" && path !== "/terms" && path !== "/contact") {
      root.appendChild(this.buildAppShell(path, viewNode));
    } else {
      root.appendChild(viewNode);
    }
    this.renderBadgeUpdates();
  },

  openAiDrawer() {
    const existing = document.querySelector(".ai-drawer-backdrop");
    if (existing) { existing.remove(); return; }
    const msgs = el("div", { class: "ai-drawer-body" });
    const input = el("input", { type: "text", class: "input", placeholder: "Ask about expiry, screen damage, repairs…" });
    const consentOn = Boolean(this.user?.preferences?.aiChatConsent);

    const addMsg = (cls, text, badgeText, citations) => {
      const node = el("div", { class: `ai-msg ${cls}` },
        badgeText ? el("div", { class: "mb-2" }, el("span", { class: `badge ${cls === "bot" ? "badge-info" : "badge-neutral"}`, text: badgeText })) : null,
        el("div", { text }),
        Array.isArray(citations) && citations.length
          ? el("div", { class: "row mt-2" }, ...citations.map((c) => el("button", {
              type: "button", class: "btn btn-secondary btn-sm", text: c.label,
              onClick: () => { close(); this.navigate(c.path); },
            })))
          : null
      );
      msgs.appendChild(node);
      msgs.scrollTop = msgs.scrollHeight;
    };

    const close = () => {
      document.removeEventListener("keydown", onKey);
      backdrop.remove();
    };
    const onKey = (e) => { if (e.key === "Escape") close(); };
    document.addEventListener("keydown", onKey);

    addMsg("bot", this.meta?.aiConfigured
      ? "Hi! I’m WarrantyPro AI. Ask me when warranties expire, whether a defect is covered under your saved terms, or how to prepare for a service centre visit."
      : "OpenLLM is not configured right now — I can still run deterministic database lookups on your saved products.",
      this.meta?.aiConfigured ? "Live AI Ready" : "Database Lookup");

    if (!consentOn && this.meta?.aiConfigured) {
      const enableBtn = el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Enable AI Assistant (record consent)" });
      enableBtn.addEventListener("click", async () => {
        const r = await api("/api/ai/consent", { method: "POST", body: { aiChatConsent: true, aiExtractionConsent: true } });
        if (r.ok) { this.user = r.data.user; enableBtn.remove(); toast("AI consent enabled.", "ok"); }
      });
      msgs.appendChild(el("div", { class: "callout callout-info stack" },
        el("span", { text: "Opt in before sending redacted product summaries to the configured LLM endpoint." }),
        enableBtn
      ));
    }

    async function send(q) {
      const text = (q ?? input.value).trim();
      if (!text) return;
      input.value = "";
      addMsg("user", text);
      const typing = el("div", { class: "ai-msg bot text-muted", text: "Thinking…" });
      msgs.appendChild(typing);
      msgs.scrollTop = msgs.scrollHeight;
      const r = await api("/api/ai/chat", { method: "POST", body: { question: text } });
      typing.remove();
      const d = r.data || {};
      if (d.aiUsed) addMsg("bot", d.message, `AI · ${d.model || "openllm"}`, d.citations);
      else addMsg("bot", d.fallbackLookup || d.message || "Unavailable.", d.status === "ai_unavailable" ? "AI unavailable · DB lookup" : "Database lookup", d.citations);
    }

    const form = el("form", { class: "row" },
      el("div", { style: "flex:1" }, input),
      el("button", { type: "submit", class: "btn btn-primary", text: "Send" })
    );
    form.addEventListener("submit", (e) => { e.preventDefault(); send(); });

    const sugs = el("div", { class: "pill-bar" },
      ...["Which warranties expire soon?", "Is my iPhone screen covered?", "What should I bring for LG TV?"].map((s) =>
        el("button", { type: "button", class: "pill", style: "min-height:34px;font-size:0.8rem", text: s, onClick: () => send(s) })
      )
    );

    const backdrop = el("div", { class: "ai-drawer-backdrop", role: "presentation" },
      el("aside", { class: "ai-drawer", role: "dialog", "aria-modal": "true", "aria-label": "WarrantyPro AI Assistant" },
        el("div", { class: "ai-drawer-head" },
          el("div", {}, el("strong", { text: "WarrantyPro AI" }), el("div", { style: "font-size:0.75rem;opacity:0.85", text: this.meta?.aiConfigured ? "Source-grounded · Redacted context" : "Fallback lookup mode" })),
          btnIcon("Close assistant", "x", close)
        ),
        msgs,
        el("div", { class: "ai-drawer-foot" }, sugs, form)
      )
    );
    backdrop.addEventListener("click", (e) => { if (e.target === backdrop) close(); });
    document.body.appendChild(backdrop);
    input.focus();
  },

  buildAppShell(path, content) {
    const isActive = (p) => path === p || (p !== "/app" && path.startsWith(p + "/"));

    const sideLinks = [
      ["/app", "Home", "house"],
      ["/products", "Products", "package"],
      ["/scan", "Scan Invoice", "scanLine"],
      ["/insights", "Insights", "barChart"],
      ["/reminders", "Reminders", "bell"],
      ["/household", "Household", "users"],
      ["/help", "Help", "lifeBuoy"],
    ];
    if (this.meta?.partnersEnabled) {
      sideLinks.push(["/service-centers", "Service Centres", "wrench"]);
      sideLinks.push(["/booking", "Book Repair", "fileText"]);
      sideLinks.push(["/extensions", "Extensions", "shield"]);
    }
    if (this.meta?.communityEnabled) {
      sideLinks.push(["/community", "Community", "messageCircle"]);
    }
    sideLinks.push(["/ops", "Operations", "shield"]);
    sideLinks.push(["/integrations", "Integrations", "ellipsis"]);

    const openNavDrawer = () => {
      const existing = document.querySelector(".nav-drawer-backdrop");
      if (existing) { existing.remove(); return; }
      const close = () => {
        document.removeEventListener("keydown", onKey);
        backdrop.remove();
      };
      const onKey = (e) => { if (e.key === "Escape") close(); };
      document.addEventListener("keydown", onKey);
      const backdrop = el("div", { class: "nav-drawer-backdrop", role: "presentation" },
        el("aside", { class: "nav-drawer", role: "dialog", "aria-modal": "true", "aria-label": "All navigation options" },
          el("div", { class: "row-between", style: "padding:4px 8px 16px;margin-bottom:8px;border-bottom:1px solid rgba(255,255,255,0.12)" },
            el("a", { href: "/app", class: "brand", style: "color:#fff", onClick: (e) => { e.preventDefault(); close(); this.navigate("/app"); } }, logoMark(28), el("span", { text: "WarrantyPro" })),
            el("button", { type: "button", class: "btn-icon", style: "color:#fff", "aria-label": "Close menu", onClick: close }, icon("x", 20))
          ),
          el("nav", { class: "side-nav" },
            ...sideLinks.map(([href, label, ico]) => el("a", {
              href, class: "side-link", "aria-current": isActive(href) ? "page" : null,
              onClick: (e) => { e.preventDefault(); close(); this.navigate(href); },
            }, icon(ico, 20), label))
          ),
          el("div", { class: "side-footer" },
            el("a", { href: "/settings", class: "side-link", "aria-current": isActive("/settings") ? "page" : null, onClick: (e) => { e.preventDefault(); close(); this.navigate("/settings"); } }, icon("settings", 20), "Settings"),
            el("button", { type: "button", class: "side-link", onClick: () => { close(); this.logout(); } }, icon("logOut", 20), "Sign out")
          )
        )
      );
      backdrop.addEventListener("click", (e) => { if (e.target === backdrop) close(); });
      document.body.appendChild(backdrop);
    };

    const sidebar = el("aside", { class: "app-sidebar", "aria-label": "Primary navigation" },
      el("a", { href: "/app", class: "brand", onClick: (e) => { e.preventDefault(); this.navigate("/app"); } }, logoMark(32), el("span", { text: "WarrantyPro" })),
      el("nav", { class: "side-nav" },
        ...sideLinks.map(([href, label, ico]) => el("a", {
          href, class: "side-link", "aria-current": isActive(href) ? "page" : null,
          onClick: (e) => { e.preventDefault(); this.navigate(href); },
        }, icon(ico, 20), label))
      ),
      el("div", { class: "side-footer" },
        el("a", { href: "/settings", class: "side-link", "aria-current": isActive("/settings") ? "page" : null, onClick: (e) => { e.preventDefault(); this.navigate("/settings"); } }, icon("settings", 20), "Settings"),
        el("button", { type: "button", class: "side-link", onClick: () => this.logout() }, icon("logOut", 20), "Sign out")
      )
    );

    const searchInput = el("input", { type: "search", placeholder: "Search warranties…", "aria-label": "Search warranties" });
    searchInput.addEventListener("keydown", (e) => {
      if (e.key === "Enter") {
        const q = searchInput.value.trim();
        this.navigate(q ? `/products?q=${encodeURIComponent(q)}` : "/products");
      }
    });

    const bellBadge = el("span", { class: "badge-count", "data-unread-badge": "1", style: this.unreadCount > 0 ? "display:inline-flex" : "display:none", text: String(this.unreadCount) });
    const header = el("header", { class: "app-header" },
      el("button", { type: "button", class: "btn-icon mobile-menu-btn", "aria-label": "Open menu", title: "All features", onClick: openNavDrawer }, icon("menu", 22)),
      el("a", { href: "/app", class: "brand header-brand-mobile", onClick: (e) => { e.preventDefault(); this.navigate("/app"); } }, logoMark(28), el("span", { text: "WarrantyPro" })),
      el("div", { class: "header-search" },
        el("span", { class: "search-ico" }, icon("search", 18)),
        searchInput
      ),
      el("div", { class: "header-actions" },
        btnIcon("Ask WarrantyPro AI", "messageCircle", () => this.openAiDrawer()),
        btnIcon("Toggle color theme", this.theme === "dark" ? "sun" : "moon", () => this.toggleTheme()),
        el("button", {
          type: "button", class: "btn-icon", "aria-label": "Notifications", title: "Reminders",
          onClick: () => this.navigate("/reminders"),
        }, icon("bell", 20), bellBadge),
        btnIcon("Account settings", "user", () => this.navigate("/settings"))
      )
    );

    const bottomNav = el("nav", { class: "bottom-nav", "aria-label": "Mobile navigation" },
      el("a", { href: "/app", class: `bn-item${isActive("/app") ? " active" : ""}`, "aria-current": isActive("/app") ? "page" : null, onClick: (e) => { e.preventDefault(); this.navigate("/app"); } }, icon("house", 22), "Home"),
      el("a", { href: "/products", class: `bn-item${isActive("/products") ? " active" : ""}`, "aria-current": isActive("/products") ? "page" : null, onClick: (e) => { e.preventDefault(); this.navigate("/products"); } }, icon("package", 22), "Products"),
      el("button", { type: "button", class: "bn-item bn-item-add", onClick: () => this.openAddSheet() }, icon("plus", 24), "Add"),
      el("a", { href: "/reminders", class: `bn-item${isActive("/reminders") ? " active" : ""}`, "aria-current": isActive("/reminders") ? "page" : null, onClick: (e) => { e.preventDefault(); this.navigate("/reminders"); } }, icon("bell", 22), "Alerts"),
      el("a", { href: "/settings", class: `bn-item${isActive("/settings") ? " active" : ""}`, "aria-current": isActive("/settings") ? "page" : null, onClick: (e) => { e.preventDefault(); this.navigate("/settings"); } }, icon("user", 22), "Account")
    );

    return el("div", { class: "app-shell" },
      sidebar,
      el("div", { class: "app-main-wrap" },
        header,
        el("main", { id: "main-content", class: "app-content", tabindex: "-1" }, content)
      ),
      bottomNav
    );
  },

  openCommandPalette() {
    if (!this.user) return;
    if (document.querySelector(".cmdk-backdrop")) return;
    const input = el("input", { type: "search", class: "input", placeholder: "Jump to a page, product, or action… (Esc to close)" });
    const list = el("div", { class: "cmdk-list" });
    const actions = [
      { label: "Home Dashboard", sub: "Go to /app", run: () => this.navigate("/app") },
      { label: "All Products", sub: "Search & filter vault", run: () => this.navigate("/products") },
      { label: "Scan Invoice", sub: "Upload JPG, PNG, or PDF", run: () => this.navigate("/scan") },
      { label: "Add Product Manually", sub: "Create new warranty entry", run: () => this.navigate("/products/new") },
      { label: "Insights & AI Brief", sub: "Real charts & action plan", run: () => this.navigate("/insights") },
      { label: "Reminders & Alerts", sub: "Inbox & worker check", run: () => this.navigate("/reminders") },
      { label: "Integrations & Exports", sub: "LLM ping, ICS, CSV, Resend status", run: () => this.navigate("/integrations") },
      { label: "Service Centres", sub: "Brand centres & verified links", run: () => this.navigate("/service-centers") },
      { label: "Book Repair", sub: "Schedule partner service request", run: () => this.navigate("/booking") },
      { label: "Extensions", sub: "Extended warranty plans (sandbox)", run: () => this.navigate("/extensions") },
      { label: "Community", sub: "Reviews & warranty tips (demo)", run: () => this.navigate("/community") },
      { label: "Operations Console", sub: "MFA-protected aggregate metrics", run: () => this.navigate("/ops") },
      { label: "Household Sharing", sub: "Invites & access grants", run: () => this.navigate("/household") },
      { label: "Support Tickets", sub: "Help & issue tracking", run: () => this.navigate("/help/tickets") },
      { label: "Ask WarrantyPro AI", sub: "Open source-grounded assistant", run: () => this.openAiDrawer() },
      { label: "Toggle Dark / Light Theme", sub: `Switch from ${this.theme}`, run: () => this.toggleTheme() },
      { label: "Download Calendar (.ics)", sub: "Export all expiry reminders", run: () => { window.location.href = "/api/calendar/export.ics"; } },
      { label: "Export Products (.csv)", sub: "Spreadsheet-safe export", run: () => { window.location.href = "/api/products/export.csv"; } },
    ];
    let items = [...actions];

    const close = () => { document.removeEventListener("keydown", onKey); bd.remove(); };
    const onKey = (e) => { if (e.key === "Escape") close(); };
    document.addEventListener("keydown", onKey);

    const draw = () => {
      clear(list);
      const q = input.value.trim().toLowerCase();
      const hits = items.filter((a) => !q || `${a.label} ${a.sub}`.toLowerCase().includes(q)).slice(0, 12);
      if (!hits.length) {
        list.appendChild(el("p", { class: "text-sm text-muted", style: "padding:12px", text: "No matching commands or products." }));
        return;
      }
      hits.forEach((h) => list.appendChild(el("button", {
        type: "button", class: "cmdk-item",
        onClick: () => { close(); h.run(); },
      }, el("strong", { text: h.label }), el("span", { class: "text-sm text-muted", text: h.sub }))));
    };

    input.addEventListener("input", draw);
    const bd = el("div", { class: "cmdk-backdrop", role: "presentation" },
      el("div", { class: "cmdk-dialog", role: "dialog", "aria-modal": "true", "aria-label": "Command palette" },
        el("div", { style: "padding:12px;border-bottom:1px solid var(--border)" }, input),
        list
      )
    );
    bd.addEventListener("click", (e) => { if (e.target === bd) close(); });
    document.body.appendChild(bd);
    draw();
    input.focus();

    // Load live product jump items in background
    api("/api/products").then((r) => {
      if (r.ok && Array.isArray(r.data.products)) {
        const prodActions = r.data.products.map((p) => ({
          label: `Product: ${p.name}`,
          sub: `${p.brand} · ${p.status_label} (${p.countdown_text})`,
          run: () => this.navigate(`/products/${p.id}`),
        }));
        items = [...prodActions, ...actions];
        draw();
      }
    });
  },

  async init() {
    try {
      const saved = localStorage.getItem("wp_theme");
      if (saved === "dark" || saved === "light") this.applyTheme(saved);
    } catch {}
    window.addEventListener("popstate", () => this.renderCurrent());
    window.addEventListener("online", () => this.renderCurrent());
    window.addEventListener("offline", () => this.renderCurrent());
    document.addEventListener("keydown", (e) => {
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        this.openCommandPalette();
      }
    });

    const metaRes = await api("/api/meta");
    if (metaRes.ok) this.meta = metaRes.data;
    await this.refreshMe();
    await this.renderCurrent();
  },
};

app.init();
