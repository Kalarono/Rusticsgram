package io.rustics.gram;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.Metadata;
import androidx.media3.common.MimeTypes;
import androidx.media3.container.Mp4LocationData;
import androidx.media3.muxer.BufferInfo;
import androidx.media3.muxer.Muxer;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Collections;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class StoryMetadataTest {
    @Rule public TemporaryFolder files=new TemporaryFolder();

    @Test public void metadataFromTheInputCannotPublishTheRecordingLocation() throws Exception {
        File file=files.newFile("output.mp4");
        Mp4LocationData location=new Mp4LocationData(12.3456f,-2f);
        try(Muxer muxer=new StoryVideoEncoder.StreamableMuxer().create(file.getAbsolutePath())){
            // Synthetic packets suffice to check the MP4 container. No codec is needed.
            Format track=new Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).setChannelCount(2)
                    .setSampleRate(48000).setInitializationData(Collections.singletonList(new byte[]{17,(byte)144}))
                    .setMetadata(new Metadata(location)).build();
            int id=muxer.addTrack(track);
            muxer.addMetadataEntry(location);
            for(int i=0;i<3;i++)muxer.writeSampleData(id,ByteBuffer.wrap(new byte[8]),
                    new BufferInfo(i*21333L,8,C.BUFFER_FLAG_KEY_FRAME));
        }
        assertTrue(StoryVideoSpec.isStreamableMp4(file));
        String boxes=new String(Files.readAllBytes(file.toPath()),StandardCharsets.ISO_8859_1);
        assertFalse(boxes.contains("+12.3456-2.0000/"));
    }
}
