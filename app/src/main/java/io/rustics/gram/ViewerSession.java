package io.rustics.gram;

import java.io.File;
import org.json.JSONObject;

/** Bound to a single ordinary media dialog. No album prefetch or persisted playback grant. */
final class ViewerSession implements Media.Controls {
    private static long serial;
    private final MainActivity host;
    private final Conversation room;
    private final JSONObject source;
    private final String kind;
    private final long message, file;
    private final int slot, epoch;
    private final File movie;
    private final long length, modified;
    private long pending;
    private final Runnable timeout=this::expired;

    ViewerSession(MainActivity host,Conversation room,JSONObject event){
        this.host=host;
        this.room=room;
        source=event.optJSONObject("source");
        kind=event.optString("kind");
        message=source.optLong("message");
        file=source.optLong("file");
        slot=host.client.slot();
        epoch=host.client.epoch();
        movie="video".equals(kind)?new File(event.optString("path")):null;
        length=movie==null?0:movie.length();
        modified=movie==null?0:movie.lastModified();
    }

    private boolean current(){
        if(!host.ordinarySource(room,source))return false;
        if(!"photo".equals(kind) && !"video".equals(kind))return true;
        JSONObject media=room.currentItem(message).optJSONObject("media");
        return media!=null && kind.equals(media.optString("kind"));
    }

    void check(Conversation shown){
        if(room!=shown || !current())host.media.close();
        else if(pending!=0 && !canFloat())cancelCheck();
    }

    @Override public Runnable previous(){return move(-1);}
    @Override public Runnable next(){return move(1);}
    private Runnable move(int step){
        if(file<=0 || !current())return null;
        JSONObject other=room.albumNeighbor(message,step);
        if(other==null)return null;
        long to=other.optLong("id"), otherFile=other.optJSONObject("media").optLong("file");
        String album=other.optString("albumId");
        return ()->{
            JSONObject target=room.albumNeighbor(message,step);
            if(!current() || target==null || target.optLong("id")!=to
                    || !album.equals(target.optString("albumId"))
                    || target.optJSONObject("media").optLong("file")!=otherFile){
                host.notice(Texts.get(R.string.viewer_changed));
                return;
            }
            host.media.close();
            host.cmd("media","id",to,"chat",room.id,"generation",source.optLong("generation"),
                    "topic",source.optLong("topic"),"fromAlbum",message,"albumId",album,"file",otherFile);
        };
    }

    private boolean canFloat(){
        return movie!=null && file>0 && length>0 && current() && room.canShowPicture(message)
                && host.client.currentConnection(slot,epoch) && host.client.readyForPush(slot)
                && !host.calls.active() && !host.voice.recording() && VideoPicture.supported(host)
                && movie.isFile() && movie.canRead() && movie.length()==length && movie.lastModified()==modified;
    }

    @Override public Runnable picture(){
        return canFloat()?this::request:null;
    }

    private void request(){
        if(pending!=0)return;
        if(!canFloat()){unavailable();return;}
        pending=++serial;
        host.cmd("picture","action","open","token",pending,"chat",room.id,
                "generation",source.optLong("generation"),"topic",source.optLong("topic"),
                "id",message,"file",file,"path",movie.getAbsolutePath(),"size",length);
        host.main.postDelayed(timeout,30000);
    }

    void result(JSONObject e){
        if(pending==0 || pending!=e.optLong("token"))return;
        if(!"ready".equals(e.optString("state"))){
            pending=0;
            host.main.removeCallbacks(timeout);
            unavailable();
            return;
        }
        int position=host.media.videoPosition();
        if(position<0 || !canFloat()){expired();return;}
        long token=pending;
        pending=0;
        host.main.removeCallbacks(timeout);
        if(VideoPicture.offer(host,token,movie,length,modified,position)){
            host.media.close();
        }else{
            host.cmd("picture","action","stop","token",token);
            unavailable();
        }
    }

    private void unavailable(){host.notice(Texts.get(R.string.viewer_unavailable));}
    private void expired(){
        if(pending==0)return;
        cancelCheck();
        unavailable();
    }

    void cancelCheck(){
        if(pending==0)return;
        host.main.removeCallbacks(timeout);
        long token=pending;
        pending=0;
        host.cmd("picture","action","stop","token",token);
    }
}
