package io.rustics.gram;

import android.app.Activity;
import android.graphics.Typeface;
import android.text.Spanned;
import android.text.style.StyleSpan;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class RichTextTest {
    private JSONObject entity(String type, int offset, int length) throws Exception {
        return new JSONObject().put("offset", offset).put("length", length)
                .put("type", new JSONObject().put("@type", type));
    }

    @Test public void acceptsOnlyWebUrls() {
        assertTrue(RichText.safeUrl("https://example.org/a?q=1"));
        assertTrue(RichText.safeUrl("http://example.org"));
        for (String url : new String[]{"javascript:alert(1)", "tg://resolve", "file:///tmp/a",
                "https://example.org@evil.org", "https://example.org/\nabc", "//example.org", "https:abc"})
            assertFalse(url, RichText.safeUrl(url));
    }

    @Test public void hiddenCustomEmojiHasNoDrawableUntilRevealed() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        TextView view = new TextView(activity);
        JSONObject covered=entity("textEntityTypeCustomEmoji",0,2);
        covered.getJSONObject("type").put("custom_emoji_id","42");
        JSONObject visible=entity("textEntityTypeCustomEmoji",3,2);
        visible.getJSONObject("type").put("custom_emoji_id","43");
        RichText.bind(view,new JSONObject().put("text","👍 👎")
                .put("entities",new JSONArray().put(covered).put(visible)
                        .put(entity("textEntityTypeSpoiler",0,2))),null);
        assertFalse(RichText.hasEmoji(view,"42"));
        assertTrue(RichText.hasEmoji(view,"43"));
    }

    @Test public void bindsUtf16AndClearsRecycledText() throws Exception {
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        TextView view = new TextView(activity);
        JSONObject item = new JSONObject().put("text", "😀bold")
                .put("entities", new JSONArray().put(entity("textEntityTypeBold", 2, 4))
                        .put(entity("textEntityTypeItalic", 1, 1))
                        .put(entity("textEntityTypeUnderline", 3, 100)));
        RichText.bind(view, item, null);
        Spanned text = (Spanned)view.getText();
        StyleSpan[] styles = text.getSpans(0, text.length(), StyleSpan.class);
        assertEquals(1, styles.length);
        assertEquals(Typeface.BOLD, styles[0].getStyle());
        assertEquals(2, text.getSpanStart(styles[0]));
        RichText.bind(view, new JSONObject().put("text", "plain"), null);
        text = (Spanned)view.getText();
        assertEquals("plain", text.toString());
        assertEquals(0, text.getSpans(0, text.length(), StyleSpan.class).length);
    }
}
