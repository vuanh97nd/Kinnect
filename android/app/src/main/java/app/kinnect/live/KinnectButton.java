package app.kinnect.live;
import android.content.Context;import android.graphics.Typeface;import android.widget.Button;
final class KinnectButton extends Button {
 KinnectButton(Context c){
  super(c);
  setTypeface(ApprovedTypography.font(c,Typeface.BOLD));
  setTextSize(WebDesign.LABEL);
  // M3 chuẩn chiều cao nút bấm
  int min = UiMetrics.dpRaw(c, 48);
  setMinHeight(min);
  setMinimumHeight(min);
  setMinWidth(min);
  setMinimumWidth(min);
  setGravity(android.view.Gravity.CENTER);
  setAllCaps(false); // Chữ thường theo M3
 }
 @Override public void setTypeface(Typeface face,int style){super.setTypeface(ApprovedTypography.font(getContext(),style));}
 @Override public void setTypeface(Typeface face){setTypeface(face,face==null?Typeface.NORMAL:face.getStyle());}
}
