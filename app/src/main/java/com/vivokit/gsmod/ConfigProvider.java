package com.vivokit.gsmod;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;

/**
 * 只读配置通道：被注入的全局搜索进程通过它读取本模块配置。
 * 用于 XSharedPreferences 不可用时的兜底。
 */
public class ConfigProvider extends ContentProvider {

    public static final String COL = "json";

    @Override
    public boolean onCreate() {
        return true;
    }

    @Override
    public Cursor query(Uri uri, String[] projection, String selection, String[] selectionArgs,
                        String sortOrder) {
        String path = uri == null ? "" : uri.getLastPathSegment();
        Context ctx = getContext();
        String value = null;
        if (ctx != null) {
            try {
                if ("tabs".equals(path)) {
                    value = Prefs.sp(ctx).getString(Prefs.KEY_TABS, null);
                } else {
                    value = Prefs.sp(ctx).getString(Prefs.KEY_CFG, null);
                }
            } catch (Throwable ignored) {
            }
        }
        MatrixCursor c = new MatrixCursor(new String[]{COL});
        c.addRow(new Object[]{value});
        return c;
    }

    @Override
    public String getType(Uri uri) {
        return "vnd.android.cursor.item/vnd.vivokit.gsmod.config";
    }

    @Override
    public Uri insert(Uri uri, ContentValues values) {
        if (values != null) {
            Context ctx = getContext();
            if (ctx != null) {
                String json = values.getAsString(COL);
                if (json != null) {
                    String path = uri == null ? "" : uri.getLastPathSegment();
                    Prefs.sp(ctx).edit()
                            .putString("tabs".equals(path) ? Prefs.KEY_TABS : Prefs.KEY_CFG, json)
                            .commit();
                }
            }
        }
        return uri;
    }

    @Override
    public int update(Uri uri, ContentValues values, String selection, String[] selectionArgs) {
        insert(uri, values);
        return 1;
    }

    @Override
    public int delete(Uri uri, String selection, String[] selectionArgs) {
        return 0;
    }
}
