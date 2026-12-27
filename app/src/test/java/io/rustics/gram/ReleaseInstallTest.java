package io.rustics.gram;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.net.Uri;
import android.provider.Settings;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowPendingIntent;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class ReleaseInstallTest {
    private final Context app=RuntimeEnvironment.getApplication();

    @Test public void installationAccessIsLimitedToThisPackage(){
        Intent settings=ReleaseInstall.settings(app);
        assertEquals(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,settings.getAction());
        assertEquals(Uri.parse("package:"+app.getPackageName()),settings.getData());
        assertFalse(ReleaseInstall.allowed(app));
        assertEquals(-1,app.checkSelfPermission(android.Manifest.permission.REQUEST_INSTALL_PACKAGES));
    }

    @Test public void systemCallbackCannotBeReroutedAndOnlyMatchesItsSession(){
        PendingIntent callback=ReleaseInstall.status(app,247);
        ShadowPendingIntent shadow=Shadow.extract(callback);
        assertTrue(shadow.isBroadcastIntent());
        assertTrue((shadow.getFlags()&PendingIntent.FLAG_MUTABLE)!=0);
        Intent intent=shadow.getSavedIntent();
        assertEquals(ReleaseInstall.class.getName(),intent.getComponent().getClassName());
        assertEquals(app.getPackageName(),intent.getComponent().getPackageName());
        assertEquals(-1,ReleaseInstall.session(intent));
        intent.putExtra(PackageInstaller.EXTRA_SESSION_ID,99);
        assertEquals(-1,ReleaseInstall.session(intent));
        intent.putExtra(PackageInstaller.EXTRA_SESSION_ID,247);
        assertEquals(247,ReleaseInstall.session(intent));
        intent.setAction("other");
        assertEquals(-1,ReleaseInstall.session(intent));
    }

    @Test public void rejectedOrAbortedSessionsNeverLookSuccessful(){
        assertEquals(R.string.update_failed,ReleaseInstall.message(PackageInstaller.STATUS_FAILURE));
        assertEquals(R.string.update_no_space,ReleaseInstall.message(PackageInstaller.STATUS_FAILURE_STORAGE));
        assertEquals(R.string.update_cancelled,ReleaseInstall.message(PackageInstaller.STATUS_FAILURE_ABORTED));
        assertEquals(R.string.update_complete,ReleaseInstall.message(PackageInstaller.STATUS_SUCCESS));
    }
}
