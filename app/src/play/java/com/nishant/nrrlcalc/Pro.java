package com.nishant.nrrlcalc;

import android.app.Activity;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;

/**
 * Glass Calc Pro: one Google Play subscription ("glasscalc_pro") with two base plans,
 * "monthly" and "yearly", each with an optional free-trial offer set up in Play Console.
 * Pro is on while Play reports an active, purchased subscription. The last known state is
 * kept on the phone so Pro keeps working offline; it is checked again every time the app opens.
 */
class Pro {
    static final String PRODUCT = "glasscalc_pro";
    static final boolean LOCKS = true;   // this edition has free and Pro features

    private final Activity act;
    private final Consumer<String> toPage;   // sends JSON to window.__proUpdate
    private final BillingClient client;
    private ProductDetails details;
    private String lastError = "";

    Pro(Activity act, Consumer<String> toPage) {
        this.act = act;
        this.toPage = toPage;
        client = BillingClient.newBuilder(act)
                .setListener(this::onPurchases)
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
                .enableAutoServiceReconnection()
                .build();
    }

    private SharedPreferences prefs() { return act.getSharedPreferences("pro", Activity.MODE_PRIVATE); }
    boolean isPro() { return prefs().getBoolean("pro", false); }

    void start() {
        client.startConnection(new BillingClientStateListener() {
            @Override public void onBillingSetupFinished(BillingResult r) {
                if (r.getResponseCode() == BillingClient.BillingResponseCode.OK) { loadProducts(); refresh(); }
                else { lastError = "Google Play billing isn't available on this phone."; push(); }
            }
            @Override public void onBillingServiceDisconnected() { }
        });
    }

    /** ask Play which subscriptions this user owns (also "Restore purchase") */
    void refresh() {
        if (!client.isReady()) return;
        client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build(),
                (r, list) -> { if (r.getResponseCode() == BillingClient.BillingResponseCode.OK) apply(list); });
    }

    private void loadProducts() {
        QueryProductDetailsParams p = QueryProductDetailsParams.newBuilder()
                .setProductList(Collections.singletonList(QueryProductDetailsParams.Product.newBuilder()
                        .setProductId(PRODUCT).setProductType(BillingClient.ProductType.SUBS).build()))
                .build();
        client.queryProductDetailsAsync(p, (r, result) -> {
            if (r.getResponseCode() == BillingClient.BillingResponseCode.OK && !result.getProductDetailsList().isEmpty()) {
                details = result.getProductDetailsList().get(0);
                lastError = "";
            } else {
                lastError = "Couldn't load the plans from Google Play.";
            }
            push();
        });
    }

    private void apply(List<Purchase> list) {
        boolean on = false;
        if (list != null) for (Purchase p : list) {
            if (!p.getProducts().contains(PRODUCT)) continue;
            if (p.getPurchaseState() == Purchase.PurchaseState.PURCHASED) {
                on = true;
                if (!p.isAcknowledged()) {
                    client.acknowledgePurchase(AcknowledgePurchaseParams.newBuilder().setPurchaseToken(p.getPurchaseToken()).build(), r -> { });
                }
            }
        }
        prefs().edit().putBoolean("pro", on).apply();
        push();
    }

    private void onPurchases(BillingResult r, List<Purchase> list) {
        int c = r.getResponseCode();
        if (c == BillingClient.BillingResponseCode.OK && list != null) {
            boolean pending = false;
            for (Purchase p : list) if (p.getPurchaseState() == Purchase.PurchaseState.PENDING) pending = true;
            apply(list);
            if (pending && !isPro()) { lastError = "Payment is pending. Pro turns on as soon as Google Play confirms it."; push(); }
        } else if (c == BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED) {
            refresh();
        } else if (c != BillingClient.BillingResponseCode.USER_CANCELED) {
            lastError = "Purchase didn't go through (" + c + "). Please try again.";
            push();
        }
    }

    /** plan = "monthly" or "yearly": picks the free-trial offer for that plan if the user is eligible */
    void buy(String plan) {
        if (details == null || details.getSubscriptionOfferDetails() == null) {
            lastError = "Plans aren't loaded yet. Check your internet and try again.";
            push(); if (client.isReady()) loadProducts(); return;
        }
        ProductDetails.SubscriptionOfferDetails pick = null;
        for (ProductDetails.SubscriptionOfferDetails o : details.getSubscriptionOfferDetails()) {
            if (!plan.equals(o.getBasePlanId())) continue;
            if (pick == null || (o.getOfferId() != null && pick.getOfferId() == null)) pick = o;   // prefer the trial offer
        }
        if (pick == null) { lastError = "That plan isn't available."; push(); return; }
        BillingFlowParams f = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(Collections.singletonList(BillingFlowParams.ProductDetailsParams.newBuilder()
                        .setProductDetails(details).setOfferToken(pick.getOfferToken()).build()))
                .build();
        final BillingFlowParams ff = f;
        act.runOnUiThread(() -> client.launchBillingFlow(act, ff));
    }

    void manage() {
        String url = "https://play.google.com/store/account/subscriptions?sku=" + PRODUCT + "&package=" + act.getPackageName();
        try { act.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))); } catch (Exception ignored) { }
    }

    /** state for the page: pro on/off and the plans with Play's own prices */
    String state() {
        try {
            JSONObject o = new JSONObject();
            o.put("pro", isPro());
            o.put("locks", true);
            o.put("error", lastError);
            JSONArray plans = new JSONArray();
            if (details != null && details.getSubscriptionOfferDetails() != null) {
                for (ProductDetails.SubscriptionOfferDetails d : details.getSubscriptionOfferDetails()) {
                    JSONObject p = null;
                    for (int i = 0; i < plans.length(); i++) if (plans.getJSONObject(i).getString("plan").equals(d.getBasePlanId())) p = plans.getJSONObject(i);
                    if (p == null) { p = new JSONObject(); p.put("plan", d.getBasePlanId()); p.put("trial", ""); plans.put(p); }
                    for (ProductDetails.PricingPhase ph : d.getPricingPhases().getPricingPhaseList()) {
                        if (ph.getPriceAmountMicros() == 0) p.put("trial", ph.getBillingPeriod());   // e.g. P7D
                        else { p.put("price", ph.getFormattedPrice()); p.put("micros", ph.getPriceAmountMicros()); p.put("period", ph.getBillingPeriod()); }
                    }
                }
            }
            o.put("plans", plans);
            return o.toString();
        } catch (Exception e) { return "{\"pro\":" + isPro() + ",\"locks\":true,\"plans\":[]}"; }
    }

    private void push() { toPage.accept(state()); }

    void end() { try { client.endConnection(); } catch (Exception ignored) { } }
}
