package io.rustics.gram;

import java.nio.ByteBuffer;
import org.junit.Test;
import static org.junit.Assert.*;

public class GroupProjectionTest {
    @Test public void redPixelsBecomeLimitedRangeBt601I420() {
        ByteBuffer rgba = ByteBuffer.wrap(new byte[] {
                (byte) 255, 0, 0, (byte) 255, (byte) 255, 0, 0, (byte) 255,
                (byte) 255, 0, 0, (byte) 255, (byte) 255, 0, 0, (byte) 255
        });
        assertArrayEquals(new byte[] {82, 82, 82, 82, 90, (byte) 240},
                GroupProjection.toI420(rgba, 2, 2, 8, 4));
    }

    @Test public void fitsLandscapeAndPortraitWithinEven720Bounds() {
        assertArrayEquals(new int[] {720, 404}, GroupProjection.fitDimensions(1920, 1080));
        assertArrayEquals(new int[] {404, 720}, GroupProjection.fitDimensions(1080, 1920));
        assertArrayEquals(new int[] {320, 240}, GroupProjection.fitDimensions(321, 241));
    }

    @Test public void hiddenAndStoppedSessionsNeverDeliverAndRateIsLimited() {
        final int[] count = {0};
        GroupProjection.Sink sink = new GroupProjection.Sink() {
            public void frame(byte[] data, int width, int height, long timestampMs) { count[0]++; }
            public void stopped() { }
        };
        GroupProjection.FrameGate gate = new GroupProjection.FrameGate(sink);
        byte[] frame = new byte[6];
        gate.deliver(frame, 2, 2, 0, 0);
        gate.deliver(frame, 2, 2, 1, 83_333_333L);
        gate.setVisible(false);
        gate.deliver(frame, 2, 2, 2, 100_000_000L);
        gate.setVisible(true);
        gate.deliver(frame, 2, 2, 3, 100_000_000L);
        assertTrue(gate.stop());
        assertFalse(gate.stop());
        gate.setVisible(true);
        gate.deliver(frame, 2, 2, 4, 200_000_000L);
        assertEquals(2, count[0]);
    }

    @Test public void paddedRowsAndPixelsRespectBufferPositionAndLimit() {
        ByteBuffer rgba = ByteBuffer.allocate(32);
        for (int i = 0; i < rgba.capacity(); i++) rgba.put(i, (byte) 85);
        int[] offsets = {3, 8, 18, 23};
        int[] values = {0, 255, 128, 64};
        for (int i = 0; i < offsets.length; i++) {
            for (int channel = 0; channel < 3; channel++)
                rgba.put(offsets[i] + channel, (byte) values[i]);
        }
        rgba.position(3);
        rgba.limit(27);
        assertArrayEquals(new byte[] {16, (byte) 235, 126, 71, (byte) 128, (byte) 128},
                GroupProjection.toI420(rgba, 2, 2, 15, 5));
        assertEquals(3, rgba.position());
        assertEquals(27, rgba.limit());
    }

    private static void invalid(ByteBuffer data, int width, int height, int row, int pixel) {
        try {
            GroupProjection.toI420(data, width, height, row, pixel);
            fail("Invalid layout accepted");
        } catch (IllegalArgumentException expected) { }
    }

    @Test public void rejectsTruncatedOddOversizedAndOverlappingLayouts() {
        invalid(ByteBuffer.allocate(15), 2, 2, 8, 4);
        invalid(ByteBuffer.allocate(32), 3, 2, 12, 4);
        invalid(ByteBuffer.allocate(32), 2, 3, 8, 4);
        invalid(ByteBuffer.allocate(32), 722, 2, 2888, 4);
        invalid(ByteBuffer.allocate(32), 2, 2, 7, 4);
        invalid(ByteBuffer.allocate(32), 2, 2, Integer.MAX_VALUE, Integer.MAX_VALUE);
        invalid(ByteBuffer.allocate(32), 2, 2, 8, 3);
    }
}
