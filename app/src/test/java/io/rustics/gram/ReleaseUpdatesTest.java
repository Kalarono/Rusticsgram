package io.rustics.gram;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.shadows.ShadowActivity;
import org.robolectric.shadows.ShadowAlertDialog;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34,qualifiers="w320dp-h568dp-mdpi")
public class ReleaseUpdatesTest {
    private static View find(View view,String label){
        if(view instanceof TextView && ((TextView)view).getText().toString().contains(label))return view;
        if(view instanceof ViewGroup){
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++){
                View found=find(group.getChildAt(i),label);
                if(found!=null)return found;
            }
        }
        return null;
    }

    private static View ui(Activity host,String label){
        return find(host.getWindow().getDecorView(),label);
    }

    @Test public void signedOutSettingsOpenThePrivateUpdater() throws Exception {
        ActivityController<InterfaceSettingsTest.OfflineActivity> controller=Robolectric.buildActivity(
                InterfaceSettingsTest.OfflineActivity.class).setup();
        MainActivity host=controller.get();
        try{
            new AppSettings(host).show(false);
            View root=ShadowAlertDialog.getLatestAlertDialog().getWindow().getDecorView();
            View label=find(root,"Обновления приложения");
            assertNotNull(label);
            ((View)label.getParent()).performClick();
            Intent open=Shadow.<ShadowActivity>extract(host).getNextStartedActivity();
            assertNotNull(open);
            assertEquals("io.rustics.gram.ReleaseUpdates",open.getComponent().getClassName());
            assertFalse(host.getPackageManager().getActivityInfo(open.getComponent(),0).exported);
        }finally{controller.pause().stop().destroy();}
    }
}
