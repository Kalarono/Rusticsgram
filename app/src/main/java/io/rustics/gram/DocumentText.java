package io.rustics.gram;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;

/** A bounded, plain-text preview. The caller owns the original file. */
final class DocumentText {
    static final int MAX_INPUT_BYTES = 128 * 1024;
    static final int MAX_TEXT_UNITS = 64 * 1024;

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Charset UTF16LE = Charset.forName("UTF-16LE");
    private static final Charset UTF16BE = Charset.forName("UTF-16BE");
    private static final Charset WINDOWS_1251 = Charset.forName("windows-1251");

    final String text, encoding;
    final boolean truncated;

    private DocumentText(String text, String encoding, boolean truncated) {
        this.text = text;
        this.encoding = encoding;
        this.truncated = truncated;
    }

    static DocumentText read(File file) throws IOException {
        try (InputStream input = new FileInputStream(file)) {
            return read(input);
        }
    }

    /** Reads at most MAX_INPUT_BYTES + 1 bytes and leaves the stream open. */
    static DocumentText read(InputStream input) throws IOException {
        byte[] bytes = new byte[MAX_INPUT_BYTES + 1];
        int count = 0;
        while (count < bytes.length) {
            int n = input.read(bytes, count, bytes.length - count);
            if (n < 0) break;
            if (n == 0) {
                int next = input.read();
                if (next < 0) break;
                bytes[count++] = (byte) next;
            } else {
                count += n;
            }
        }
        boolean inputTruncated = count > MAX_INPUT_BYTES;
        int length = Math.min(count, MAX_INPUT_BYTES);
        int offset = 0;
        Charset charset = UTF8;
        boolean bom = false;
        if (startsWith(bytes, length, 0xff, 0xfe, 0x00, 0x00)
                || startsWith(bytes, length, 0x00, 0x00, 0xfe, 0xff)) {
            throw new IOException("UTF-32 is not supported");
        } else if (startsWith(bytes, length, 0xef, 0xbb, 0xbf)) {
            offset = 3;
            bom = true;
        } else if (startsWith(bytes, length, 0xff, 0xfe)) {
            charset = UTF16LE;
            offset = 2;
            bom = true;
        } else if (startsWith(bytes, length, 0xfe, 0xff)) {
            charset = UTF16BE;
            offset = 2;
            bom = true;
        }

        String decoded;
        try {
            decoded = decode(bytes, offset, length, charset, inputTruncated);
        } catch (CharacterCodingException invalidUtf8) {
            if (bom) throw new IOException("Invalid " + charset.name() + " document", invalidUtf8);
            try {
                decoded = decode(bytes, 0, length, WINDOWS_1251, inputTruncated);
            } catch (CharacterCodingException invalid1251) {
                throw new IOException("Invalid text encoding", invalid1251);
            }
            if (!looksLikeCyrillic(decoded)) {
                throw new IOException("Invalid UTF-8 and no recognizable Cyrillic text", invalidUtf8);
            }
            charset = WINDOWS_1251;
        }
        validateText(decoded);
        return normalizeAndLimit(decoded, charset.name(), inputTruncated);
    }

    private static boolean startsWith(byte[] bytes, int length, int... prefix) {
        if (length < prefix.length) return false;
        for (int i = 0; i < prefix.length; i++) {
            if ((bytes[i] & 0xff) != prefix[i]) return false;
        }
        return true;
    }

    private static String decode(byte[] bytes, int offset, int end, Charset charset,
                                 boolean truncated) throws CharacterCodingException {
        CharsetDecoder decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer input = ByteBuffer.wrap(bytes, offset, end - offset);
        CharBuffer output = CharBuffer.allocate(end - offset);
        // An incomplete final sequence is left unread when the prefix was cut.
        CoderResult result = decoder.decode(input, output, !truncated);
        if (result.isError()) result.throwException();
        if (result.isOverflow()) throw new IllegalStateException("Unexpected decoder overflow");
        if (!truncated) {
            result = decoder.flush(output);
            if (result.isError()) result.throwException();
            if (result.isOverflow()) throw new IllegalStateException("Unexpected decoder overflow");
        }
        output.flip();
        return output.toString();
    }

    private static boolean looksLikeCyrillic(String text) {
        int letters = 0, cyrillic = 0, run = 0, longestRun = 0;
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isLetter(cp)) {
                letters++;
                if ((cp >= '\u0410' && cp <= '\u044f') || cp == '\u0401' || cp == '\u0451') {
                    cyrillic++;
                    longestRun = Math.max(longestRun, ++run);
                } else {
                    run = 0;
                }
            } else {
                run = 0;
            }
        }
        return cyrillic >= 2 && longestRun >= 2 && cyrillic * 2 >= letters;
    }

    private static void validateText(String text) throws IOException {
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if ((Character.isISOControl(cp) && cp != '\t' && cp != '\r' && cp != '\n')
                    || (Character.getType(cp) == Character.FORMAT && cp != 0x200c && cp != 0x200d)) {
                throw new IOException("Document contains non-text control characters");
            }
        }
    }

    private static DocumentText normalizeAndLimit(String decoded, String encoding, boolean truncated) {
        StringBuilder text = new StringBuilder(Math.min(decoded.length(), MAX_TEXT_UNITS));
        for (int i = 0; i < decoded.length();) {
            int cp = decoded.codePointAt(i);
            i += Character.charCount(cp);
            if (cp == '\r') {
                if (i < decoded.length() && decoded.charAt(i) == '\n') i++;
                cp = '\n';
            }
            if (text.length() + Character.charCount(cp) > MAX_TEXT_UNITS) {
                truncated = true;
                break;
            }
            text.appendCodePoint(cp);
        }
        return new DocumentText(text.toString(), encoding, truncated);
    }
}
