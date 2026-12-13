package studio.prism.deck;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import java.net.*;
import javax.net.ssl.HttpsURLConnection;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.*;
import javax.crypto.*;
import javax.crypto.spec.GCMParameterSpec;
import org.json.*;

final class Link {
    private final SharedPreferences prefs;
    String base="",token="",localId="";
    volatile String etag="";
    Link(Context app) {
        prefs=app.getSharedPreferences("prism",Context.MODE_PRIVATE);
        try {
            String host=prefs.getString("address","");
            if(!host.isEmpty()){
                Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
                c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(prefs.getString("iv",""),Base64.NO_WRAP)));
                c.updateAAD(host.getBytes(StandardCharsets.UTF_8));
                token=new String(c.doFinal(Base64.decode(prefs.getString("auth",""),Base64.NO_WRAP)),StandardCharsets.UTF_8);
                base=host;localId=prefs.getString("localId",Pocket.hash(token));
            }
        } catch(Exception ex){base=token="";}
    }
    SecretKey key()throws Exception{
        KeyStore k=KeyStore.getInstance("AndroidKeyStore");
        k.load(null);
        if(k.containsAlias("prism_link"))return (SecretKey)k.getKey("prism_link",null);
        KeyGenerator g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder("prism_link",KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
          .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }
    String binding(){return base+"\n"+localId;}
    String nextId(String host,String value,boolean renew)throws IOException{
        if(!renew)return Pocket.hash(value);
        if(!host.equals(base)||base.isEmpty()||localId.isEmpty())throw new IOException("请在原电脑地址重新配对");
        return localId;
    }
    void remember(String host,String value,boolean renew)throws Exception{
        String next=nextId(host,value,renew);
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,key());c.updateAAD(host.getBytes(StandardCharsets.UTF_8));
        String encrypted=Base64.encodeToString(c.doFinal(value.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
        prefs.edit().putString("localId",next).putString("address",host).putString("iv",Base64.encodeToString(c.getIV(),Base64.NO_WRAP)).putString("auth",encrypted).apply();
        etag="";base=host;token=value;localId=next;
    }
    void forget(){prefs.edit().clear().apply();etag=token=base=localId="";}
    static String origin(String input)throws Exception{
        String s=input.trim();if(!s.contains("://"))s="https://"+s;
        URI u=new URI(s);
        if(!"https".equalsIgnoreCase(u.getScheme())||u.getHost()==null||u.getUserInfo()!=null||u.getRawQuery()!=null||u.getRawFragment()!=null||
            (!u.getPath().isEmpty()&&!u.getPath().equals("/")))throw new IOException("请填写网关 HTTPS 地址，不带路径");
        return "https://"+u.getRawAuthority();
    }
    static final class Declined extends IOException{Declined(String msg){super(msg);}}
    JSONObject fetch(String host,String auth,String path,JSONObject body,String tag)throws Exception{
        HttpsURLConnection h=(HttpsURLConnection)new URL(host+"/v1/"+path).openConnection();
        h.setConnectTimeout(6000);h.setReadTimeout(18000);h.setInstanceFollowRedirects(false);h.setUseCaches(false);
        if(!auth.isEmpty())h.setRequestProperty("Authorization","Bearer "+auth);
        if(!tag.isEmpty())h.setRequestProperty("If-None-Match",tag);
        try{
            if(body!=null){
                h.setRequestMethod("POST");h.setDoOutput(true);h.setRequestProperty("Content-Type","application/json");
                byte[] bytes=body.toString().getBytes(StandardCharsets.UTF_8);
                h.setFixedLengthStreamingMode(bytes.length);
                try(OutputStream os=h.getOutputStream()){os.write(bytes);}
            }
            int status=h.getResponseCode();
            if(status==304)return null;
            if(status>=300&&status<400)throw new IOException("地址发生跳转，请检查私网地址");
            ByteArrayOutputStream data=new ByteArrayOutputStream();
            try(InputStream in=status==200?h.getInputStream():h.getErrorStream()){
                if(in==null)throw new IOException("网关返回 "+status);
                byte[] buf=new byte[8192];int n;
                while((n=in.read(buf))!=-1){data.write(buf,0,n);if(data.size()>4*1024*1024)throw new IOException("响应过大，请精简项目列表");}
            }
            JSONObject obj=new JSONObject(data.toString("UTF-8"));
            if(status==409&&path.startsWith("follow?")&&obj.has("error"))throw new Declined(obj.optString("error"));
            if(status!=200)throw new IOException(obj.optString("error","连接未完成"));
            if(path.equals("home")||path.startsWith("home?"))obj.put("_tag",h.getHeaderField("ETag"));
            return obj;
        }finally{h.disconnect();}
    }
}
