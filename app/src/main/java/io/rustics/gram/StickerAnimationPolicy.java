package io.rustics.gram;

/** Admission rules for inline sticker playback. */
final class StickerAnimationPolicy {
    static boolean eligible(boolean moving, boolean foreground, boolean visible,
                            boolean powerSave, long file, String format) {
        return !moving && foreground && visible && !powerSave && file > 0 &&
                ("stickerFormatTgs".equals(format) || "stickerFormatWebm".equals(format));
    }

    static boolean hasCapacity(String format, int active, int video) {
        return active < 2 && (!("stickerFormatWebm".equals(format)) || video == 0);
    }

}
