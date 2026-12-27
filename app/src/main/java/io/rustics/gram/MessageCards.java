package io.rustics.gram;

import android.app.AlertDialog;
import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.location.Location;
import android.location.LocationManager;
import android.net.Uri;
import android.provider.ContactsContract;
import android.text.InputFilter;
import android.text.InputType;
import android.text.method.DigitsKeyListener;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.location.LocationManagerCompat;
import androidx.core.os.CancellationSignal;
import org.json.JSONObject;
import java.math.BigDecimal;
import java.util.concurrent.atomic.AtomicInteger;

final class MessageCards {
    private MessageCards() {}
    private static final String COARSE=android.Manifest.permission.ACCESS_COARSE_LOCATION;

    static double[] coordinates(String latitude, String longitude) {
        try {
            return coordinates(decimal(latitude),decimal(longitude));
        } catch (NumberFormatException | NullPointerException e) { return null; }
    }

    private static double[] coordinates(double lat,double lon){
        return Math.abs(lat)<=90 && Math.abs(lon)<=180 ? new double[]{lat,lon} : null;
    }

    private static String plain(double value){
        return BigDecimal.valueOf(value).stripTrailingZeros().toPlainString();
    }

    private static double decimal(String value) {
        String s=value.trim().replace(',', '.');
        if(!s.matches("[+-]?(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)"))throw new NumberFormatException();
        return Double.parseDouble(s);
    }

    static String phone(String value) {
        if(value==null)return null;
        StringBuilder out=new StringBuilder();
        for(char c:value.trim().toCharArray()){
            if(c>='0' && c<='9' || c=='+' && out.length()==0)out.append(c);
            else if(c!=' ' && c!='(' && c!=')' && c!='-' && c!='.')return null;
        }
        int digits=out.length()-(out.length()>0 && out.charAt(0)=='+'?1:0);
        return digits>=3 && digits<=20?out.toString():null;
    }

    private static boolean visible(JSONObject row) {
        return row!=null && !row.optBoolean("ad") && !row.optBoolean("pending")
                && !row.optBoolean("spoiler") && !row.optBoolean("timed") && !row.optBoolean("ephemeral");
    }

    private static boolean current(MainActivity host, Conversation room, int epoch, long generation, long id, String card) {
        if(!host.showsConversation(room) || !room.cardsExportAllowed()
                || host.client.epoch()!=epoch || room.attachmentGeneration()!=generation)return false;
        JSONObject row=room.currentItem(id);
        JSONObject now=row==null?null:row.optJSONObject("card");
        return visible(row) && row.optBoolean("cardExport") && now!=null && card.equals(now.toString());
    }

