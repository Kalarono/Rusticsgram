package io.rustics.gram;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class ReleaseDownloadTest {
    private final Context app=RuntimeEnvironment.getApplication();
    private final File cache=new File(app.getCacheDir(),"release-update");
    private static final String SUMS=ReleaseClientTest.HASH+"  "+ReleaseClientTest.APK+"\n";

    private ReleaseDownload fetch(String apk) throws Exception {
        return ReleaseDownload.fetch(app,ReleaseClientTest.release(),
                new ReleaseClientTest.Fake(SUMS,apk),n->{});
    }

    @Test public void needsSpaceForDownloadAndInstallerAndKeepsAReserve() throws Exception {
        long mib=1024L*1024;
        assertThrows(ReleaseDownload.NoSpace.class,()->ReleaseDownload.checkSpace(60*mib,30*mib));
        ReleaseDownload.checkSpace(100*mib,30*mib);
        assertThrows(ReleaseDownload.NoSpace.class,()->ReleaseDownload.checkSpace(0,20*mib));
    }

    @Test public void cancelledAndPartialFilesAreNotAvailableToTheInstaller() throws Exception {
        assertThrows(ReleaseClient.Interrupted.class,()->fetch("ab"));
        assertEquals(0,cache.list().length);
        assertThrows(ReleaseClient.Invalid.class,()->fetch("123"));
        assertEquals(0,cache.list().length);
        try{
            assertThrows(ReleaseClient.Interrupted.class,()->ReleaseDownload.fetch(app,
                    ReleaseClientTest.release(),new ReleaseClientTest.Fake(SUMS,"abc"),
                    n->Thread.currentThread().interrupt()));
        }finally{Thread.interrupted();}
        assertEquals(0,cache.list().length);
    }

    @Test public void installerCopyRechecksWhatActuallyLeavesThePrivateCache() throws Exception {
        try(ReleaseDownload file=fetch("abc")){
            ByteArrayOutputStream out=new ByteArrayOutputStream();
            file.copyTo(out);
            assertEquals("abc",out.toString("UTF-8"));
            assertThrows(ReleaseClient.Invalid.class,()->file.verify(app));
            try(FileOutputStream substitute=new FileOutputStream(file.apk)){
                substitute.write(new byte[]{1,2,3});
            }
            assertThrows(ReleaseClient.Invalid.class,()->file.copyTo(new ByteArrayOutputStream()));
        }
        assertEquals(0,cache.list().length);
    }

    @Test public void newRequestRemovesAbandonedFilesOnly() throws Exception {
        try(ReleaseDownload first=fetch("abc")){
            File stale=new File(cache,UUID.randomUUID()+".apk"),other=new File(cache,"keep.txt");
            assertTrue(stale.createNewFile());
            assertTrue(other.createNewFile());
            try(ReleaseDownload next=fetch("abc")){
                assertFalse(stale.exists());
                assertTrue(other.exists());
                assertTrue(first.apk.isFile());
                assertTrue(next.apk.isFile());
                assertNotEquals(first.apk,next.apk);
            }
            assertTrue(first.apk.isFile());
        }
    }
}
