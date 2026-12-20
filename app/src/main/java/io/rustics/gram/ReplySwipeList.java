package io.rustics.gram;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.ListView;

/** Recognizes a leftward swipe before it can activate the touched message or button. */
final class ReplySwipeList extends ListView {
    interface ReplyAction {
        boolean available(long id);
        void reply(long id);
    }

    private final Ui ui;
    private final ReplyAction action;
    private final Paint circle=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Drawable arrow;
    private final int slop, threshold, maxShift;
    private View target;
    private long message;
    private float startX, startY, shift;
    private boolean dragging, armed;

    ReplySwipeList(Ui ui,ReplyAction action){
        super(ui.ctx);
        this.ui=ui;
        this.action=action;
        slop=ViewConfiguration.get(ui.ctx).getScaledTouchSlop();
        threshold=ui.dp(58);
        maxShift=ui.dp(80);
        setCacheColorHint(Color.TRANSPARENT);
        setScrollingCacheEnabled(false);
        setClipToPadding(false);
        circle.setColor(ui.accent);
        arrow=ui.ctx.getDrawable(R.drawable.ic_reply).mutate();
        arrow.setTint(Color.WHITE);
    }

    @Override public boolean dispatchTouchEvent(MotionEvent event){
        switch(event.getActionMasked()){
            case MotionEvent.ACTION_DOWN:
                clear();
                startX=event.getX();
                startY=event.getY();
                int position=pointToPosition((int)startX,(int)startY);
                long id=getItemIdAtPosition(position);
                if(id>0 && action.available(id)){
                    target=getChildAt(position-getFirstVisiblePosition());
                    message=id;
                }
                break;
            case MotionEvent.ACTION_MOVE:
                if(target==null)break;
                float dx=event.getX()-startX, dy=event.getY()-startY;
                if(!dragging && Math.max(Math.abs(dx),Math.abs(dy))>slop){
                    if(-dx<=Math.abs(dy)*1.5f || !validTarget()){
                        clear();
                        break;
                    }
                    MotionEvent cancel=MotionEvent.obtain(event);
                    cancel.setAction(MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel);
                    cancel.recycle();
                    dragging=true;
                }
                if(dragging && validTarget()){
                    shift=Math.min(maxShift,Math.max(0,-dx));
                    target.setTranslationX(-shift);
                    if(!armed && shift>=threshold){
                        armed=true;
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    }
                    invalidate();
                }
                break;
            case MotionEvent.ACTION_POINTER_DOWN:
                restoreRow();
                break;
            case MotionEvent.ACTION_UP:
                if(dragging){
                    long selected=message;
                    boolean reply=startX-event.getX()>=threshold && validTarget() && action.available(selected);
                    clear();
                    if(reply)action.reply(selected);
                    return true;
                }
                clear();
                break;
            case MotionEvent.ACTION_CANCEL:
                boolean consume=dragging;
                clear();
                if(consume)return true;
                break;
            default:
                break;
        }
        return dragging || super.dispatchTouchEvent(event);
    }

    private boolean validTarget(){
        return target!=null && target.getParent()==this && getItemIdAtPosition(getPositionForView(target))==message;
    }

    private void restoreRow(){
        if(target!=null)target.setTranslationX(0);
        target=null;
        shift=0;
        invalidate();
    }

    private void clear(){
        restoreRow();
        dragging=false;
        armed=false;
    }

    @Override protected void onDetachedFromWindow(){
        clear();
        super.onDetachedFromWindow();
    }

    @Override protected void dispatchDraw(Canvas canvas){
        super.dispatchDraw(canvas);
        if(shift<ui.dp(40) || !validTarget())return;
        int radius=ui.dp(16), size=ui.dp(10);
        int x=getWidth()-ui.dp(20);
        int y=Math.max(radius,Math.min(getHeight()-radius,(target.getTop()+target.getBottom())/2));
        canvas.drawCircle(x,y,radius,circle);
        arrow.setBounds(x-size,y-size,x+size,y+size);
        arrow.draw(canvas);
    }
}
