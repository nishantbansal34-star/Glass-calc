# NRRL Glass Calc

NRRL's business calculator: all-black liquid glass with the gold NRRL logo, an editable cursor, and GST, margin, discount, currency and measurement tools, a count of figures in every sum, and a free handwritten receipt scanner (reads on the phone with ML Kit; optional Read with Gemini using a free Google key).

**Install:** open the latest release on this repo → download the `.apk` → open it to install. New builds install over the old one and keep your history.

Each push to `main` builds a new APK automatically (Actions tab → "Build APK"), published as a release.

The calculator page is `web/index.html`. After editing it, run `python3 tools/make_app_html.py` to refresh the app copy in `app/src/main/assets/`. The calculator runs offline. Only Read with Gemini uses the internet: the native side (`ReceiptReader.java`) sends the photo to the Gemini API with the free key the user saves in the app. Normal scans are read on the phone by ML Kit and turned into line amounts by `parseReceipt()` in the page.
