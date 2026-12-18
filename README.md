# NRRL Glass Calc

NRRL's business calculator: all-black liquid glass with the gold NRRL logo, an editable cursor, and GST, margin, discount, currency and measurement tools, a count of figures in every sum, and a free receipt scanner: handwritten bills are read by Gemini with a free Google key (qty × rate per line, checked against the written amounts and the grand total); without a key the phone reads printed bills offline with ML Kit. **Pay (Orbe Pay built in):** the QR button turns the answer into a UPI payment QR with the amount filled in. Save several UPI IDs as metal cards, add a note, swipe the QR card to switch accounts, show it full screen (screen stays on), share a QR card image to WhatsApp, copy the UPI ID. A finished scan can go straight to a QR. UPI IDs stay on the phone.

`test-bills/` + the "Receipt reading test" workflow run the phone reader on sample bills in an emulator.

**Install:** open the latest release on this repo → download the `.apk` → open it to install. New builds install over the old one and keep your history.

Each push to `main` builds a new APK automatically (Actions tab → "Build APK"), published as a release.

The calculator page is `web/index.html`. After editing it, run `python3 tools/make_app_html.py` to refresh the app copy in `app/src/main/assets/`. The calculator runs offline. Only Read with Gemini uses the internet: the native side (`ReceiptReader.java`) sends the photo to the Gemini API with the free key the user saves in the app. Normal scans are read on the phone by ML Kit and turned into line amounts by `parseReceipt()` in the page.
