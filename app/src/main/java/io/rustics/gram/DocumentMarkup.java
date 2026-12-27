package io.rustics.gram;

import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.SpannedString;
import android.text.style.*;
import java.util.ArrayList;
import java.util.List;

/** A deliberately small, inert Markdown subset. No HTML parser, URL spans or image loading. */
final class DocumentMarkup {
    private static final int PAGE_LENGTH=4096, PAGE_LINES=256, MAX_SPANS=1024;
    private boolean fenced;
    private int spans;

    static List<CharSequence> pages(String text,boolean markdown){
        DocumentMarkup renderer=new DocumentMarkup();
        ArrayList<CharSequence> pages=new ArrayList<>();
        int start=0;
        do {
            int end=Math.min(text.length(),start+PAGE_LENGTH);
            if(end<text.length() && Character.isLowSurrogate(text.charAt(end)))end--;
            int lastBreak=start, lines=0;
            for(int i=start;i<end;i++){
                if(text.charAt(i)!='\n')continue;
                lastBreak=i+1;
                if(++lines>=PAGE_LINES){end=lastBreak;break;}
            }
            if(end<text.length() && lastBreak>start)end=lastBreak;
            String part=text.substring(start,end);
            pages.add(markdown?renderer.render(part,start==0 || text.charAt(start-1)=='\n'):part);
            start=end;
        } while(start<text.length());
        return pages;
    }

    private Spanned render(String part,boolean lineStart){
        SpannableStringBuilder out=new SpannableStringBuilder();
        for(int start=0;start<part.length();){
            int end=part.indexOf('\n',start);
            if(end<0)end=part.length();
            String line=part.substring(start,end);
            if(lineStart && line.startsWith("```")){
                fenced=!fenced;
            }else{
                if(fenced)styled(out,line,new TypefaceSpan("monospace"));
                else if(lineStart)block(out,line);
                else out.append(line);
                if(end<part.length())out.append('\n');
            }
            start=end+1;
            lineStart=true;
        }
        return new SpannedString(out);
    }

    private void block(SpannableStringBuilder out,String line){
        int hashes=0;
        while(hashes<6 && hashes<line.length() && line.charAt(hashes)=='#')hashes++;
        if(hashes>0 && line.startsWith(" ",hashes)){
            int start=out.length();
            inline(out,line.substring(hashes+1));
            apply(out,start,new StyleSpan(Typeface.BOLD));
            apply(out,start,new RelativeSizeSpan(hashes==1?1.4f:1.15f));
        }else if(line.startsWith("- ") || line.startsWith("* ") || line.startsWith("+ ")){
            out.append("• ");
            inline(out,line.substring(2));
        }else if(line.startsWith("> ")){
            out.append("│ ");
            int start=out.length();
            inline(out,line.substring(2));
            apply(out,start,new StyleSpan(Typeface.ITALIC));
        }else inline(out,line);
    }

    private void inline(SpannableStringBuilder out,String line){
        for(int i=0;i<line.length();){
            char mark=line.charAt(i);
            if(spans>=MAX_SPANS){out.append(line,i,line.length());return;}
            if(mark!='*' && mark!='`'){out.append(mark);i++;continue;}
            String token=mark=='`'?"`":line.startsWith("**",i)?"**":"*";
            int from=i+token.length(), end=line.indexOf(token,from);
            if(end<=from){out.append(token);i=from;continue;}
            styled(out,line.substring(from,end),mark=='`'?new TypefaceSpan("monospace")
                    :new StyleSpan(token.length()==2?Typeface.BOLD:Typeface.ITALIC));
            i=end+token.length();
        }
    }

    private void styled(SpannableStringBuilder out,String text,Object style){
        int start=out.length();
        out.append(text);
        apply(out,start,style);
    }

    private void apply(SpannableStringBuilder out,int start,Object style){
        if(start<out.length() && spans<MAX_SPANS){
            out.setSpan(style,start,out.length(),Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            spans++;
        }
    }
}
