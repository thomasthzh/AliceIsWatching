package studio.prism.deck;

import android.content.res.Resources;
import android.graphics.*;
import java.io.*;
import java.util.*;

// Decoded once per process; never fetch branding over the network.
final class Marks {
    static final Map<String,Bitmap> images=new HashMap<>();
    static Bitmap get(Main a,String name){
        if(!images.containsKey(name)){
            Bitmap image=null;
            try {
                if("logo".equals(name)){
                    Resources r=a.getResources();
                    image=BitmapFactory.decodeResource(r,r.getIdentifier("alice","drawable",a.getPackageName()));
                }else{
                    String asset=name.equals("cd")?"codex":name.equals("ag")?"anti":"dsh";
                    try(InputStream input=a.getAssets().open(asset+".png")){image=BitmapFactory.decodeStream(input);}
                }
            }catch(IOException | Resources.NotFoundException ignored){}
            images.put(name,image);
        }
        return images.get(name);
    }
    static String icon(String agent){return agent.equals("Codex")?"cd":agent.equals("DSH Go")?"whale":"ag";}
    static void draw(Main a,Canvas c,String name,float side){
        Bitmap icon=get(a,name);if(icon==null)return;
        Paint p=new Paint(Paint.FILTER_BITMAP_FLAG|Paint.ANTI_ALIAS_FLAG);
        int inset=name.equals("cd")?24:name.equals("whale")?16:0;
        Rect src=new Rect(inset,inset,icon.getWidth()-inset,icon.getHeight()-inset);
        RectF dst=new RectF(0,0,side,side);
        if(name.equals("ag")){
            p.setColor(Color.WHITE);c.drawRoundRect(dst,side*.24f,side*.24f,p);
            dst.inset(side*.035f,side*.035f);
        }
        c.drawBitmap(icon,src,dst,p);
    }
}