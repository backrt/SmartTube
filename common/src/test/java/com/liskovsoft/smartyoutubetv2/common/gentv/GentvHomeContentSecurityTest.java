package com.liskovsoft.smartyoutubetv2.common.gentv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.robolectric.Shadows.shadowOf;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.Signature;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowPackageManager;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, manifest = Config.NONE)
public class GentvHomeContentSecurityTest {
    private static final String HOST_PACKAGE = "org.example.gentv.fork";
    private static final String ORIGINAL_HOST_PACKAGE = "com.gentv.tv";
    private static final String DEFAULT_HOME_PACKAGE = "org.example.home";
    private static final int HOST_UID = 12001;
    private static final int DEFAULT_HOME_UID = 12002;

    private Context mContext;
    private ShadowPackageManager mPackageManager;

    @Before
    public void setUp() {
        mContext = RuntimeEnvironment.getApplication();
        mPackageManager = shadowOf(mContext.getPackageManager());
    }

    @Test
    public void resolvesRenamedHostWithDifferentSignatureWithoutRequiringDefaultHome() {
        PackageInfo host = installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1);
        addLauncherMatch(host, Intent.CATEGORY_HOME);
        PackageInfo defaultHome = installLauncher(DEFAULT_HOME_PACKAGE, DEFAULT_HOME_UID, (byte) 2);
        addLauncherMatch(defaultHome, Intent.CATEGORY_HOME).isDefault = true;

