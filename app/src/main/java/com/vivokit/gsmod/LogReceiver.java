package com.vivokit.gsmod;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** 接收注入进程回传的运行日志，存进本 App 的 SharedPreferences，供设置页直接查看/复制。 */
public class LogReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        try {
            String lines = intent.getStringExtra("lines");
            Prefs.appendLog(context, lines);
        } catch (Throwable ignored) {
        }
    }
}