    static boolean open(MainActivity host, Conversation room, JSONObject row) {
        JSONObject card=row==null?null:row.optJSONObject("card");
        if(card==null)return false;
        String kind=card.optString("kind");
        if(!kind.equals("contact") && !kind.equals("location") && !kind.equals("venue"))return false;
        long id=row.optLong("id"), generation=room.attachmentGeneration();
        int epoch=host.client.epoch();
        String snapshot=card.toString();
        if(!visible(row) || id<=0 || !current(host,room,epoch,generation,id,snapshot)){
            host.notice(Texts.get(R.string.ui_card_actions_unavailable));
            return true;
        }
        AlertDialog.Builder dialog=Dialogs.alert(host);
        if(kind.equals("contact")){
            String name=(card.optString("firstName")+" "+card.optString("lastName")).trim();
            String number=phone(card.optString("phone"));
            dialog.setTitle(Texts.get(R.string.ui_contact)).setMessage(name+(number==null?"":"\n"+number));
            if(!name.isEmpty() || number!=null){
                dialog.setPositiveButton(Texts.get(R.string.ui_add_contact),(d,w)->{
                    if(!current(host,room,epoch,generation,id,snapshot))return;
                    Intent insert=new Intent(Intent.ACTION_INSERT,ContactsContract.Contacts.CONTENT_URI);
                    if(!name.isEmpty())insert.putExtra(ContactsContract.Intents.Insert.NAME,name);
                    if(number!=null)insert.putExtra(ContactsContract.Intents.Insert.PHONE,number);
                    launch(host,insert);
                });
            }
            if(number!=null)dialog.setNeutralButton(Texts.get(R.string.ui_dial),(d,w)->{
                if(current(host,room,epoch,generation,id,snapshot))
                    launch(host,new Intent(Intent.ACTION_DIAL,Uri.fromParts("tel",number,null)));
            });
        } else {
            double[] point=coordinates(card.optDouble("latitude"),card.optDouble("longitude"));
            if(point==null){host.notice(Texts.get(R.string.ui_invalid_location));return true;}
            String title=card.optString("title"), address=card.optString("address");
            String position=plain(point[0])+","+plain(point[1]);
            String details=(title.isEmpty()?"":title+"\n")+(address.isEmpty()?"":address+"\n")+position;
            int accuracy=(int)Math.ceil(card.optDouble("accuracy",0));
            if(accuracy>0)details+=Texts.get(R.string.ui_accuracy_about)+accuracy+Texts.get(R.string.ui_m);
            dialog.setTitle(card.optBoolean("live")?Texts.get(R.string.ui_live_location_from_broadcast):
                kind.equals("venue")?Texts.get(R.string.ui_place):Texts.get(R.string.ui_location)).setMessage(details);
            dialog.setPositiveButton(Texts.get(R.string.ui_open_map),(d,w)->{
                if(current(host,room,epoch,generation,id,snapshot))
                    launch(host,new Intent(Intent.ACTION_VIEW,Uri.parse("geo:"+position+"?q="+position)));
            });
        }
        dialog.setNegativeButton(Texts.get(R.string.ui_close),null);
        room.showDialog(dialog);
        return true;
    }

    private static void launch(MainActivity host, Intent intent) {
        try { host.startActivity(intent); }
        catch (ActivityNotFoundException | SecurityException | IllegalArgumentException e) {
            host.notice(Texts.get(R.string.ui_no_app_can_perform_this_action));
        }
    }

    static void compose(MainActivity host, Conversation room, boolean location) {
        Composer composer=new Composer(host,room,location);
        if(composer.valid())composer.show();
    }

    interface BotLocation {
        boolean valid();
        void confirm(double[] point,int accuracy);
        void cancel();
    }

    static AlertDialog botLocation(MainActivity host,Conversation room,String destination,BotLocation share){
        Composer composer=new Composer(host,room,true,destination,share);
        if(!composer.valid())return null;
        composer.show();
        return composer.form;
    }

    private static final class Composer {
        final MainActivity host;
        final Conversation room;
        final boolean location;
        final long generation, reply;
        final int epoch;
        final String botDestination;
        final BotLocation botShare;
        EditText first, last, phone, latitude, longitude;
        Button locate;
        double[] locatedPoint;
        int accuracy;
        AlertDialog form,confirmation;
        boolean sent;

        Composer(MainActivity host,Conversation room,boolean location) {
            this(host,room,location,null,null);
        }

        Composer(MainActivity host,Conversation room,boolean location,String destination,BotLocation share){
            this.host=host;this.room=room;this.location=location;
            botDestination=destination;botShare=share;
            generation=room.attachmentGeneration();reply=room.attachmentReply();epoch=host.client.epoch();
        }

        boolean valid() {
            return !sent && host.client.epoch()==epoch && host.showsConversation(room) && room.sameAttachmentContext(generation,reply)
                    && !room.mediaOnly() && room.attachmentOptionsAllowed() && (botShare==null || botShare.valid());
        }

