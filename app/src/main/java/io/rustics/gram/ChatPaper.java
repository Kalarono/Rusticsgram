package io.rustics.gram;

import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;

/** A single small repeating tile, rendered once per theme. */
final class ChatPaper {
    static Drawable make(Ui ui){
        int side=ui.dp(168);
        Bitmap tile=Bitmap.createBitmap(side,side,Bitmap.Config.ARGB_8888);
        Canvas c=new Canvas(tile);
        c.drawColor(ui.dark?0xff0e1c25:0xffe3efe9);
        c.scale(side/168f,side/168f);
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(ui.dark?0x185aa8b6:0x18639c88);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(1.25f);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setStrokeCap(Paint.Cap.ROUND);
        Path plane=new Path();
        plane.moveTo(-12,-2);plane.lineTo(12,-10);plane.lineTo(6,11);
        plane.lineTo(0,4);plane.lineTo(-4,8);plane.lineTo(-4,1);plane.close();
        plane.moveTo(-4,1);plane.lineTo(8,-7);plane.lineTo(0,4);
        Path star=new Path();
        star.moveTo(0,-8);star.quadTo(1,-1,8,0);star.quadTo(1,1,0,8);
        star.quadTo(-1,1,-8,0);star.quadTo(-1,-1,0,-8);
        for(int i=0;i<4;i++)for(int j=0;j<4;j++){
            c.save();c.translate(20+i*42+(j%2)*5,19+j*42+(i%2)*6);
            c.rotate(16*(i-j));
            switch((i+2*j)%4){
                case 0:c.drawPath(plane,p);break;
                case 1:c.drawPath(star,p);break;
                case 2:c.drawCircle(0,0,9,p);c.drawOval(-14,-3,14,3,p);break;
                default:c.drawCircle(-2,3,2,p);c.drawPoint(6,-6,p);
            }
            c.restore();
        }
        tile.setHasAlpha(false);
        BitmapDrawable d=new BitmapDrawable(ui.ctx.getResources(),tile);
        d.setTileModeXY(Shader.TileMode.REPEAT,Shader.TileMode.REPEAT);
        return d;
    }
}
