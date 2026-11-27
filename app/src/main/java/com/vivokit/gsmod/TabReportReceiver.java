package com.vivokit.gsmod;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;

/** 接收被注入进程回传的“当前实际 tab 列表”，存起来给设置页展示。 */
public class TabReportReceiver extends BroadcastReceiver {

    public static final String ACTION = "com.vivokit.gsmod.action.REPORT_TABS";
    public static final String EXTRA_JSON = "tabs";
    public static final String EXTRA_CARDS = "cards";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null) return;
        Bundle b = intent.getExtras();
        if (b == null) return;
        String json = b.getString(EXTRA_JSON);
        if (json != null) Prefs.mergeTabs(context, json);
        String cards = b.getString(EXTRA_CARDS);
        if (cards != null) Prefs.saveCards(context, cards);
    }
}
