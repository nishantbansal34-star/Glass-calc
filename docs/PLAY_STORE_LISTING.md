# Google Play listing: Glass Calc

**Package:** com.nishant.glasscalc (the `play` edition; NRRL Calc is the separate `nrrl` edition)
**Category:** Business · **Contact:** nishantbansal34@gmail.com · **Price:** Free, with the Glass Calc Pro subscription
**Privacy policy URL:** https://github.com/nishantbansal34-star/Glass-calc/blob/main/PRIVACY.md

The full step-by-step launch guide (account, subscription IDs, App content answers, closed test) is in the
claude.ai doc "Glass Calc: Play Store launch guide".

## Subscription (Monetize with Play > Products > Subscriptions)
| Item | ID | Settings |
| --- | --- | --- |
| Subscription | glasscalc_pro | Glass Calc Pro |
| Base plan | monthly | auto-renewing, 1 month, ₹49 |
| Base plan | yearly | auto-renewing, 1 year, ₹399 |
| Offer | trial-monthly | on monthly: new customers who never had it, 7-day free trial |
| Offer | trial-yearly | on yearly: same |

The app reads the product and base plan IDs from `app/src/play/java/.../Pro.java`; they must match.

## English
**App name (30):** Glass Calc: GST, Scan & UPI
**Short description (80):** Shop calculator: GST, bill scanner, UPI QR and a record of every payment.

**Full description:**
Glass Calc is a fast, beautiful calculator made for shop owners and traders in India. Your shop's name glows behind every sum.

Free:
• Big glass keys, the whole sum while you type, Indian commas and the amount in words
• GST (add or remove, CGST/SGST or IGST), margin and markup, discount, currency with your own rates, measurement conversions
• History and a count of figures in every sum
• Neon or Gold look

Glass Calc Pro (7-day free trial, then ₹49 a month or ₹399 a year):
• Bill scanner: photograph a bill, even a handwritten one, and get every line and the total
• UPI QR for any total, with the amount filled in, for several accounts, full screen at the counter
• Mark a payment received and keep the customer's payment screenshot as proof
• Payments record by QR and month for the whole year, export to Excel
• Day summary PDF for each QR holder, shared to WhatsApp, Gmail or any app
• Amount to collect on a QR, with what's still pending

No ads, no sign-up. Your sums, UPI IDs and payments stay on your phone. Cancel Pro anytime in Google Play.

## Hindi (हिंदी)
**App name:** ग्लास कैल्क: GST, स्कैन और UPI
**Short description:** दुकान का कैलकुलेटर: GST, बिल स्कैनर, UPI QR और हर पेमेंट का हिसाब।

## Graphics (docs/play)
- glasscalc-icon-512.png (app icon)
- glasscalc-feature-1024x500.png (feature graphic)
- glasscalc-shot-1.png … glasscalc-shot-6.png (phone screenshots, 1080 × 1920)

## App content answers
- **Ads:** No. **App access:** no login; Pro features show a Google Play subscription screen.
- **Content rating:** utility, No to all → Everyone. **Target audience:** 18+.
- **Data safety:** Photos (only with Read with Gemini; shared with Google for processing; optional; not stored). Financial info > Purchase history (Google Play Billing, to unlock Pro; not shared). Encrypted in transit: yes. Everything else stays on the phone.