        EditText field(LinearLayout layout,String hint,int type,int limit) {
            EditText input=new EditText(host);
            input.setSingleLine(true);input.setInputType(type);input.setHint(hint);
            input.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(limit)});
            layout.addView(input);
            return input;
        }

        void show() {
            LinearLayout layout=new LinearLayout(host);
            layout.setOrientation(LinearLayout.VERTICAL);
            int pad=(int)(20*host.getResources().getDisplayMetrics().density);
            layout.setPadding(pad,0,pad,0);
            if(location){
                if(botShare!=null){
                    TextView recipient=new TextView(host);
                    recipient.setTextSize(16);
                    recipient.setText(Texts.get(R.string.bot_share_destination)+" "+botDestination);
                    layout.addView(recipient);
                }
                int type=InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL|InputType.TYPE_NUMBER_FLAG_SIGNED;
                latitude=field(layout,Texts.get(R.string.ui_latitude_from_90_to_90),type,32);
                longitude=field(layout,Texts.get(R.string.ui_longitude_from_180_to_180),type,32);
                for(EditText input:new EditText[]{latitude,longitude}){
                    input.setKeyListener(DigitsKeyListener.getInstance("0123456789+-.,"));
                    input.setRawInputType(type);
                }
                locate=new Button(host);
                locate.setText(Texts.get(R.string.ui_get_approximate_location));
                locate.setOnClickListener(v->host.cardPicker.locate(this));
                layout.addView(locate);
            } else {
                first=field(layout,Texts.get(R.string.ui_name_2),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PERSON_NAME,64);
                last=field(layout,Texts.get(R.string.ui_last_name),InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PERSON_NAME,64);
                phone=field(layout,Texts.get(R.string.ui_phone),InputType.TYPE_CLASS_PHONE,32);
                Button pick=new Button(host);
                pick.setText(Texts.get(R.string.ui_select_contact));
                pick.setOnClickListener(v->host.cardPicker.pick(this));
                layout.addView(pick);
            }
            ScrollView scroll=new ScrollView(host);
            scroll.addView(layout);
            AlertDialog.Builder builder=Dialogs.alert(host)
                .setTitle(botShare!=null?Texts.get(R.string.bot_share_location_title):
                    location?Texts.get(R.string.ui_send_location):Texts.get(R.string.ui_send_contact)).setView(scroll)
                .setNegativeButton(Texts.get(R.string.ui_cancel),null).setPositiveButton(Texts.get(R.string.ui_next),null);
            form=room.showDialog(builder);
            form.setOnDismissListener(d->{
                host.cardPicker.dismiss(this);
                if(confirmation!=null && confirmation.isShowing())confirmation.dismiss();
                if(botShare!=null && !sent)botShare.cancel();
            });
            if(form.getWindow()!=null)form.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
            form.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->review());
        }

        void review() {
            if(!valid()){form.dismiss();return;}
            String name="", surname="", number=null, summary;
            double[] point=null;
            int radius=0;
            if(location){
                point=coordinates(latitude.getText().toString(),longitude.getText().toString());
                if(point==null){latitude.setError(Texts.get(R.string.ui_check_coordinates));return;}
                summary=plain(point[0])+", "+plain(point[1]);
                if(java.util.Arrays.equals(locatedPoint,point)){
                    radius=accuracy;
                    summary+=radius>0?Texts.get(R.string.ui_accuracy_about)+radius+Texts.get(R.string.ui_m):Texts.get(R.string.ui_approximate_location);
                }
            } else {
                name=first.getText().toString().trim();surname=last.getText().toString().trim();
                number=phone(phone.getText().toString());
                if(name.isEmpty() || !plainName(name) || !plainName(surname)){
                    first.setError(Texts.get(R.string.ui_enter_a_name_2));return;
                }
                if(number==null){phone.setError(Texts.get(R.string.ui_check_the_phone_number));return;}
                summary=(name+" "+surname).trim()+"\n"+number;
            }
            final String firstName=name, lastName=surname, tel=number;
            final double[] position=point;
            final int meters=radius;
            String destination=botShare==null?room.destination():botDestination;
            AlertDialog confirm=room.showDialog(Dialogs.alert(host)
                .setTitle(botShare==null?Texts.get(R.string.ui_send_to)+destination+"»?":
                    Texts.get(R.string.bot_share_location_title))
                .setMessage(botShare==null?summary:Texts.get(R.string.bot_share_destination)+" "+destination+"\n\n"+summary)
                .setNegativeButton(Texts.get(R.string.ui_back),null).setPositiveButton(Texts.get(R.string.ui_send),(d,w)->{
                    if(!valid() || !form.isShowing() || (botShare==null && !destination.equals(room.destination())))return;
                    sent=true;
                    if(botShare!=null){botShare.confirm(position,meters);form.dismiss();return;}
                    if(location)host.cmd("sendCard","chat",room.id,"generation",generation,"reply",reply,
                        "kind","location","latitude",position[0],"longitude",position[1],"accuracy",meters);
                    else host.cmd("sendCard","chat",room.id,"generation",generation,"reply",reply,
                        "kind","contact","firstName",firstName,"lastName",lastName,"phone",tel);
                    room.afterExtraSend();
                }));
            confirmation=confirm;
            confirm.setOnDismissListener(d->{if(sent && form!=null)form.dismiss();});
        }

        void locating(boolean active){
            latitude.setEnabled(!active);
            longitude.setEnabled(!active);
            form.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(!active);
            locate.setText(active?Texts.get(R.string.ui_cancel_search):Texts.get(R.string.ui_get_approximate_location));
        }

    }

    private static boolean plainName(String name) {
        for(char c:name.toCharArray())if(Character.isISOControl(c)
                || c=='\u200e' || c=='\u200f' || c>='\u202a' && c<='\u202e'
                || c>='\u2066' && c<='\u2069')return false;
        return true;
    }

    static final class Picker {
        private static final int FIRST=1600, COUNT=1600;
        private static final AtomicInteger NEXT=new AtomicInteger();
        private volatile int serial;
        private int request=-1;
        private Composer composer;
        private Composer seeking;
        private int permissionCode=-1;
        private CancellationSignal signal;
        private final Runnable timeout=()->located(null);

        void reset() {
            stopLocation();
            serial++;request=-1;composer=null;
        }

        void dismiss(Composer source){
            if(source==seeking)stopLocation();
            if(source==composer)reset();
        }

        void stopLocation(){
            if(seeking==null)return;
            Composer source=seeking;
            seeking=null;
            permissionCode=-1;
            source.host.main.removeCallbacks(timeout);
            if(signal!=null)try{signal.cancel();}catch(SecurityException ignored){}
            signal=null;
            source.locating(false);
        }

        void locate(Composer source){
            if(seeking!=null){stopLocation();return;}
            if(!source.valid())return;
            seeking=source;
            source.locating(true);
            if(source.host.checkSelfPermission(COARSE)==PackageManager.PERMISSION_GRANTED){
                startLocation();
                return;
            }
            permissionCode=FIRST+COUNT+(NEXT.getAndIncrement() & Integer.MAX_VALUE)%COUNT;
            source.host.requestPermissions(new String[]{COARSE},permissionCode);
        }

        boolean permission(int code,boolean granted){
            if(code<0 || code!=permissionCode || seeking==null)return false;
            permissionCode=-1;
            if(!granted || !seeking.valid())stopLocation();
            else startLocation();
            return true;
        }

        private void startLocation(){
            MainActivity host=seeking.host;
            LocationManager manager=host.getSystemService(LocationManager.class);
            if(manager==null || host.checkSelfPermission(COARSE)!=PackageManager.PERMISSION_GRANTED){
                located(null);
                return;
            }
            try{
                String provider=LocationManager.NETWORK_PROVIDER;
                if(!manager.isProviderEnabled(provider)){
                    if(android.os.Build.VERSION.SDK_INT<31 || !manager.isProviderEnabled(LocationManager.FUSED_PROVIDER)){
                        located(null);
                        return;
                    }
                    provider=LocationManager.FUSED_PROVIDER;
                }
                CancellationSignal ticket=new CancellationSignal();
                signal=ticket;
                host.main.postDelayed(timeout,15000);
                LocationManagerCompat.getCurrentLocation(manager,provider,ticket,host.main::post,point->{
                    if(ticket==signal)located(point);
                });
            }catch(SecurityException | IllegalArgumentException e){located(null);}
        }

        private void located(Location fix){
            Composer source=seeking;
            stopLocation();
            if(source==null || !source.valid() || !source.form.isShowing())return;
            double[] point=fix==null?null:coordinates(fix.getLatitude(),fix.getLongitude());
            if(point==null){
                source.host.notice(Texts.get(R.string.ui_location_unavailable_enter_coordinates_manually));
                return;
            }
            source.locatedPoint=point;
            // TDLib caps horizontal_accuracy at 1500 m. Omit a larger uncertainty
            // rather than describing the point to the recipient as more precise.
            source.accuracy=fix.hasAccuracy() && fix.getAccuracy()>0 && fix.getAccuracy()<=1500
                    ?(int)Math.ceil(fix.getAccuracy()):0;
            source.latitude.setText(plain(point[0]));
            source.longitude.setText(plain(point[1]));
        }

        void pick(Composer source) {
            if(composer!=null || !source.valid())return;
            serial++;
            request=FIRST+(NEXT.getAndIncrement() & Integer.MAX_VALUE)%COUNT;
            composer=source;
            try {
                source.host.startActivityForResult(new Intent(Intent.ACTION_PICK,
                    ContactsContract.CommonDataKinds.Phone.CONTENT_URI),request);
            } catch (ActivityNotFoundException | SecurityException e) {
                reset();source.host.notice(Texts.get(R.string.ui_contact_picker_unavailable));
            }
        }

        boolean result(int code,int result,Intent data) {
            if(code<FIRST || code>=FIRST+COUNT)return false;
            if(code!=request)return true;
            Composer source=composer;
            int ticket=serial;
            request=-1;composer=null;
            Uri uri=data==null?null:data.getData();
            if(result!=Activity.RESULT_OK || source==null || !source.valid())return true;
            if(uri==null || !"content".equals(uri.getScheme())
                    || !ContactsContract.AUTHORITY.equals(uri.getAuthority())
                    || uri.getLastPathSegment()==null || !uri.getLastPathSegment().matches("[0-9]+")){
                source.host.notice(Texts.get(R.string.ui_choose_one_number_or_enter_it_manually));
                return true;
            }
            Media.DECODER.execute(()->{
                if(ticket!=serial)return;
                String name=null,number=null;
                boolean failed=false;
                String[] columns={ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                        ContactsContract.CommonDataKinds.Phone.NUMBER};
                try(Cursor c=source.host.getContentResolver().query(uri,columns,null,null,null)){
                    if(c!=null && c.moveToFirst()){
                        name=c.isNull(0)?"":c.getString(0);
                        number=c.isNull(1)?"":c.getString(1);
                    }
                } catch (RuntimeException e) {failed=true;}
                final String selectedName=name,selectedNumber=number;
                final boolean error=failed;
                source.host.runOnUiThread(()->{
                    if(ticket!=serial || !source.valid() || source.form==null || !source.form.isShowing())return;
                    if(error){source.host.notice(Texts.get(R.string.ui_couldnt_read_selected_contact));return;}
                    if(selectedName!=null && selectedNumber!=null){
                        source.first.setText(selectedName);source.last.setText("");
                        source.phone.setText(selectedNumber);
                    }
                });
            });
            return true;
        }
    }
}
