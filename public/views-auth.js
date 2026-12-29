import { el, clear, fieldGroup, toast } from "./ui.js";
import { logoMark } from "./icons.js";
import { api, setCsrfToken } from "./api.js";

function authShell(app, title, subtitle, inner) {
  return el("div", { class: "auth-wrap" },
    el("div", { class: "row mb-3" },
      el("a", { href: "/", class: "brand", onClick: (e) => { e.preventDefault(); app.navigate("/"); } },
        logoMark(32), el("span", { text: "WarrantyPro" })
      )
    ),
    el("main", { id: "main-content", class: "auth-card", tabindex: "-1" },
      el("h1", { style: "font-size:1.5rem;font-weight:700;margin-bottom:4px", text: title }),
      el("p", { class: "text-sm text-muted mb-3", text: subtitle }),
      inner
    )
  );
}

export function renderLogin(app, params) {
  const email = el("input", { id: "login-email", type: "email", class: "input", autocomplete: "email", required: true });
  const password = el("input", { id: "login-pass", type: "password", class: "input", autocomplete: "current-password", required: true });
  const errBox = el("div", { class: "callout callout-danger", role: "alert", style: "display:none" });
  const submitBtn = el("button", { type: "submit", class: "btn btn-primary btn-block", text: "Sign in" });

  const form = el("form", { class: "stack", novalidate: true },
    errBox,
    fieldGroup({ id: "login-email", label: "Email address", control: email }),
    fieldGroup({ id: "login-pass", label: "Password", control: password }),
    submitBtn,
    el("div", { class: "row-between text-sm mt-2" },
      el("a", { href: "/reset-password", text: "Forgot password?", onClick: (e) => { e.preventDefault(); app.navigate("/reset-password"); } }),
      el("a", { href: "/signup", text: "Create account", onClick: (e) => { e.preventDefault(); app.navigate(`/signup${params.get("next") ? `?next=${encodeURIComponent(params.get("next"))}` : ""}`); } })
    )
  );

  const demoBox = app.meta && app.meta.demoLoginEnabled
    ? el("div", { class: "callout callout-info stack mt-3", style: "gap:8px" },
        el("strong", { class: "text-sm", text: "Demo account (sample data)" }),
        el("div", { class: "text-sm" },
          el("span", { class: "text-muted", text: "Email: " }),
          el("code", { class: "font-mono", text: "demo@warrantypro.local" })
        ),
        el("div", { class: "text-sm" },
          el("span", { class: "text-muted", text: "Password: " }),
          el("code", { class: "font-mono", text: "DemoVault!2026" })
        ),
        el("div", { class: "row", style: "gap:8px;flex-wrap:wrap;margin-top:4px" },
          el("button", {
            type: "button",
            class: "btn btn-secondary btn-sm",
            text: "Fill credentials",
            onClick: () => {
              email.value = "demo@warrantypro.local";
              password.value = "DemoVault!2026";
            },
          }),
          el("button", {
            type: "button",
            class: "btn btn-primary btn-sm",
            text: "Sign in to demo",
            onClick: () => {
              email.value = "demo@warrantypro.local";
              password.value = "DemoVault!2026";
              form.requestSubmit();
            },
          })
        ),
        el("span", { class: "text-xs text-muted", text: "Uses illustrative sample items only. Create your own account for a private empty vault." })
      )
    : null;

  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    errBox.style.display = "none";
    submitBtn.disabled = true;
    const res = await api("/api/auth/login", { method: "POST", body: { email: email.value.trim(), password: password.value } });
    submitBtn.disabled = false;
    if (!res.ok) {
      errBox.textContent = res.data.error || "Sign in failed.";
      errBox.style.display = "flex";
      return;
    }
    setCsrfToken(res.data.csrfToken);
    app.user = res.data.user;
    app.mfaVerified = false;
    app.applyTheme(app.user.theme || "light");
    toast("Signed in.", "ok");
    const next = params.get("next") || "/app";
    app.navigate(res.data.mfaRequired ? `/mfa?next=${encodeURIComponent(next)}` : next);
  });

  const wrapper = demoBox ? el("div", { class: "stack" }, form, demoBox) : form;
  return authShell(app, "Sign in", "Access your private warranty vault.", wrapper);
}

