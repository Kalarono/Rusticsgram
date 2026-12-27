package io.rustics.gram;

import org.junit.Test;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.util.Arrays;

import static org.junit.Assert.*;

public class DocumentTextTest {
    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Charset CP1251 = Charset.forName("windows-1251");

    private static DocumentText read(byte[] bytes) throws IOException {
        return DocumentText.read(new ByteArrayInputStream(bytes));
    }

    private static byte[] withBom(String bomHex, byte[] bytes) {
        byte[] result = new byte[bytes.length + bomHex.length() / 2];
        for (int i = 0; i < bomHex.length(); i += 2) {
            result[i / 2] = (byte) Integer.parseInt(bomHex.substring(i, i + 2), 16);
        }
        System.arraycopy(bytes, 0, result, result.length - bytes.length, bytes.length);
        return result;
    }

    private static void rejected(byte[] bytes) throws Exception {
        try {
            read(bytes);
            fail("Expected an IOException");
        } catch (IOException expected) {
            // Invalid input is rejected.
        }
    }

    @Test public void utf8AndLineEndings() throws Exception {
        DocumentText result = read("Привет\r\nмир\r! \t\n🙂".getBytes(UTF8));
        assertEquals("Привет\nмир\n! \t\n🙂", result.text);
        assertEquals("UTF-8", result.encoding);
        assertFalse(result.truncated);
    }

    @Test public void joinersInNamesAndEmojiRemainTextButBidiOverridesDoNot() throws Exception {
        String value="👩‍💻, 👩‍👩‍👧‍👦, می‌روم";
        assertEquals(value,read(value.getBytes("UTF-8")).text);
        rejected("notes\u202Efdp.exe".getBytes("UTF-8"));
    }

    @Test public void byteOrderMarks() throws Exception {
        String value = "Текст 🙂\n";
        String[] encodings = {"UTF-8", "UTF-16LE", "UTF-16BE"};
        String[] boms = {"efbbbf", "fffe", "feff"};
        for (int i = 0; i < encodings.length; i++) {
            DocumentText result = read(withBom(boms[i], value.getBytes(encodings[i])));
            assertEquals(value, result.text);
            assertEquals(encodings[i], result.encoding);
            assertFalse(result.truncated);
        }
    }

    @Test public void russianWindows1251Fallback() throws Exception {
        DocumentText result = read("Привет, мир!".getBytes(CP1251));
        assertEquals("Привет, мир!", result.text);
        assertEquals("windows-1251", result.encoding);
    }

    @Test public void rejectsBinaryAndControls() throws Exception {
        rejected(new byte[] {'a', 0, 'b'});
        rejected(new byte[] {'a', 1, 'b'});
        rejected(new byte[] {'a', 127, 'b'});
        rejected(new byte[] {(byte) 0x80, (byte) 0x81, (byte) 0x82});
    }

    @Test public void rejectsBrokenBomPayloads() throws Exception {
        rejected(withBom("efbbbf", new byte[] {(byte) 0xc3, 0x28}));
        rejected(withBom("fffe", new byte[] {0x41}));
        rejected(withBom("feff", new byte[] {(byte) 0xd8, 0x00}));
        rejected(withBom("fffe0000", new byte[] {0x41, 0, 0, 0}));
    }

    @Test public void outputLimitDoesNotSplitSurrogates() throws Exception {
        char[] chars = new char[65535];
        Arrays.fill(chars, 'a');
        DocumentText result = read((new String(chars) + "🙂z").getBytes(UTF8));
        assertEquals(65535, result.text.length());
        assertTrue(result.truncated);
        assertFalse(Character.isHighSurrogate(result.text.charAt(result.text.length() - 1)));
    }

    @Test public void inputLimitDoesNotSplitUtf8() throws Exception {
        char[] chars = new char[131071];
        Arrays.fill(chars, 'a');
        DocumentText result = read((new String(chars) + "🙂tail").getBytes(UTF8));
        assertEquals(65536, result.text.length());
        assertTrue(result.truncated);
        assertEquals("UTF-8", result.encoding);
    }

    @Test public void inputLimitDoesNotSplitUtf16Surrogate() throws Exception {
        char[] chars = new char[65534];
        Arrays.fill(chars, 'a');
        DocumentText result = read(withBom("fffe", (new String(chars) + "🙂tail").getBytes("UTF-16LE")));
        assertEquals(65534, result.text.length());
        assertTrue(result.truncated);
    }

    @Test public void neverReadsBeyondPrefixAndOneByte() throws Exception {
        final byte[] data = new byte[300000];
        Arrays.fill(data, (byte) 'a');
        ByteArrayInputStream input = new ByteArrayInputStream(data);
        DocumentText result = DocumentText.read(input);
        assertTrue(result.truncated);
        assertEquals(131073, data.length - input.available());
    }

    @Test public void exactLimitIsNotTruncated() throws Exception {
        char[] chars = new char[65536];
        Arrays.fill(chars, 'a');
        DocumentText result = read(new String(chars).getBytes(UTF8));
        assertEquals(65536, result.text.length());
        assertFalse(result.truncated);
    }
}