        Intent homeIntent = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        assertEquals(DEFAULT_HOME_PACKAGE, mContext.getPackageManager()
                .resolveActivity(homeIntent, PackageManager.MATCH_DEFAULT_ONLY).activityInfo.packageName);
        assertEquals(HOST_PACKAGE, resolve(HOST_UID));
    }

    @Test
    public void resolvesHostWithOnlyCommonHome() {
        addLauncherMatch(installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1), "android.intent.category.COMMON_HOME");

        assertEquals(HOST_PACKAGE, resolve(HOST_UID));
    }

    @Test
    public void resolvesHostWithOnlyCoocaaHome() {
        addLauncherMatch(installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1), "android.intent.category.HOME.CC");

        assertEquals(HOST_PACKAGE, resolve(HOST_UID));
    }

    @Test
    public void resolvesOriginalGenTvWhenRomHidesAllHomeCategories() {
        installLauncher(ORIGINAL_HOST_PACKAGE, HOST_UID, (byte) 1);

        assertEquals(ORIGINAL_HOST_PACKAGE, resolve(HOST_UID));
    }

    @Test
    public void rejectsOriginalGenTvWithSharedUserIdOrDisabledApplication() {
        PackageInfo host = installLauncher(ORIGINAL_HOST_PACKAGE, HOST_UID, (byte) 1);
        host.sharedUserId = "org.example.shared";
        assertNull(resolve(HOST_UID));

        host.sharedUserId = null;
        host.applicationInfo.enabled = false;
        assertNull(resolve(HOST_UID));
    }

    @Test
    public void resolvesHomeActivityEnabledByComponentOverride() {
        PackageInfo host = installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1);
        host.activities[0].enabled = false;
        addLauncherMatch(host, "android.intent.category.COMMON_HOME");
        setLauncherEnabledSetting(host, PackageManager.COMPONENT_ENABLED_STATE_ENABLED);

        assertEquals(HOST_PACKAGE, resolve(HOST_UID));
    }

    @Test
    public void rejectsHomeActivityDisabledByComponentOverride() {
        PackageInfo host = installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1);
        addLauncherMatch(host, Intent.CATEGORY_HOME);
        setLauncherEnabledSetting(host, PackageManager.COMPONENT_ENABLED_STATE_DISABLED);

        assertNull(resolve(HOST_UID));
    }

    @Test
    public void rejectsNonPositiveAndUnmappedUids() {
        addLauncherMatch(installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1), Intent.CATEGORY_HOME);
        mPackageManager.setPackagesForUid(0, HOST_PACKAGE);
        mPackageManager.setPackagesForUid(-1, HOST_PACKAGE);

        assertNull(resolve(0));
        assertNull(resolve(-1));
        assertNull(resolve(HOST_UID + 1));
        mPackageManager.setPackagesForUid(HOST_UID);
        assertNull(resolve(HOST_UID));
        mPackageManager.setPackagesForUid(HOST_UID, "");
        assertNull(resolve(HOST_UID));
        mPackageManager.setPackagesForUid(HOST_UID, (String) null);
        assertNull(resolve(HOST_UID));
    }

    @Test
    public void rejectsUidWithMultiplePackages() {
        addLauncherMatch(installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1), Intent.CATEGORY_HOME);
        mPackageManager.setPackagesForUid(HOST_UID, HOST_PACKAGE, "org.example.other");

        assertNull(resolve(HOST_UID));
    }

    @Test
    public void rejectsDeclaredSharedUserIdEvenWithOneVisiblePackage() {
        PackageInfo host = installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1);
        host.sharedUserId = "org.example.shared";
        addLauncherMatch(host, Intent.CATEGORY_HOME);

        assertNull(resolve(HOST_UID));
    }

    @Test
    public void rejectsDisabledApplication() {
        PackageInfo host = installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1);
        host.applicationInfo.enabled = false;
        addLauncherMatch(host, Intent.CATEGORY_HOME);

        assertNull(resolve(HOST_UID));
    }

    @Test
    public void rejectsDisabledHomeActivity() {
        PackageInfo host = installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1);
        host.activities[0].enabled = false;
        addLauncherMatch(host, Intent.CATEGORY_HOME);

        assertNull(resolve(HOST_UID));
    }

    @Test
    public void rejectsUnexportedHomeActivity() {
        PackageInfo host = installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1);
        host.activities[0].exported = false;
        addLauncherMatch(host, "android.intent.category.HOME.CC");
        setLauncherEnabledSetting(host, PackageManager.COMPONENT_ENABLED_STATE_ENABLED);

        assertNull(resolve(HOST_UID));
    }

    @Test
    public void rejectsOrdinaryLauncherEvenWhenAnotherPackageHandlesHome() {
        addLauncherMatch(installLauncher(HOST_PACKAGE, HOST_UID, (byte) 1), Intent.CATEGORY_LAUNCHER);
        addLauncherMatch(installLauncher(DEFAULT_HOME_PACKAGE, DEFAULT_HOME_UID, (byte) 2), Intent.CATEGORY_HOME);

        assertNull(resolve(HOST_UID));
    }

    @Test
    public void rejectsPackageMissingFromPackageManager() {
        mPackageManager.setPackagesForUid(HOST_UID, HOST_PACKAGE);

        assertNull(resolve(HOST_UID));
    }

    private PackageInfo installLauncher(String packageName, int uid, byte signature) {
        PackageInfo installed = new PackageInfo();
        installed.packageName = packageName;
        installed.signatures = new Signature[] { new Signature(new byte[] { signature }) };
        installed.applicationInfo = new ApplicationInfo();
        installed.applicationInfo.uid = uid;
        installed.applicationInfo.enabled = true;

        ActivityInfo activity = new ActivityInfo();
        activity.packageName = packageName;
        activity.name = packageName + ".LauncherActivity";
        activity.applicationInfo = installed.applicationInfo;
        activity.enabled = true;
        activity.exported = true;
        installed.activities = new ActivityInfo[] { activity };

        mPackageManager.installPackage(installed);
        mPackageManager.setPackagesForUid(uid, packageName);
        return installed;
    }

    private ResolveInfo addLauncherMatch(PackageInfo installed, String category) {
        Intent intent = new Intent(Intent.ACTION_MAIN).addCategory(category);
        ResolveInfo match = new ResolveInfo();
        match.activityInfo = installed.activities[0];
        match.match = IntentFilter.MATCH_CATEGORY_EMPTY;
        mPackageManager.addResolveInfoForIntentNoDefaults(intent, match);
        return match;
    }

    private void setLauncherEnabledSetting(PackageInfo host, int setting) {
        ComponentName launcher = new ComponentName(host.packageName, host.activities[0].name);
        mContext.getPackageManager().setComponentEnabledSetting(launcher, setting, PackageManager.DONT_KILL_APP);
    }

    private String resolve(int uid) {
        return GentvHomeContentSecurity.resolveTrustedHostPackage(mContext, uid);
    }
}
