# Glass Calc — Privacy Policy

_Last updated: 19 December 2026_

Glass Calc is a calculator app made by Nishant Bansal (Aligarh, India), with GST, margin, discount, currency and measurement tools, a receipt scanner, and UPI payment tools (QR codes, a record of payments received and day-summary PDFs). The free tools need no subscription; the scanner and payment tools are part of **Glass Calc Pro**, a Google Play subscription. This policy explains what the app does with your information.

## The short version
**Your calculations stay on your phone.** There are no ads, no analytics and no accounts. Receipts you scan are read on your phone. A receipt photo leaves the phone only if you choose **Read with Gemini** (see below).

## What the app stores on your phone
Only in the app's private storage on your device:
- **Calculation history** and the last values you used in each tool.
- **Settings**, your shop name, and your Gemini API key if you add one.
- **UPI details you save**: account labels, UPI IDs, names, optional WhatsApp numbers and amounts to collect.
- **Payments you mark received**: amount, time, account and note, plus any payment screenshot you attach. A copy of each screenshot is also saved to your phone's gallery (album "Glass Calc Payments") so you keep it if the app is removed.

The app makes UPI QR codes on the phone. It does not process, receive or confirm payments, and it never sees your bank details: customers pay from their own UPI app.

## Receipt scanner
**Scan receipt** reads the photo on your phone with Google ML Kit's built-in text recognition. This works offline and the photo is not sent anywhere.

If you add your own free Gemini API key and tap **Read with Gemini** (or turn on "Read every scan with Gemini"), that photo is sent over an encrypted connection to Google's Gemini API (generativelanguage.googleapis.com) so Gemini can read the amounts. Nothing else is sent: no calculations, history or device details. Google handles the photo under its own terms (ai.google.dev/gemini-api/terms); on Google's free tier, Google may use the content to improve its products. Glass Calc keeps no copy on any server. The latest photo is kept only in the app's private cache so it can be re-read.

Your Gemini key is saved only in the app's private storage on your phone. You can remove it in the scanner's Gemini settings.

## Subscription (Glass Calc Pro)
Pro is sold and billed by Google Play. Glass Calc uses the Google Play Billing Library to check whether your Google account has an active Pro subscription and to start a purchase. Google handles your payment details; the app never sees them, and it stores only whether Pro is active. Manage or cancel Pro in the Google Play Store under Payments & subscriptions. Google's privacy policy applies to purchases: policies.google.com/privacy.

## Sharing
Nothing is shared automatically. When you tap Share (a QR card, a day-summary PDF or a CSV export), the file goes only to the app and person you choose in Android's share menu.

## Permissions
- **Internet:** used only by Read with Gemini, as described above.
The camera is opened through your phone's own camera app, and photos are picked with the system photo picker, so Glass Calc does not ask for camera or storage permissions.

## Deleting your data
Clear your history inside the app, delete payments from the Payments record, or uninstall the app to remove everything in the app's storage. Screenshots copied to your gallery stay there until you delete them.

## Currency rates
Currency conversion uses rates you enter or the app's built-in rates. Glass Calc does not fetch live rates from the internet.

## Children
Glass Calc is not directed at children under 13 and does not knowingly collect any data from anyone.

## Changes
If this policy changes, the new version will be published at this address with a new date.

## Contact
nishantbansal34@gmail.com
