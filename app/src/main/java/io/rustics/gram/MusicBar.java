package io.rustics.gram;

import android.app.AlertDialog;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import org.json.JSONObject;
import java.text.NumberFormat;
import static io.rustics.gram.Ui.*;

/** Activity-owned controls. Closing a screen leaves the service playing. */
final class MusicBar {
    final MusicService player;
    private final MainActivity host;
    private final Ui ui;
    private final LinearLayout bar;
    private final ImageButton toggle,next;
    private final TextView title,detail;
    private QueueDialog queue;

    MusicBar(MainActivity host,LinearLayout page,MusicService player){
        this.host=host;
        this.player=player;
        ui=host.ui;
        bar=ui.row();
        bar.setBackgroundColor(ui.tint);
        toggle=toggleButton();
        bar.addView(toggle);
        LinearLayout label=ui.col();
        label.setMinimumHeight(ui.dp(48));
        label.setContentDescription(Texts.get(R.string.ui_playback_queue));
        label.setOnClickListener(v->{if(queue==null)queue=new QueueDialog();});
        ui.touch(label,ui.tint,8);
        title=ui.text("",15,ui.ink,true);
        detail=ui.text("",13,ui.muted,false);
        ui.line(title);
        ui.line(detail);
        label.addView(title,FILL,WRAP);
        label.addView(detail,FILL,WRAP);
        ui.flex(bar,label);
        next=nextButton();
        bar.addView(next);
        bar.addView(ui.icon(R.drawable.ic_close,Texts.get(R.string.ui_stop_playback),player::stop));
        page.addView(bar,0,new LinearLayout.LayoutParams(FILL,WRAP));
    }

    private ImageButton toggleButton(){
        return ui.icon(R.drawable.ic_music_play,Texts.get(R.string.ui_continue),()->player.play(!player.wantsPlay()));
    }

    private ImageButton nextButton(){
        return ui.icon(R.drawable.ic_music_next,Texts.get(R.string.ui_next_track),()->player.select(player.index()+1));
    }

    private void updateToggle(ImageButton button){
        boolean playing=player.wantsPlay();
        button.setContentDescription(playing?Texts.get(R.string.ui_pause):Texts.get(R.string.ui_continue));
        button.setImageResource(playing?R.drawable.ic_music_pause:R.drawable.ic_music_play);
        button.setColorFilter(ui.accent);
    }

    void update(){
        JSONObject track=player.track(player.index());
        title.setText(MusicService.title(track));
        String status=player.loading()?Texts.get(R.string.ui_loading):track.optString("performer");
        detail.setText((player.index()+1)+Texts.get(R.string.ui_of)+player.size()+(status.isEmpty()?"":"  ·  "+status));
        next.setVisibility(player.index()+1<player.size()?View.VISIBLE:View.GONE);
        updateToggle(toggle);
        if(queue!=null)queue.update();
    }

    void close(){
        if(queue!=null)queue.dialog.dismiss();
        ((ViewGroup)bar.getParent()).removeView(bar);
    }

    private final class QueueDialog extends BaseAdapter implements SeekBar.OnSeekBarChangeListener {
        private final AlertDialog dialog;
        private final ImageButton previous,pause,forward;
        private final TextView name,artist,time,caption;
        private final Button speed;
        private final SeekBar position=new SeekBar(host);
        private final Runnable tick=this::progress;
        private JSONObject dragging;

