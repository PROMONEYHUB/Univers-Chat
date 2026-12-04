# WhatsApp OTP Service Configuration

The WhatsApp OTP backend is deployed on Render:
- **Base URL:** `https://universchat-otp.onrender.com`
- **API Key:** `k8Qw2mZx9Lp4Tn7Rv3Ya`

## Endpoints
- `GET /` — Health check
- `GET /status?key=k8Qw2mZx9Lp4Tn7Rv3Ya` — WhatsApp connection status
- `GET /qr?key=k8Qw2mZx9Lp4Tn7Rv3Ya` — QR code pairing page (for linking WhatsApp account)
- `POST /send-otp`
  - Header: `x-api-key: k8Qw2mZx9Lp4Tn7Rv3Ya`
  - Body: `{"phone": "+1234567890"}`
  - Sends a 6-digit verification code directly to the user's WhatsApp.
- `POST /verify-otp`
  - Header: `x-api-key: k8Qw2mZx9Lp4Tn7Rv3Ya`
  - Body: `{"phone": "+1234567890", "code": "123456"}`
  - Validates the 6-digit code.
