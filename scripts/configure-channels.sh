#!/usr/bin/env bash
# Private interactive setup helper for WarrantyPro live Email, SMS & WhatsApp delivery.
# Writes credentials ONLY to local gitignored .env (mode 0600) — never to chat, logs, or git.
set -euo pipefail
cd "$(dirname "$0")/.."

ENV_FILE=".env"
if [ ! -f "$ENV_FILE" ]; then
  cp .env.example "$ENV_FILE"
fi
chmod 600 "$ENV_FILE"

set_kv() {
  local key="$1"
  local val="$2"
  if grep -q "^${key}=" "$ENV_FILE"; then
    # Use ruby for safe escaping of arbitrary secret characters
    KEY="$key" VAL="$val" ruby -e '
      path = ".env"
      k = ENV["KEY"]
      v = ENV["VAL"]
      lines = File.readlines(path).map { |l| l.start_with?("#{k}=") ? "#{k}=#{v}\n" : l }
      File.write(path, lines.join)
    '
  else
    printf '%s=%s\n' "$key" "$val" >> "$ENV_FILE"
  fi
}

echo "=== WarrantyPro Private Channel Setup ==="
echo "Inputs are written only to $(pwd)/.env (mode 0600)."
echo "Press Enter to skip any provider you do not want to configure yet."
echo ""

# 1. Email (Resend)
read -r -p "Configure Resend Email? (y/N): " do_email
if [[ "${do_email:-n}" =~ ^[Yy]$ ]]; then
  read -r -s -p "  RESEND_API_KEY (hidden): " r_key; echo ""
  read -r -p "  RESEND_FROM_EMAIL (e.g. WarrantyPro <onboarding@resend.dev>): " r_from
  if [ -n "$r_key" ] && [ -n "$r_from" ]; then
    set_kv "EMAIL_ENABLED" "true"
    set_kv "RESEND_API_KEY" "$r_key"
    set_kv "RESEND_FROM_EMAIL" "$r_from"
    read -r -s -p "  RESEND_WEBHOOK_SECRET (optional, hidden): " r_wh; echo ""
    [ -n "$r_wh" ] && set_kv "RESEND_WEBHOOK_SECRET" "$r_wh"
    echo "  Saved Resend Email configuration."
  fi
fi

# 2. SMS (Twilio or MSG91)
read -r -p "Configure Live SMS? (y/N): " do_sms
if [[ "${do_sms:-n}" =~ ^[Yy]$ ]]; then
  read -r -p "  Provider (twilio or msg91) [twilio]: " sms_prov
  sms_prov="${sms_prov:-twilio}"
  set_kv "SMS_PROVIDER" "$sms_prov"
  if [ "$sms_prov" = "msg91" ]; then
    read -r -s -p "  MSG91_AUTH_KEY (hidden): " m_key; echo ""
    read -r -p "  MSG91_TEMPLATE_ID: " m_tpl
    if [ -n "$m_key" ] && [ -n "$m_tpl" ]; then
      set_kv "SMS_ENABLED" "true"
      set_kv "MSG91_AUTH_KEY" "$m_key"
      set_kv "MSG91_TEMPLATE_ID" "$m_tpl"
      echo "  Saved MSG91 SMS configuration."
    fi
  else
    read -r -p "  TWILIO_ACCOUNT_SID: " t_sid
    read -r -s -p "  TWILIO_AUTH_TOKEN (hidden): " t_tok; echo ""
    read -r -p "  TWILIO_FROM_NUMBER (e.g. +1XXXXXXXXXX): " t_from
    if [ -n "$t_sid" ] && [ -n "$t_tok" ] && [ -n "$t_from" ]; then
      set_kv "SMS_ENABLED" "true"
      set_kv "TWILIO_ACCOUNT_SID" "$t_sid"
      set_kv "TWILIO_AUTH_TOKEN" "$t_tok"
      set_kv "TWILIO_FROM_NUMBER" "$t_from"
      echo "  Saved Twilio SMS configuration."
    fi
  fi
fi

# 3. WhatsApp (Meta Cloud API)
read -r -p "Configure Meta WhatsApp Cloud API? (y/N): " do_wa
if [[ "${do_wa:-n}" =~ ^[Yy]$ ]]; then
  read -r -s -p "  WHATSAPP_API_TOKEN (hidden): " w_tok; echo ""
  read -r -p "  WHATSAPP_PHONE_NUMBER_ID: " w_id
  read -r -p "  WHATSAPP_TEMPLATE_NAME (optional, press Enter to send plain text in test window): " w_tpl
  if [ -n "$w_tok" ] && [ -n "$w_id" ]; then
    set_kv "WHATSAPP_ENABLED" "true"
    set_kv "WHATSAPP_API_TOKEN" "$w_tok"
    set_kv "WHATSAPP_PHONE_NUMBER_ID" "$w_id"
    set_kv "WHATSAPP_TEMPLATE_NAME" "$w_tpl"
    echo "  Saved WhatsApp Cloud API configuration."
  fi
fi

chmod 600 "$ENV_FILE"
echo ""
echo "Done! Restart WarrantyPro so the new .env values take effect:"
echo "  pkill -f warrantypro.Main || true"
echo "  ./scripts/run.sh serve"
echo "Then open http://127.0.0.1:8080/reminders and click 'Send test Email, SMS & WhatsApp'."
