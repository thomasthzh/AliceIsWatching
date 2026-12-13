package studio.prism.deck;

import android.content.*;
import android.content.ClipboardManager;
import android.graphics.Typeface;
import android.graphics.Color;
import android.text.*;
import android.text.style.*;
import android.text.method.LinkMovementMethod;
import android.view.*;
import android.widget.*;
import java.util.*;
import java.util.regex.*;
import static studio.prism.deck.Main.*;

// A deliberately small native renderer: no HTML, JavaScript, web images or background link requests.
final class Rich {
    final Main a;final int size,accent,ink,plate;final boolean light;
    final boolean wrap;
    final String search;
    static final Pattern INLINE=Pattern.compile("\\*\\*[^\n]+?\\*\\*|`[^`\n]+`|\\[[^\\]\n]{1,180}\\]\\(https://[^\\s)]+\\)");
    static final Pattern HEAD=Pattern.compile("^#{1,5}\\s+(.+)$");
    static final Pattern ROW=Pattern.compile("^\\|?\\s*:?-{2,}[-:\\s|]*$");
    static final Pattern WORDS=Pattern.compile("\"[^\\n\"]*\"|//[^\\n]*|\\b(?:class|const|let|fun|val|var|function|static|int|public|private|final|void|for|if|else|return|true|false|null|async|await|def|import|new|[0-9]+)\\b");
    Rich(Main a,int size,int c,boolean wrap,String query){this.a=a;this.size=size;this.accent=c;this.wrap=wrap;search=query;light=a.reader!=null&&a.reader.ui instanceof Studio.Harness;ink=a.reader==null?INK:a.reader.ui.ink;plate=a.reader==null?CARD:a.reader.ui.panel;}
    void copy(String s){
        ClipboardManager cm=(ClipboardManager)a.getSystemService(Context.CLIPBOARD_SERVICE);
        cm.setPrimaryClip(ClipData.newPlainText("AliceIsWatching",s));a.toast("已复制");
    }
    void mark(SpannableStringBuilder b){
        if(search.isEmpty())return;
        Matcher m=Pattern.compile(Pattern.quote(search),Pattern.CASE_INSENSITIVE|Pattern.UNICODE_CASE).matcher(b);
        int count=0;while(m.find()&&count++<200){b.setSpan(new BackgroundColorSpan(0xff79462c),m.start(),m.end(),33);b.setSpan(new ForegroundColorSpan(Color.WHITE),m.start(),m.end(),33);}
    }
    static void span(SpannableStringBuilder b,Object s,int p){if(p<b.length())b.setSpan(s,p,b.length(),33);}
    SpannableStringBuilder inline(String s){
        SpannableStringBuilder b=new SpannableStringBuilder();
        int end=0;Matcher m=INLINE.matcher(s);
        while(m.find()){
            b.append(s,end,m.start());String token=m.group();int p=b.length();end=m.end();
            if(token.startsWith("`")){
                b.append(token.substring(1,token.length()-1));span(b,new TypefaceSpan("monospace"),p);
                span(b,new ForegroundColorSpan(accent),p);span(b,new BackgroundColorSpan(light?0xffe9effa:0xff303237),p);
            }else if(token.startsWith("**")){
                b.append(token.substring(2,token.length()-2));span(b,new StyleSpan(Typeface.BOLD),p);
            }else{
                int k=token.indexOf("](");String url=token.substring(k+2,token.length()-1);
                b.append(token.substring(1,k));span(b,new ClickableSpan(){
                    public void onClick(View v){a.goApp(null,url);}
                    public void updateDrawState(TextPaint paint){paint.setColor(accent);paint.setUnderlineText(true);}
                },p);
            }
        }
        b.append(s.substring(end));mark(b);return b;
    }
    TextView label(String s,int sp,int color,boolean bold){
        TextView v=a.text("",sp,color,bold);
        v.setLineSpacing(a.dp(5),1.06f);v.setTextIsSelectable(true);
        SpannableStringBuilder b=inline(s);v.setText(b);
        if(b.getSpans(0,b.length(),ClickableSpan.class).length>0)v.setMovementMethod(LinkMovementMethod.getInstance());
        return v;
    }
    void build(LinearLayout parent,String s){
        String[] lines=s.replace("\r","").split("\n",-1);
        StringBuilder prose=new StringBuilder();int blocks=0;
        for(int i=0;i<lines.length;){
            if(blocks>=70){flush(parent,prose);parent.addView(label(TextUtils.join("\n",Arrays.copyOfRange(lines,i,lines.length)),size,ink,false));break;}
            String raw=lines[i],line=raw.trim();
            if(line.startsWith("```")||line.startsWith("~~~")){
                flush(parent,prose);String language=line.substring(3).trim();StringBuilder code=new StringBuilder();
                for(i++;i<lines.length&&!lines[i].trim().startsWith(line.substring(0,3));i++){if(code.length()>0)code.append('\n');code.append(lines[i]);}
                code(parent,language,code.toString());i++;blocks++;continue;
            }
            if(i+1<lines.length&&line.contains("|")&&lines[i+1].contains("|")&&ROW.matcher(lines[i+1].trim()).matches()){
                flush(parent,prose);ArrayList<String[]> rows=new ArrayList<>();
                for(int k=i;i<lines.length&&lines[i].contains("|")&&rows.size()<50;i++){
                    if(i!=k+1)rows.add(lines[i].trim().replaceAll("^\\||\\|$","").split("\\|",-1));
                }
                table(parent,rows);blocks++;continue;
            }
            i++;
            Matcher h=HEAD.matcher(line);
            if(h.matches()){
                flush(parent,prose);
                if(parent.getChildCount()>0)a.gap(parent,5);
                parent.addView(label(h.group(1),size+(line.startsWith("###")?1:3),ink,true));a.gap(parent,9);blocks++;continue;
            }
            if(line.isEmpty()||line.equals("---")){if(prose.length()>0){flush(parent,prose);blocks++;}continue;}
            if(line.startsWith("> ")){
                flush(parent,prose);TextView t=label(line.substring(2),size-1,light?0xff53617c:0xffc1c6d1,false);
                a.pad(t,12,10);t.setBackground(a.shape(plate,9));parent.addView(t,W,H);a.gap(parent,10);blocks++;continue;
            }
            if(prose.length()>0)prose.append('\n');
            String txt=raw.replaceFirst("^\\s*[-*+] \\[[xX]]\\s*","✓  ").replaceFirst("^\\s*[-*+] \\[ ]\\s*","○  ").replaceFirst("^\\s*[-*+]\\s+","•  ");
            prose.append(txt);
        }
        flush(parent,prose);
    }
    void flush(LinearLayout p,StringBuilder b){if(b.length()==0)return;
        p.addView(label(b.toString(),size,ink,false),W,H);a.gap(p,11);b.setLength(0);}
    void table(LinearLayout parent,List<String[]> rows){
        HorizontalScrollView sc=new HorizontalScrollView(a);sc.setFillViewport(true);
        TableLayout grid=new TableLayout(a);grid.setStretchAllColumns(true);grid.setBackground(a.shape(plate,10));
        for(int i=0;i<rows.size();i++){
            TableRow r=new TableRow(a);
            String[] cols=rows.get(i);
            if(cols.length>12){parent.addView(label(TextUtils.join(" | ",cols),size-1,ink,false));continue;}
            for(String v:cols){
                TextView t=a.pad(label(v.trim(),size-2,i==0?accent:ink,i==0),11,8);t.setMaxWidth(a.dp(200));r.addView(t);
            }
            grid.addView(r);
        }
        sc.addView(grid,H,H);parent.addView(sc,W,H);a.gap(parent,12);
    }
    void code(LinearLayout parent,String language,String source){
        LinearLayout box=a.col();box.setBackground(a.shape(light?0xff182033:0xff101012,13));
        LinearLayout head=a.pad(a.row(),13,0);
        TextView lang=a.trim(a.text(language.isEmpty()?"CODE":language.toUpperCase(Locale.ROOT),11,SUB,true),1);
        lang.setLetterSpacing(.07f);a.stretch(head,lang);
        TextView copy=a.pad(a.text("复制",13,light?0xffb0d2ff:accent,true),5,11);copy.setOnClickListener(v->copy(source));
        head.addView(copy);box.addView(head);a.line(box);
        TextView code=a.pad(a.text("",Math.max(13,size-3),0xffd5d9e3,false),13,12);
        code.setTypeface(Typeface.MONOSPACE);code.setBreakStrategy(Layout.BREAK_STRATEGY_SIMPLE);code.setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE);code.setTextIsSelectable(true);code.setLineSpacing(a.dp(5),1);
        SpannableStringBuilder b=new SpannableStringBuilder(source);boolean isDiff="diff".equalsIgnoreCase(language)||source.startsWith("diff --git");
        if(isDiff){
            Matcher m=Pattern.compile("(?m)^[-+@].*$").matcher(source);
            while(m.find())b.setSpan(new ForegroundColorSpan(m.group().startsWith("+")?LIME:m.group().startsWith("-")?0xffff919b:VIOLET),m.start(),m.end(),33);
        }else{
            Matcher m=WORDS.matcher(source);int n=0;
            while(m.find()&&n++<800){
                String w=m.group();int c=w.startsWith("\"")?LIME:w.startsWith("//")?SUB:Character.isDigit(w.charAt(0))?SALMON:VIOLET;
                b.setSpan(new ForegroundColorSpan(c),m.start(),m.end(),33);
            }
        }
        mark(b);code.setText(b);
        if(wrap)box.addView(code,W,H);
        else{HorizontalScrollView scroll=new HorizontalScrollView(a);scroll.setFillViewport(true);scroll.addView(code,H,H);box.addView(scroll,W,H);}
        parent.addView(box,W,H);a.gap(parent,13);
    }
}
