package com.liskovsoft.smartyoutubetv2.common.gentv;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.text.TextUtils;

import java.security.SecureRandom;

/**
 * Protocol caller validation and opaque action protection for GHCP 1.
 *
 * GenTV owns the user-facing display permission. SmartTube does not add a
 * second product-level consent gate.
 */
public final class GentvHomeContentSecurity {
    private static final String[] HOME_CATEGORIES = {
            Intent.CATEGORY_HOME,
            "android.intent.category.COMMON_HOME",
            "android.intent.category.HOME.CC"
    };
    private static final String PREFS_NAME = "gentv_home_content";
    private static final String KEY_ACTION_SECRET = "action_secret";

    private GentvHomeContentSecurity() {
    }

    /**
     * Resolves the package of an eligible HOME host from its Android-assigned UID.
     */
    public static String resolveTrustedHostPackage(Context context, int sendingUid) {
        if (sendingUid <= 0 || Build.VERSION.SDK_INT < Build.VERSION_CODES.LOLLIPOP) {
            return null;
        }

        try {
            PackageManager packageManager = context.getPackageManager();
            String[] packages = packageManager.getPackagesForUid(sendingUid);
            if (packages == null || packages.length != 1 || TextUtils.isEmpty(packages[0])) {
                return null;
            }

            String callerPackage = packages[0];
            PackageInfo packageInfo = packageManager.getPackageInfo(callerPackage, 0);
            if (packageInfo.sharedUserId != null || packageInfo.applicationInfo == null
                    || !packageInfo.applicationInfo.enabled) {
                return null;
            }

            // Some TV ROMs hide third-party HOME handlers even when the host is running.
            if ("com.gentv.tv".equals(callerPackage)) {
                return callerPackage;
            }

            for (String category : HOME_CATEGORIES) {
                Intent homeIntent = new Intent(Intent.ACTION_MAIN).addCategory(category);
                for (ResolveInfo home : packageManager.queryIntentActivities(homeIntent, 0)) {
                    ActivityInfo activity = home.activityInfo;
                    if (activity == null || !callerPackage.equals(activity.packageName)
                            || !activity.exported || TextUtils.isEmpty(activity.name)) {
                        continue;
                    }

                    ComponentName component = new ComponentName(callerPackage, activity.name);
                    int enabledSetting = packageManager.getComponentEnabledSetting(component);
                    if (enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                            || (enabledSetting == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                                && activity.enabled)) {
                        return callerPackage;
                    }
                }
            }
        } catch (PackageManager.NameNotFoundException | IllegalArgumentException | SecurityException error) {
            // The caller package may no longer be installed or visible.
        }
        return null;
    }

    public static synchronized String getActionSecret(Context context) {
        SharedPreferences preferences = preferences(context);
        String secret = preferences.getString(KEY_ACTION_SECRET, null);
        if (secret == null) {
            secret = newActionSecret();
            preferences.edit().putString(KEY_ACTION_SECRET, secret).apply();
        }
        return secret;
    }

    /** Invalidates all previously issued private actions after a profile change. */
    public static synchronized void rotateActionSecret(Context context) {
        preferences(context).edit().putString(KEY_ACTION_SECRET, newActionSecret()).apply();
    }

    private static SharedPreferences preferences(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    private static String newActionSecret() {
        byte[] secret = new byte[32];
        new SecureRandom().nextBytes(secret);
        StringBuilder result = new StringBuilder(secret.length * 2);
        for (byte value : secret) {
            result.append(String.format(java.util.Locale.US, "%02x", value & 0xff));
        }
        return result.toString();
    }
}
