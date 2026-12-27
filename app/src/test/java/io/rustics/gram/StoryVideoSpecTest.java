package io.rustics.gram;

import static org.junit.Assert.*;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class StoryVideoSpecTest {
    @Rule public TemporaryFolder files=new TemporaryFolder();

    private File mp4(String... boxes) throws Exception {
        File file=files.newFile();
        try(DataOutputStream out=new DataOutputStream(new FileOutputStream(file))){
            for(String box:boxes){out.writeInt(12);out.writeBytes(box);out.writeInt(0);}
        }
        return file;
    }

    @Test public void metadataMustPrecedeMediaDataForStreaming() throws Exception {
        assertTrue(StoryVideoSpec.isStreamableMp4(mp4("ftyp","moov","mdat")));
        assertFalse(StoryVideoSpec.isStreamableMp4(mp4("ftyp","mdat","moov")));
        assertFalse(StoryVideoSpec.isStreamableMp4(mp4("ftyp","moov")));
    }

    @Test public void onlyPortraitHevcWithinSixtySecondsIsAccepted(){
        assertTrue(StoryVideoSpec.validTrack("video/hevc",720,1280,0,12_375_000));
        assertTrue(StoryVideoSpec.validTrack("video/hevc",720,1280,0,60_000_000));
        assertFalse(StoryVideoSpec.validTrack("video/avc",720,1280,0,1_000_000));
        assertFalse(StoryVideoSpec.validTrack("video/hevc",1280,720,90,1_000_000));
        assertFalse(StoryVideoSpec.validTrack("video/hevc",720,1280,0,0));
        assertFalse(StoryVideoSpec.validTrack("video/hevc",720,1280,0,60_000_001));
    }

    @Test public void keyFramesCoverTheWholeVideo(){
        StoryVideoSpec.SyncFrames frames=new StoryVideoSpec.SyncFrames();
        frames.add(0);frames.add(1_000_000);frames.add(2_000_000);
        assertTrue(frames.covers(2_500_000));
        assertFalse(frames.covers(3_500_000));
        frames.add(4_000_000);
        assertFalse(frames.covers(4_500_000));
        assertFalse(new StoryVideoSpec.SyncFrames().covers(1_000_000));
    }
}
