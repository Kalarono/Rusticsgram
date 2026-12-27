package io.rustics.gram;

import android.graphics.Typeface;
import android.text.Spanned;
import android.text.style.*;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=34)
public class DocumentMarkupTest {
    @Test public void previewStylesHeadingsListsQuotesAndCodeWithoutOpeningAnything() {
        String source="# Hello\n- **bold** and *italic*\n> quote\n`inline`\n```java\n**literal**\n```\n"
                +"[link](https://example.org) ![image](file:///private) <script>bad()</script>";
        Spanned page=(Spanned)DocumentMarkup.pages(source,true).get(0);
        String rendered=page.toString();
        assertTrue(rendered,rendered.startsWith("Hello\n• bold and italic\n"));
        assertTrue(rendered.contains("quote"));
        assertTrue(rendered.contains("inline"));
        assertTrue(rendered.contains("**literal**"));
        assertTrue(rendered.contains("<script>bad()</script>"));
        assertTrue(rendered.contains("https://example.org"));
        assertTrue(page.getSpans(0,page.length(),RelativeSizeSpan.class).length>0);
        assertTrue(page.getSpans(0,page.length(),TypefaceSpan.class).length>=2);
        int start=rendered.indexOf("italic");
        assertEquals(Typeface.ITALIC,page.getSpans(start,start+6,StyleSpan.class)[0].getStyle());
        assertEquals(0,page.getSpans(0,page.length(),ClickableSpan.class).length);
        assertEquals(0,page.getSpans(0,page.length(),ImageSpan.class).length);
    }

    @Test public void plainTextAndLongLinesKeepEveryCharacterIncludingSupplementaryEmoji() {
        StringBuilder text=new StringBuilder("**plain**\n");
        for(int i=0;i<10000;i++)text.append("🙂x");
        List<CharSequence> pages=DocumentMarkup.pages(text.toString(),false);
        assertTrue(pages.size()>1);
        StringBuilder joined=new StringBuilder();
        for(CharSequence page:pages){
            assertFalse(page instanceof Spanned);
            assertTrue(page.length()<=8192);
            assertFalse(Character.isLowSurrogate(page.charAt(0)));
            assertFalse(Character.isHighSurrogate(page.charAt(page.length()-1)));
            joined.append(page);
        }
        assertEquals(text.toString(),joined.toString());
        assertEquals(1,DocumentMarkup.pages("",false).size());
    }

    @Test public void maximumInputCannotCreateUnboundedLayoutsOrSpans() {
        StringBuilder text=new StringBuilder();
        while(text.length()<DocumentText.MAX_TEXT_UNITS)text.append("**a** *b* `c`\n");
        int spans=0;
        List<CharSequence> pages=DocumentMarkup.pages(text.toString(),true);
        assertTrue(pages.size()>1);
        for(CharSequence page:pages){
            Spanned part=(Spanned)page;
            spans+=part.getSpans(0,part.length(),Object.class).length;
            assertTrue(part.length()<=8192);
        }
        assertTrue(spans>0 && spans<=1024);
    }

    @Test public void fencedBlocksStayLiteralAcrossPages() {
        StringBuilder text=new StringBuilder("```txt\n");
        for(int i=0;i<600;i++)text.append("# keep **").append(i).append("**\n");
        text.append("```\n# After");
        StringBuilder joined=new StringBuilder();
        for(CharSequence page:DocumentMarkup.pages(text.toString(),true))joined.append(page);
        assertTrue(joined.toString().contains("# keep **501**"));
        assertTrue(joined.toString().endsWith("After"));
    }
}
