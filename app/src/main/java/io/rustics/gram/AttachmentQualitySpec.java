package io.rustics.gram;

/** Settings and approximate sizes for the attachment quality picker. */
final class AttachmentQualitySpec {
    static final long LIMIT=32L*1024*1024;
    enum Profile {
        ECONOMY(960,65,1_000_000), BALANCED(1600,88,2_500_000), ORIGINAL(0,0,0);
        final int edge, jpeg, bitrate;
        Profile(int edge,int jpeg,int bitrate){this.edge=edge;this.jpeg=jpeg;this.bitrate=bitrate;}
    }
    static long photoBytes(int width,int height,Profile profile){
        if(width<=0 || height<=0 || profile==null || profile==Profile.ORIGINAL)return 0;
        double scale=Math.min(1.0,(double)profile.edge/Math.max(width,height));
        double pixels=(double)width*height*scale*scale;
        return Math.max(1024,Math.round(pixels*(profile==Profile.ECONOMY?0.24:0.55)));
    }

    static long videoBytes(long durationMs,Profile profile){
        if(durationMs<=0 || profile==null || profile==Profile.ORIGINAL)return 0;
        double bytes=durationMs/1000.0*(profile.bitrate+128_000)/8.0*1.04;
        return bytes>=Long.MAX_VALUE?Long.MAX_VALUE:Math.max(1,Math.round(bytes));
    }
    static long estimateOriginal(long bytes){return Math.max(0,bytes);}
    static boolean fits(long bytes){return bytes>0 && bytes<=LIMIT;}
}
