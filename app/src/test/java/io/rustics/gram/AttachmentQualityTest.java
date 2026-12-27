package io.rustics.gram;

import org.junit.Test;
import static org.junit.Assert.*;

public class AttachmentQualityTest {
    @Test public void lowerPhotoQualityProducesSmallerEstimateWithoutUpscaling() {
        long small=AttachmentQualitySpec.photoBytes(4000,3000,AttachmentQualitySpec.Profile.ECONOMY);
        long balanced=AttachmentQualitySpec.photoBytes(4000,3000,AttachmentQualitySpec.Profile.BALANCED);
        assertTrue(small>0);
        assertTrue(balanced>small);
        assertEquals(AttachmentQualitySpec.photoBytes(800,600,AttachmentQualitySpec.Profile.BALANCED),
                AttachmentQualitySpec.photoBytes(600,800,AttachmentQualitySpec.Profile.BALANCED));
    }

    @Test public void videoEstimateUsesFullDurationAndOriginalKeepsExactSize() {
        assertTrue(AttachmentQualitySpec.videoBytes(60_000,AttachmentQualitySpec.Profile.BALANCED)
                >AttachmentQualitySpec.videoBytes(60_000,AttachmentQualitySpec.Profile.ECONOMY));
        assertEquals(12345,AttachmentQualitySpec.estimateOriginal(12345));
        assertTrue(AttachmentQualitySpec.fits(32L*1024*1024));
        assertFalse(AttachmentQualitySpec.fits(32L*1024*1024+1));
        assertFalse(AttachmentQualitySpec.fits(0));
    }
}
