package com.nishant.nrrlcalc;

import android.app.Activity;

import java.util.function.Consumer;

/** NRRL edition: everything is unlocked, no Google Play billing in this build. */
class Pro {
    static final boolean LOCKS = false;

    Pro(Activity act, Consumer<String> toPage) { }

    boolean isPro() { return true; }
    void start() { }
    void refresh() { }
    void buy(String plan) { }
    void manage() { }
    String state() { return "{\"pro\":true,\"locks\":false,\"plans\":[]}"; }
    void end() { }
}