        QueueDialog(){
            ListView list=new ListView(host);
            list.setContentDescription(Texts.get(player.voice()?R.string.voice_playback_title:R.string.ui_tracks));
            LinearLayout header=ui.col();
            ui.pad(header,16,12);
            name=ui.text("",18,ui.ink,true);
            name.setGravity(Gravity.CENTER);
            header.addView(name,FILL,WRAP);
            artist=ui.text("",14,ui.muted,false);
            artist.setGravity(Gravity.CENTER);
            header.addView(artist,FILL,WRAP);
            time=ui.text("",13,ui.muted,false);
            time.setGravity(Gravity.CENTER);
            position.setContentDescription(Texts.get(R.string.ui_playback_position));
            position.setProgressTintList(ColorStateList.valueOf(ui.accent));
            position.setThumbTintList(ColorStateList.valueOf(ui.accent));
            position.setMinimumHeight(ui.dp(44));
            position.setOnSeekBarChangeListener(this);
            header.addView(position,FILL,WRAP);
            header.addView(time,FILL,WRAP);
            LinearLayout actions=ui.row();
            actions.setGravity(Gravity.CENTER);
            previous=ui.icon(R.drawable.ic_music_previous,Texts.get(R.string.ui_previous_track),()->player.select(player.index()-1));
            forward=nextButton();
            pause=toggleButton();
            actions.addView(previous);
            actions.addView(pause);
            actions.addView(forward);
            header.addView(actions,FILL,WRAP);
            if(player.voice()){
                LinearLayout voiceActions=ui.row();
                voiceActions.setGravity(Gravity.CENTER);
                Button rewind=new Button(host);
                rewind.setText(Texts.get(R.string.voice_playback_rewind));
                rewind.setContentDescription(Texts.get(R.string.voice_playback_rewind));
                rewind.setOnClickListener(v->player.seek((long)player.position()-10000));
                Button jump=new Button(host);
                jump.setText(Texts.get(R.string.voice_playback_forward));
                jump.setContentDescription(Texts.get(R.string.voice_playback_forward));
                jump.setOnClickListener(v->player.seek((long)player.position()+10000));
                voiceActions.addView(rewind);
                voiceActions.addView(jump);
                header.addView(voiceActions,FILL,WRAP);
                speed=new Button(host);
                speed.setContentDescription(Texts.get(R.string.voice_playback_speed));
                speed.setOnClickListener(v->{player.cycleSpeed();update();});
                header.addView(speed,FILL,WRAP);
            }else speed=null;
            caption=ui.text("",15,ui.ink,false);
            header.addView(caption,FILL,WRAP);
            list.addHeaderView(header,null,false);
            list.setAdapter(this);
            list.setOnItemClickListener((parent,row,i,id)->player.select(i-list.getHeaderViewsCount()));
            dialog=new AlertDialog.Builder(host).setTitle(Texts.get(player.voice()?R.string.voice_playback_title:R.string.ui_queue)).setView(list)
                    .setPositiveButton(Texts.get(R.string.ui_collapse),null)
                    .setNegativeButton(Texts.get(R.string.ui_stop),(d,i)->player.stop()).create();
            dialog.setOnDismissListener(d->{
                host.main.removeCallbacks(tick);
                if(queue==this)queue=null;
            });
            dialog.show();
            update();
        }

        void update(){
            name.setText(title.getText());
            artist.setText(player.track(player.index()).optString("performer"));
            artist.setVisibility(artist.length()==0?View.GONE:View.VISIBLE);
            caption.setText(player.caption());
            caption.setVisibility(player.caption().isEmpty()?View.GONE:View.VISIBLE);
            previous.setEnabled(player.index()>0);
            previous.setAlpha(previous.isEnabled()?1f:.3f);
            forward.setEnabled(player.index()+1<player.size());
            forward.setAlpha(forward.isEnabled()?1f:.3f);
            updateToggle(pause);
            if(speed!=null){
                NumberFormat format=NumberFormat.getNumberInstance(Texts.locale());
                format.setMaximumFractionDigits(1);
                speed.setText(String.format(Texts.locale(),Texts.get(R.string.voice_playback_speed_value),
                        format.format(player.speed())));
                speed.setContentDescription(Texts.get(R.string.voice_playback_speed)+", "+speed.getText());
            }
            position.setMax(player.duration());
            position.setEnabled(player.duration()>0);
            progress();
            notifyDataSetChanged();
        }

        @Override public void onStartTrackingTouch(SeekBar bar){dragging=player.track(player.index());}
        @Override public void onStopTrackingTouch(SeekBar bar){
            if(player==MusicService.current() && dragging==player.track(player.index()))player.seek(bar.getProgress());
            dragging=null;
        }
        @Override public void onProgressChanged(SeekBar bar,int ms,boolean user){
            if(user && dragging==null)player.seek(ms);
            time.setText(Media.playbackTime(ms)+" / "+Media.playbackTime(bar.getMax()));
        }

        private void progress(){
            host.main.removeCallbacks(tick);
            if(!dialog.isShowing() || player!=MusicService.current())return;
            if(dragging==null){
                position.setProgress(player.position());
                time.setText(player.loading()?Texts.get(R.string.ui_loading):Media.playbackTime(position.getProgress())
                        +" / "+Media.playbackTime(player.duration()));
            }
            if(!player.loading() && player.wantsPlay())host.main.postDelayed(tick,500);
        }

        @Override public int getCount(){return player.size();}
        @Override public JSONObject getItem(int i){return player.track(i);}
        @Override public long getItemId(int i){return getItem(i).optLong("id");}
        @Override public View getView(int i,View recycled,ViewGroup parent){
            TextView label=recycled==null?ui.text("",15,ui.ink,false):(TextView)recycled;
            ui.pad(label,18,10);
            label.setMaxLines(2);
            label.setGravity(Gravity.CENTER_VERTICAL);
            label.setMinHeight(ui.dp(48));
            boolean selected=i==player.index();
            label.setTextColor(selected?ui.accent:ui.ink);
            label.setBackgroundColor(selected?ui.tint:0);
            String artist=getItem(i).optString("performer");
            label.setText((i+1)+".  "+MusicService.title(getItem(i))+(artist.isEmpty()?"":"\n"+artist));
            return label;
        }
    }
}