export function renderSignup(app, params) {
  const fullName = el("input", { id: "su-name", type: "text", class: "input", autocomplete: "name", placeholder: "Your full name" });
  const email = el("input", { id: "su-email", type: "email", class: "input", autocomplete: "email", required: true });
  const password = el("input", { id: "su-pass", type: "password", class: "input", autocomplete: "new-password", required: true, minlength: 8 });
  const timezone = el("select", { id: "su-tz", class: "select" },
    ...["Asia/Kolkata", "UTC", "Asia/Dubai", "Asia/Singapore", "Europe/London", "America/New_York", "America/Los_Angeles"]
      .map((z) => el("option", { value: z, text: z }))
  );
  const errBox = el("div", { class: "callout callout-danger", role: "alert", style: "display:none" });
  const devVerifyBox = el("div", {});
  const submitBtn = el("button", { type: "submit", class: "btn btn-primary btn-block", text: "Create account" });

  const form = el("form", { class: "stack", novalidate: true },
    errBox,
    fieldGroup({ id: "su-name", label: "Full name", control: fullName }),
    fieldGroup({ id: "su-email", label: "Email address", control: email }),
    fieldGroup({ id: "su-pass", label: "Password", hint: "At least 8 characters.", control: password }),
    fieldGroup({ id: "su-tz", label: "Local timezone", hint: "Used for real calendar expiry dates and reminders.", control: timezone }),
    submitBtn,
    devVerifyBox,
    el("p", { class: "text-sm text-muted", style: "text-align:center" },
      "Already have an account? ",
      el("a", { href: "/login", text: "Sign in", onClick: (e) => { e.preventDefault(); app.navigate("/login"); } })
    )
  );

  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    errBox.style.display = "none";
    submitBtn.disabled = true;
    const res = await api("/api/auth/signup", {
      method: "POST",
      body: { fullName: fullName.value.trim(), email: email.value.trim(), password: password.value, timezone: timezone.value },
    });
    submitBtn.disabled = false;
    if (!res.ok) {
      errBox.textContent = res.data.error || "Could not create account.";
      errBox.style.display = "flex";
      return;
    }
    setCsrfToken(res.data.csrfToken);
    app.user = res.data.user;
    const next = params.get("next") || "/app";
    if (res.data.verificationTokenDev) {
      clear(devVerifyBox);
      devVerifyBox.append(el("div", { class: "callout callout-info stack" },
        el("strong", { text: "Account created (starts empty)." }),
        el("p", { class: "text-sm", text: "Email sender is not configured locally. Verify your email using the token below to test verified email reminders:" }),
        el("code", { class: "font-mono", text: res.data.verificationTokenDev }),
        el("button", { type: "button", class: "btn btn-primary btn-sm", text: "Continue to vault", onClick: () => app.navigate(next) })
      ));
      toast("Account created. Verify email anytime in Settings.", "ok");
    } else {
      toast("Account created. Check your inbox to verify your email.", "ok");
      app.navigate(next);
    }
  });

  return authShell(app, "Create your WarrantyPro account", "Every new account starts empty — private to you by default.", form);
}

export function renderVerifyEmail(app, params) {
  const token = el("input", { id: "ve-tok", class: "input font-mono", value: params.get("token") || "", required: true });
  const msg = el("div", {});
  const form = el("form", { class: "stack" },
    fieldGroup({ id: "ve-tok", label: "Verification token", control: token }),
    el("button", { type: "submit", class: "btn btn-primary btn-block", text: "Verify email" }),
    msg
  );
  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    const res = await api("/api/auth/verify-email", { method: "POST", body: { token: token.value.trim() } });
    clear(msg);
    if (res.ok) {
      msg.appendChild(el("div", { class: "callout callout-ok", text: "Email verified. You can now opt in to email expiry reminders in Settings." }));
      if (app.user) await app.refreshMe();
    } else {
      msg.appendChild(el("div", { class: "callout callout-danger", text: res.data.error || "Invalid token." }));
    }
  });
  return authShell(app, "Verify email", "Confirm your email address to enable verified expiry alerts.", form);
}

