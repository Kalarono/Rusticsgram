package io.rustics.gram;

import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;
import java.util.Locale;

/** The UI language is shared by the activity and by services started without it. */
final class Texts {
    private static volatile Texts current;
    private final Locale language;
    private final Resources resources;

    private Texts(Context context,Locale language){
        this.language=language;
        Configuration config=new Configuration();
        config.fontScale=0;
        config.setLocale(language);
        resources=context.createConfigurationContext(config).getResources();
    }

    static void configure(Context context){
        String code=AppSettings.preferences(context).getString("ui.language","ru");
        Locale language="en".equals(code)?Locale.ENGLISH:new Locale("ru");
        Texts previous=current;
        Context app=context.getApplicationContext();
        current=new Texts(app,language);
        if(android.os.Build.VERSION.SDK_INT>=26 && (previous==null || !language.equals(previous.language)))
            AlertChannel.renameExisting(app);
    }

    static Locale locale(){return current.language;}
    static String code(){return locale().getLanguage();}
    static String get(int id){return current.resources.getString(id);}
    static String quantity(int id,long count){
        // Keep the last two digits for Russian plural rules even for very large totals.
        int quantity=count>Integer.MAX_VALUE?100+(int)(count%100):(int)count;
        return current.resources.getQuantityString(id,quantity,count);
    }
}
