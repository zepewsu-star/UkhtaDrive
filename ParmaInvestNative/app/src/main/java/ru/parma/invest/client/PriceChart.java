package ru.parma.invest.client;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.Locale;

final class PriceChart extends View {
    private final Paint ink=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final JSONArray history,future;
    private final JSONObject order;
    private final String end;
    private final float scale;
    private final int violet=0xffc2b5ff, muted=0xffa4b7cf;
    PriceChart(Context ctx,JSONObject r){
        super(ctx);scale=getResources().getDisplayMetrics().density;
        history=r.optJSONArray("past");future=r.optJSONArray("future");order=r.optJSONObject("job");end=r.optString("until");
        setContentDescription("История цены "+r.optString("code")+(pending()?". Исследование в работе до "+order.optString("by"):""));
    }
    private boolean pending(){return order!=null&&!order.has("finished");}
    private String date(String d){return d.length()==10?d.substring(8)+"."+d.substring(5,7)+"."+d.substring(2,4):d;}
    private void label(Canvas c,String s,float x,float y,int color,Paint.Align a,float px){
        ink.setTextSize(px);ink.setTextAlign(a);ink.setColor(color);c.drawText(s,x,y,ink);
    }
    private float y(double p,double lo,double hi,float h){return 20+(float)((hi-p)/(hi-lo))*(h-62);}
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);c.save();c.scale(scale,scale);
        float w=getWidth()/scale,h=getHeight()/scale;
        int n=Math.min(36,history.length()),m=future.length();
        boolean wait=pending();
        float split=wait?w*.51f:m>0?w*Math.max(.28f,(float)n/(m+n)):w;
        double low=Double.MAX_VALUE,high=0;
        for(int i=0;i<n+m;i++){
            JSONArray p=i<n?history.optJSONArray(history.length()-n+i):future.optJSONArray(i-n);
            low=Math.min(low,p.optDouble(5));high=Math.max(high,p.optDouble(4));
        }
        if(high<=low)high=low+0.001;
        if(wait||m>0){
            ink.setColor(0xff211f38);c.drawRect(split,0,w,h-26,ink);
            ink.setColor(0xff8375bb);ink.setStrokeWidth(1);
            for(float b=0;b<h-26;b+=8)c.drawLine(split,b,split,b+4,ink);
        }
        for(int i=0;i<4;i++){
            float v=20+(h-62)*i/3;
            ink.setColor(0xff2a3545);ink.setStrokeWidth(.6f);c.drawLine(0,v,wait?split:w,v,ink);
        }
        float prevX=0,prevY=0;
        for(int i=0;i<n+m;i++){
            boolean next=i>=n;
            JSONArray p=next?future.optJSONArray(i-n):history.optJSONArray(history.length()-n+i);
            float dx=next?(w-split)/m:split/n,x=next?split+(i-n+.5f)*dx:(i+.5f)*dx;
            float a=y(p.optDouble(3),low,high,h),b=y(p.optDouble(1),low,high,h);
            ink.setColor(next?violet:b<=a?0xff61d8bc:0xfff1868c);ink.setStrokeWidth(1);
            if(dx>2){
                c.drawLine(x,y(p.optDouble(4),low,high,h),x,y(p.optDouble(5),low,high,h),ink);
                ink.setStrokeWidth(dx*.65f);c.drawLine(x,a,x,a==b?b+1:b,ink);
            }else if(i>0){ink.setStrokeWidth(1.3f);c.drawLine(prevX,prevY,x,b,ink);}
            prevX=x;prevY=b;
        }
        label(c,date(history.optJSONArray(history.length()-n).optString(0)),1,h-8,muted,Paint.Align.LEFT,11);
        label(c,date(wait||m>0?end:history.optJSONArray(history.length()-1).optString(0)),w-1,h-8,wait||m>0?violet:muted,Paint.Align.RIGHT,11);
        if(wait){
            float mid=(split+w)/2;float fs=Math.min(13,(w-split)/10.8f);
            label(c,"Исследование",mid,h/2-34,violet,Paint.Align.CENTER,fs);
            label(c,order.optBoolean("late")?"задерживается":"в работе до",mid,h/2-14,violet,Paint.Align.CENTER,fs);
            if(!order.optBoolean("late"))label(c,order.optString("by")+" МСК",mid,h/2+10,0xffffffff,Paint.Align.CENTER,fs*.94f);
        }
        c.restore();
    }
}