export function renderResetPassword(app, params) {
  const email = el("input", { id: "rp-email", type: "email", class: "input", required: true });
  const reqMsg = el("div", {});
  const reqForm = el("form", { class: "stack" },
    fieldGroup({ id: "rp-email", label: "Account email", control: email }),
    el("button", { type: "submit", class: "btn btn-secondary btn-block", text: "Request reset token" }),
    reqMsg
  );
  const tok = el("input", { id: "rp-tok", class: "input font-mono", value: params.get("token") || "" });
  const newPass = el("input", { id: "rp-new", type: "password", class: "input", minlength: 8 });
  const resetMsg = el("div", {});
  const resetForm = el("form", { class: "stack mt-4" },
    el("h2", { style: "font-size:1.0625rem;font-weight:700", text: "Set a new password" }),
    fieldGroup({ id: "rp-tok", label: "Reset token", control: tok }),
    fieldGroup({ id: "rp-new", label: "New password", hint: "At least 8 characters.", control: newPass }),
    el("button", { type: "submit", class: "btn btn-primary btn-block", text: "Update password" }),
    resetMsg
  );

  reqForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const res = await api("/api/auth/request-reset", { method: "POST", body: { email: email.value.trim() } });
    clear(reqMsg);
    reqMsg.appendChild(el("div", { class: "callout callout-info stack" },
      el("span", { text: res.data.message || "Reset requested." }),
      res.data.resetTokenDev ? el("code", { class: "font-mono", text: res.data.resetTokenDev }) : null
    ));
    if (res.data.resetTokenDev) tok.value = res.data.resetTokenDev;
  });

  resetForm.addEventListener("submit", async (e) => {
    e.preventDefault();
    const res = await api("/api/auth/reset-password", { method: "POST", body: { token: tok.value.trim(), newPassword: newPass.value } });
    clear(resetMsg);
    if (res.ok) {
      resetMsg.appendChild(el("div", { class: "callout callout-ok", text: "Password updated. Sign in with your new password." }));
      setTimeout(() => app.navigate("/login"), 800);
    } else {
      resetMsg.appendChild(el("div", { class: "callout callout-danger", text: res.data.error || "Reset failed." }));
    }
  });

  return authShell(app, "Reset password", "Request a one-time reset token and set a new password.", el("div", {}, reqForm, resetForm));
}

export function renderMfaChallenge(app, params) {
  const code = el("input", { id: "mfa-code", class: "input font-mono", inputmode: "numeric", placeholder: "6-digit code or recovery code", required: true });
  const errBox = el("div", { class: "callout callout-danger", role: "alert", style: "display:none" });
  const form = el("form", { class: "stack" },
    errBox,
    fieldGroup({ id: "mfa-code", label: "Authenticator or recovery code", control: code }),
    el("button", { type: "submit", class: "btn btn-primary btn-block", text: "Verify MFA" })
  );
  form.addEventListener("submit", async (e) => {
    e.preventDefault();
    errBox.style.display = "none";
    const res = await api("/api/auth/mfa/verify", { method: "POST", body: { code: code.value.trim() } });
    if (!res.ok) {
      errBox.textContent = res.data.error || "Invalid code.";
      errBox.style.display = "flex";
      return;
    }
    app.mfaVerified = true;
    toast("MFA verified.", "ok");
    app.navigate(params.get("next") || "/app");
  });
  return authShell(app, "Multi-factor verification", "Enter the 6-digit code from your authenticator app.", form);
}
