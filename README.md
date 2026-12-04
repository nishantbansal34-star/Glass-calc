# NRRL Glass Calc

NRRL's business calculator: all-black liquid glass with the gold NRRL logo, an editable cursor, and GST, margin, discount, currency and measurement tools, a count of figures in every sum, and a handwritten receipt scanner (reads bills with Claude using your own API key).

**Install:** open the latest release on this repo → download the `.apk` → open it to install. New builds install over the old one and keep your history.

Each push to `main` builds a new APK automatically (Actions tab → "Build APK"), published as a release.

The calculator page is `web/index.html`. After editing it, run `python3 tools/make_app_html.py` to refresh the app copy in `app/src/main/assets/`. The calculator runs offline. Only the receipt scanner uses the internet: the native side (`ReceiptReader.java`) sends the photo to the Claude API with the key the user saves in the app.
