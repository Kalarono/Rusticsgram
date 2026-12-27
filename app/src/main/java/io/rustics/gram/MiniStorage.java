package io.rustics.gram;

// WebStorageCompat finishes deletion asynchronously on the UI thread.
// Never let two windows load or erase the shared mini-app profile at once.
final class MiniStorage {
    interface Purge { void clear(Runnable done); }
    private static Object active;
    private final Object ticket=new Object();
    private final Purge purge;
    private boolean closed,loaded;

    MiniStorage(Purge purge){this.purge=purge;}

    boolean begin(Runnable ready){
        if(active!=null || closed)return false;
        active=ticket;
        try{
            purge.clear(()->{
                if(active!=ticket || loaded)return;
                if(closed){active=null;return;}
                loaded=true;
                ready.run();
            });
            return true;
        }catch(RuntimeException | LinkageError error){
            if(active==ticket && !loaded)active=null;
            return false;
        }
    }

    void end(){
        if(closed)return;
        closed=true;
        // A cancelled pre-load purge will release the ticket in its callback.
        if(active!=ticket || !loaded)return;
        try{
            purge.clear(()->{if(active==ticket)active=null;});
        }catch(RuntimeException | LinkageError error){
            // Every future session still has to clear the profile before use.
            if(active==ticket)active=null;
        }
    }
}
