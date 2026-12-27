package io.rustics.gram;

import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** Original vector art shared by the instructions and the board. One set of drawing objects per view. */
final class RustyArt {
    private static final int SHELL=0xFFFF704C, EDGE=0xFF992E39, EYE=0xFF08273A;
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF rect=new RectF();
    private final Path path=new Path();

    private void oval(Canvas c,int color,float l,float t,float r,float b){
        p.setColor(color);
        rect.set(l,t,r,b);
        c.drawOval(rect,p);
    }

    private void disk(Canvas c,int color,float x,float y,float radius){
        p.setColor(color);
        c.drawCircle(x,y,radius,p);
    }

    private void line(Canvas c,int color,float size,float x,float y,float xx,float yy){
        p.setStrokeWidth(size);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setColor(color);
        c.drawLine(x,y,xx,yy,p);
    }

    private void arc(Canvas c,int color,float size,float l,float t,float r,float b,float start,float sweep){
        p.setColor(color);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(size);
        rect.set(l,t,r,b);
        c.drawArc(rect,start,sweep,false,p);
        p.setStyle(Paint.Style.FILL);
    }

    void token(Canvas c,float x,float y,float radius,boolean reset){
        c.save();
        c.translate(x,y);
        c.scale(radius/20,radius/20);
        disk(c,reset?0x3531F2D5:0x30FFCA55,0,0,26);
        disk(c,reset?0xFF106E77:0xFFB96827,0,2,20);
        disk(c,reset?0xFF83FFE2:0xFFFFDF73,0,-1,20);
        disk(c,reset?0xFF00877D:0xFFFFAA33,0,-1,15);
        arc(c,0xCCFFFCE6,2,-18,-19,18,17,200,76);
        if(reset){
            arc(c,0xFFDCFFF7,3.8f,-9,-10,9,8,2,285);
            path.rewind();
            path.moveTo(11,-5);path.lineTo(1,-6);path.lineTo(6,-15);path.close();
            c.drawPath(path,p);
        }else{
            line(c,0xFFD87A20,5,-7,-7,7,-7);
            line(c,0xFFD87A20,5,0,-7,0,8);
            line(c,0xFFFFF4BC,5,-7,-9,7,-9);
            line(c,0xFFFFF4BC,5,0,-9,0,6);
        }
        c.restore();
    }

    // Local dimensions: 160 x 110. Mirror the legs and claws, but keep both pupils looking up.
    void crab(Canvas c,float x,float y,float width,float stride,float look){
        c.save();
        c.translate(x,y);
        c.scale(width/160,width/160);
        oval(c,0x4200182B,-58,30,58,44);
        for(int side=-1;side<=1;side+=2){
            c.save();
            c.scale(side,1);
            for(int i=0;i<3;i++){
                float legX=52-i*5, legY=8+i*10;
                float tip=legY+10+stride*(i==1?-4:4)*side;
                line(c,EDGE,8,28,legY-6,legX,legY-3);
                line(c,EDGE,8,legX,legY-3,legX+8,tip);
                line(c,SHELL,5,28,legY-8,legX,legY-5);
                line(c,SHELL,5,legX,legY-5,legX+8,tip-2);
            }
            line(c,EDGE,12,29,6,56,-10);
            line(c,SHELL,8,29,4,56,-13);
            c.translate(57,-25+side*stride*3);
            c.rotate(18+stride*side*6);
            path.rewind();
            path.moveTo(-2,19);
            path.cubicTo(-22,18,-28,-8,-16,-23);
            path.lineTo(-1,-6);
            path.lineTo(10,-26);
            path.cubicTo(29,-14,23,17,-2,19);
            path.close();
            p.setColor(EDGE);
            c.drawPath(path,p);
            c.translate(0,-4);
            p.setColor(0xFFFF6544);
            c.drawPath(path,p);
            arc(c,0xFFFFB377,4,-18,-20,17,12,137,45);
            c.restore();
        }
        oval(c,EDGE,-42,-23,42,37);
        oval(c,SHELL,-42,-28,42,32);
        oval(c,0xFFFF9560,-34,-22,34,13);
        oval(c,0xFFFFBA78,-25,10,25,30);
        for(int side=-1;side<=1;side+=2){
            float cx=side*17;
            line(c,0xFFE7493B,12,cx,-9,cx,-30);
            disk(c,EDGE,cx,-29,14);
            disk(c,0xFFFFF9DE,cx,-31,13);
            disk(c,EYE,cx+look*2,-32,7.8f);
            disk(c,0xFFFFFFFF,cx+look*2-2,-35,2.7f);
            oval(c,0xFFFF5048,cx*1.46f-6,-6,cx*1.46f+6,1);
        }
        arc(c,EYE,3.8f,-11,-10,11,8,26,128);
        c.restore();
    }
}
