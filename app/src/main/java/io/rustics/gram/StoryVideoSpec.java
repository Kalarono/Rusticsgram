package io.rustics.gram;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;

/** Checks the container and track information required by inputStoryContentVideo. */
final class StoryVideoSpec {
    static final int WIDTH=720, HEIGHT=1280;
    static final long MAX_BYTES=32L*1024*1024, MAX_DURATION_US=60_000_000L;
    private StoryVideoSpec() {}

    static boolean validTrack(String mime,int width,int height,int rotation,long durationUs){
        return "video/hevc".equalsIgnoreCase(mime) && width==WIDTH && height==HEIGHT && rotation==0
                && durationUs>0 && durationUs<=MAX_DURATION_US;
    }

    static final class SyncFrames {
        // Allow one frame of encoder scheduling jitter around the one-second interval.
        private static final long MAX_GAP_US=1_050_000;
        private long last=-1;
        private boolean valid=true;
        void add(long timeUs){
            if(timeUs<0 || (last<0 ? timeUs>50_000 : timeUs<=last || timeUs-last>MAX_GAP_US))valid=false;
            last=timeUs;
        }
        boolean covers(long durationUs){
            return valid && last>=0 && durationUs>last && durationUs-last<=MAX_GAP_US;
        }
    }

    static boolean isStreamableMp4(File file){
        try(RandomAccessFile in=new RandomAccessFile(file,"r")){
            long length=in.length(), position=0;
            boolean ftyp=false, moov=false;
            byte[] type=new byte[4];
            for(int boxes=0; boxes<1024 && position<=length-8; boxes++){
                in.seek(position);
                long size=in.readInt() & 0xffffffffL;
                in.readFully(type);
                String name=new String(type,StandardCharsets.US_ASCII);
                int header=8;
                if(size==1){
                    if(position>length-16)return false;
                    size=in.readLong();header=16;
                }else if(size==0)size=length-position;
                if(size<header || size>length-position)return false;
                if(name.equals("ftyp"))ftyp=true;
                if(name.equals("moov"))moov=true;
                if(name.equals("mdat"))return ftyp && moov;
                position+=size;
            }
        }catch(IOException | SecurityException ignored){}
        return false;
    }
}
