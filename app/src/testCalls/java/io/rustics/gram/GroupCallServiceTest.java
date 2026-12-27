package io.rustics.gram;

import android.Manifest;
import android.app.Application;
import android.app.Notification;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowApplication;
import org.robolectric.shadows.ShadowPendingIntent;
import org.robolectric.shadows.ShadowService;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class GroupCallServiceTest {
    private static final class Owner implements GroupCallService.Owner {
        int failures, ends, stops;
        public void serviceFailed(){ failures++; }
        public void hangUp(){ ends++; }
        public void stopPresentation(){ stops++; }
    }

    private Application app(){
        Application app=RuntimeEnvironment.getApplication();
        Texts.configure(app);
        return app;
    }

    private Intent next(Application app){
        Intent intent=Shadow.<ShadowApplication>extract(app).getNextStartedService();
        assertNotNull(intent);
        return intent;
    }

    private Notification notification(GroupCallService service){
        Notification n=Shadow.<ShadowService>extract(service).getLastForegroundNotification();
        assertNotNull(n);
        return n;
    }

    private Intent action(Notification n,int index){
        return Shadow.<ShadowPendingIntent>extract(n.actions[index].actionIntent).getSavedIntent();
    }

    @Test public void listenerBecomesForegroundBeforeReady(){
        Application app=app();
        Owner owner=new Owner();
        GroupCallService service=Robolectric.buildService(GroupCallService.class).create().get();
        int[] ready={0};
        try {
            GroupCallService.apply(app,owner,false,false,false,()->ready[0]++);
            assertEquals(0,ready[0]);
            service.onStartCommand(next(app),0,1);
            assertEquals(1,ready[0]);
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,service.getForegroundServiceType());
            Notification n=notification(service);
            assertEquals("Групповой звонок",n.extras.getCharSequence(Notification.EXTRA_TITLE).toString());
            assertEquals(1,n.actions.length);
            assertEquals("Завершить",n.actions[0].title.toString());
        } finally {
            GroupCallService.finish(app,owner);
            service.onDestroy();
        }
    }

    @Test @Config(sdk=23) public void legacyForegroundWorksWithoutTypeFlags(){
        Application app=app();
        Owner owner=new Owner();
        GroupCallService service=Robolectric.buildService(GroupCallService.class).create().get();
        try {
            int[] ready={0};
            GroupCallService.apply(app,owner,false,false,false,()->ready[0]++);
            service.onStartCommand(next(app),0,1);
            assertEquals(1,ready[0]);
            assertEquals(1,notification(service).actions.length);
        } finally {
            GroupCallService.finish(app,owner);
            service.onDestroy();
        }
    }

    @Test public void onlyLatestReadyRunsAndFinishCancelsPendingReady(){
        Application app=app();
        Owner owner=new Owner();
        GroupCallService service=Robolectric.buildService(GroupCallService.class).create().get();
        int[] ready={0};
        try {
            GroupCallService.apply(app,owner,false,false,false,()->ready[0]+=10);
            Intent start=next(app);
            GroupCallService.apply(app,owner,false,false,false,()->ready[0]++);
            service.onStartCommand(start,0,1);
            assertEquals(1,ready[0]);
            GroupCallService.finish(app,owner);
            GroupCallService.apply(app,owner,false,false,false,()->ready[0]+=100);
            Intent later=next(app);
            GroupCallService.finish(app,owner);
            service.onStartCommand(later,0,2);
            assertEquals(1,ready[0]);
        } finally {
            GroupCallService.finish(app,owner);
            service.onDestroy();
        }
    }

    @Test public void staleSessionAndSharingActionsCannotAffectNewSessionOrPresentation(){
        Application app=app();
        Owner first=new Owner(), second=new Owner();
        GroupCallService service=Robolectric.buildService(GroupCallService.class).create().get();
        try {
            GroupCallService.apply(app,first,false,false,true,()->{});
            service.onStartCommand(next(app),0,1);
            Notification n=notification(service);
            assertEquals(2,n.actions.length);
            assertEquals("Остановить показ",n.actions[1].title.toString());
            Intent oldEnd=action(n,0), oldStop=action(n,1);
            GroupCallService.apply(app,first,false,false,false,()->{});
            GroupCallService.apply(app,first,false,false,true,()->{});
            service.onStartCommand(oldStop,0,2);
            assertEquals(0,first.stops);
            GroupCallService.apply(app,second,false,false,false,()->{});
            service.onStartCommand(oldEnd,0,3);
            service.onStartCommand(oldStop,0,4);
            assertEquals(0,second.ends);
            assertEquals(0,second.stops);
            GroupCallService.apply(app,second,false,false,true,()->{});
            Intent stop=action(notification(service),1);
            service.onStartCommand(stop,0,5);
            service.onStartCommand(stop,0,6);
            assertEquals(1,second.stops);
            service.onStartCommand(action(notification(service),0),0,7);
            assertEquals(1,second.ends);
        } finally {
            GroupCallService.finish(app,first);
            GroupCallService.finish(app,second);
            service.onDestroy();
        }
    }

    @Test public void grantedTracksChangeTypesAndPermissionFailureReleasesOwner(){
        Application app=app();
        ShadowApplication shadow=Shadow.extract(app);
        shadow.grantPermissions(Manifest.permission.RECORD_AUDIO,Manifest.permission.CAMERA);
        Owner owner=new Owner();
        GroupCallService service=Robolectric.buildService(GroupCallService.class).create().get();
        try {
            GroupCallService.apply(app,owner,false,false,false,()->{});
            service.onStartCommand(next(app),0,1);
            int base=ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
            int projection=ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
            int mic=ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
            int camera=ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA;
            int[] ready={0};
            GroupCallService.apply(app,owner,true,true,true,()->ready[0]++);
            assertEquals(base|projection|mic|camera,service.getForegroundServiceType());
            assertEquals(1,ready[0]);
            GroupCallService.apply(app,owner,false,false,false,()->ready[0]++);
            assertEquals(base,service.getForegroundServiceType());
            shadow.denyPermissions(Manifest.permission.RECORD_AUDIO);
            GroupCallService.apply(app,owner,true,false,false,()->ready[0]++);
            assertEquals(1,owner.failures);
            assertEquals(2,ready[0]);
            GroupCallService.apply(app,owner,false,false,false,()->ready[0]++);
            assertNotNull(next(app));
        } finally {
            GroupCallService.finish(app,owner);
            service.onDestroy();
        }
    }

    @Test public void replacementIgnoresDelayedStartAndOldFinish(){
        Application app=app();
        Owner first=new Owner(), second=new Owner();
        GroupCallService service=Robolectric.buildService(GroupCallService.class).create().get();
        int[] ready={0};
        try {
            GroupCallService.apply(app,first,false,false,false,()->ready[0]+=10);
            Intent old=next(app);
            GroupCallService.apply(app,second,false,false,false,()->ready[0]++);
            Intent latest=next(app);
            GroupCallService.finish(app,first);
            service.onStartCommand(old,0,1);
            assertEquals(0,ready[0]);
            service.onStartCommand(latest,0,2);
            assertEquals(1,ready[0]);
            assertEquals(0,first.failures);
        } finally {
            GroupCallService.finish(app,second);
            service.onDestroy();
        }
    }

    @Test public void callbackFailureReleasesTheCurrentOwner(){
        Application app=app();
        Owner owner=new Owner();
        GroupCallService service=Robolectric.buildService(GroupCallService.class).create().get();
        try {
            GroupCallService.apply(app,owner,false,false,false,()->{throw new IllegalStateException("capture failed");});
            service.onStartCommand(next(app),0,1);
            assertEquals(1,owner.failures);
            int[] ready={0};
            GroupCallService.apply(app,owner,false,false,false,()->ready[0]++);
            assertNotNull(next(app));
            assertEquals(0,ready[0]);
        } finally {
            GroupCallService.finish(app,owner);
            service.onDestroy();
        }
    }}
