package app.kinnect.live;
import android.app.*;import android.graphics.*;import android.graphics.drawable.*;import android.view.*;import android.widget.*;import org.json.*;
/** Meaningful visual identities, native previews and concise package descriptions. */
final class StorePackageDesign {
 static String[] identity(String id){
 if(id!=null&&(id.startsWith("studio_video_")||id.startsWith("studio_photo_"))){boolean video=id.startsWith("studio_video_");String days=id.substring(id.lastIndexOf('_')+1);String period=days.equals("7")?"7 ngày":days.equals("30")?"1 tháng":days.equals("180")?"6 tháng":"1 năm";return new String[]{video?"clapperboard":"image",video?"Studio Video Pro":"Studio Ảnh Pro",video?"Dựng video và mẫu nâng cao.":"Chỉnh ảnh nâng cao.",video?"Mẫu dựng video Pro":"Công cụ chỉnh ảnh nâng cao","Lưu và xuất trên tài khoản","Dùng trong "+period};}
 switch(id){
 case "style_neon":return new String[]{"sparkles","Dấu ấn thành thị","Năng lượng trẻ, đường sáng tím và cyan.","Khung sáng Neon","Màu hội thoại Neon","Lưu theo tài khoản"};
 case "style_aurora":return new String[]{"sparkles","Sắc màu kết nối","Dải cực quang mềm, biểu trưng cho sự cởi mở.","Khung cực quang","Hội thoại dịu màu","Lưu theo tài khoản"};
 case "style_galaxy":return new String[]{"star","Vũ trụ của bạn","Chiều sâu bầu trời đêm, dành cho cá tính riêng.","Khung quỹ đạo","Hội thoại ánh sao","Lưu theo tài khoản"};
 case "style_ice":return new String[]{"sparkles","Băng hà","Tinh thể băng xanh, cảm giác lạnh và sạch.","Khung avatar băng giá","Bong bóng chat xanh băng","Lưu theo tài khoản"};
 case "style_ruby":return new String[]{"heart","Hồng ngọc","Sắc ruby sâu, điểm nhấn quyến rũ.","Khung avatar ruby","Bong bóng chat đỏ thẫm","Lưu theo tài khoản"};
 case "style_forest":return new String[]{"sparkles","Rừng thẳm","Xanh lá trầm, gần gũi thiên nhiên.","Khung avatar rừng","Bong bóng chat xanh rêu","Lưu theo tài khoản"};
 case "style_paper":return new String[]{"newspaper","Giấy mỹ thuật","Kem và mực, tối giản như trang giấy.","Khung avatar giấy","Bong bóng chat mực","Lưu theo tài khoản"};
 case "style_ember":return new String[]{"wand_sparkles","Lửa trại","Hổ phách và đỏ than, ấm áp.","Khung avatar lửa","Bong bóng chat than hồng","Lưu theo tài khoản"};
 case "live_chill":return new String[]{"radio","Không gian thư giãn","Sắc biển dịu, tạo cảm giác gần gũi khi trò chuyện.","Khung camera mềm","Viền chủ đề xanh biển","Lưu lựa chọn trang trí"};
 case "live_gaming":return new String[]{"gamepad","Sân khấu trận đấu","Đường nét góc cạnh, tập trung vào khoảnh khắc chơi.","Khung camera Gaming","Viền tím đỏ","Lưu lựa chọn trang trí"};
 case "live_spotlight":return new String[]{"sparkles","Bạn là tâm điểm","Ánh đèn sân khấu và sắc vàng ấm.","Khung sân khấu","Điểm nhấn ánh vàng","Lưu lựa chọn trang trí"};
 case "live_game_30":return new String[]{"gamepad","Chơi và kết nối","Chia sẻ trận đấu, giữ tương tác ngay khi chơi.","Phát màn hình game","Bình luận nổi và trả lời","Chọn game trên máy"};
 case "gift_love":return new String[]{"heart","Gửi điều dịu dàng","Hoa và trái tim thay lời quan tâm.","6 quà Hoa hồng","Hiệu ứng hoa hồng","Âm thanh ấm áp"};
 case "gift_speed":return new String[]{"sparkles","Bứt phá khoảnh khắc","Đường đua, siêu xe và vệt sáng tăng tốc.","1 Siêu xe + 2 Sao pha lê","Hiệu ứng chuyển động","Âm thanh riêng từng quà"};
 case "gift_royal":return new String[]{"crown","Dấu ấn trân trọng","Vương miện và lâu đài cho lời chúc nổi bật.","1 quà Lâu đài","Hiệu ứng ánh vàng","Âm thanh trang trọng"};
 case "member_plus":return new String[]{"crown","Phong cách mỗi ngày","Dấu nhận diện tinh tế cho hồ sơ của bạn.","Huy hiệu Plus","Dấu nhận diện trên avatar","Hiển thị trong phòng Live"};
 case "member_creator":return new String[]{"clapperboard","Dành cho người sáng tạo","Ngôn ngữ hình ảnh lấy cảm hứng từ khung hình và sân khấu.","Huy hiệu Creator","Dấu nhận diện trên avatar","Hiển thị trong phòng Live"};
 case "studio_7":return new String[]{"sparkles","Bắt đầu một ý tưởng","Một tuần để hoàn thành bộ ảnh hoặc video của bạn.","Chỉnh ảnh nâng cao","Chỉnh video và mẫu Pro","Dùng trong 7 ngày"};
 case "studio_30":return new String[]{"sliders_horizontal","Sáng tạo mỗi ngày","Một tháng linh hoạt cho nội dung thường xuyên.","Chỉnh ảnh nâng cao","Chỉnh video và mẫu Pro","Dùng trong 1 tháng"};
 default:return new String[]{"clapperboard","Đồng hành dài lâu","Một năm cho hành trình sáng tạo liền mạch.","Chỉnh ảnh nâng cao","Chỉnh video và mẫu Pro","Dùng trong 1 năm"};}}
 static String icon(String id){return identity(id)[0];}
 static String tierLabel(String tier){return "legendary".equals(tier)?"Huyền thoại":"epic".equals(tier)?"Sử thi":"rare".equals(tier)?"Hiếm":"Thường";}
 static int tierColor(String tier,int fallback){return "legendary".equals(tier)?0xffd97706:"epic".equals(tier)?0xff9333ea:"rare".equals(tier)?0xff0284c7:fallback;}
 static View benefits(Activity a,JSONObject p,CommerceUi ui){String[] copy=identity(p.optString("id"));LinearLayout list=ui.col();list.addView(ui.text(p.optBoolean("available")?"Quyền lợi":"Thiết kế dự kiến",13,ui.muted,true));for(int i=3;i<copy.length;i++){LinearLayout line=ui.row();line.setPadding(0,ui.dp(9),0,ui.dp(9));ImageView mark=new ImageView(a);mark.setImageDrawable(ui.glyph(p.optBoolean("available")?"check":"sparkles",ui.purpleText,18));line.addView(mark,new LinearLayout.LayoutParams(ui.dp(22),ui.dp(22)));TextView text=ui.text(copy[i],14,ui.ink,false);text.setPadding(ui.dp(10),0,0,0);line.addView(text,new LinearLayout.LayoutParams(0,-2,1));list.addView(line);}return list;}
 static void details(Activity a,JSONObject p,Runnable activate){details(a,p,activate,null);}
 static void details(Activity a,JSONObject p,Runnable activate,Runnable adminBuy){CommerceUi ui=new CommerceUi(a);String[] copy=identity(p.optString("id"));LinearLayout content=ui.col();content.setPadding(ui.dp(4),0,ui.dp(4),ui.dp(12));Art art=new Art(a,p);content.addView(art,new LinearLayout.LayoutParams(-1,ui.dp(164)));TextView heading=ui.text(copy[1],WebDesign.TITLE,ui.ink,true);heading.setTag("sheet:heading");ui.add(content,heading,16);ui.add(content,ui.text(copy[2],14,ui.muted,false),6);ui.add(content,benefits(a,p,ui),18);ui.add(content,ui.text(p.optString("kind").equals("studio")?"Các gói cùng công cụ Studio. Chỉ khác thời gian sử dụng.":p.optString("id").equals("live_gaming")?"Đây là gói trang trí. Quyền phát Live Game mua riêng.":p.optString("kind").equals("gifts")?"Quà tiêu hao khi gửi. Xu tặng không tạo thu nhập rút tiền.":p.optString("kind").equals("member")?"Không bao gồm Studio Pro hoặc quyền phát Live Game.":"Hình minh họa để xem trước phong cách.",12,ui.muted,false),12);LinearLayout badges=ui.row();badges.addView(ui.badge(p.optString("period")));String tier=p.optString("tier");if(!tier.isEmpty()){TextView tb=ui.badge(tierLabel(tier));tb.setTextColor(tierColor(tier,ui.purpleText));LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-2,-2);lp.leftMargin=ui.dp(8);badges.addView(tb,lp);}ui.add(content,badges,14);String price=java.text.NumberFormat.getIntegerInstance(new java.util.Locale("vi","VN")).format(p.optLong("priceCoins"))+" "+I18n.t("xu");TextView priceView=KinnectText.tabular(ui.text(price,20,ui.purpleText,true));priceView.setTag("sheet:display");ui.add(content,priceView,10);ui.add(content,ui.text(p.optBoolean("available")?"Có xác nhận trước khi trừ xu. Không tự gia hạn.":"Sắp ra mắt · Chưa thu xu",12,ui.muted,false),8);ScrollView scroll=new ScrollView(a){protected void onMeasure(int w,int h){super.onMeasure(w,View.MeasureSpec.makeMeasureSpec(a.getResources().getDisplayMetrics().heightPixels*65/100,View.MeasureSpec.AT_MOST));}};scroll.addView(content);Sheet sheet=new Sheet(a).setTitle(I18n.t(p.optString("name"))).setView(scroll).setNegativeButton(I18n.t("Đóng"),null);if(activate!=null)sheet.setPositiveButton(I18n.t(p.optString("actionLabel","Mua gói")),(d,w)->activate.run());sheet.show();}
 static final class Art extends View {
  final JSONObject item;final Paint p=new Paint(3);final int first,last;final String id,kind;
  private Bitmap bannerBitmap;
  private Bitmap frameBitmap;
  private Bitmap giftBitmap;

  Art(Activity a,JSONObject item){
    super(a);
    this.item=item;
    id=item.optString("id");
    kind=item.optString("kind");
    JSONArray colors=item.optJSONArray("colors");
    first=color(colors,0,0xff7c3aed);
    last=color(colors,1,0xffc026d3);
    setContentDescription(I18n.t(identity(id)[1])+" · "+I18n.t("Bản xem trước"));
    loadAssets(a);
  }

  private static final android.util.LruCache<String, Bitmap> BITMAP_CACHE = new android.util.LruCache<String, Bitmap>(8 * 1024) {
    @Override
    protected int sizeOf(String key, Bitmap value) {
      return value == null ? 0 : Math.max(1, value.getByteCount() / 1024);
    }
  };

  private static Bitmap cachedDrawable(Activity a, String name, int targetPx) {
    if (a == null || name == null || name.isEmpty()) return null;
    String cacheKey = name + "@" + targetPx;
    Bitmap hit = BITMAP_CACHE.get(cacheKey);
    if (hit != null && !hit.isRecycled()) return hit;
    int resId = a.getResources().getIdentifier(name, "drawable", a.getPackageName());
    if (resId == 0) return null;
    try {
      BitmapFactory.Options o = new BitmapFactory.Options();
      o.inJustDecodeBounds = true;
      o.inScaled = false;
      BitmapFactory.decodeResource(a.getResources(), resId, o);
      if (o.outWidth <= 0 || o.outHeight <= 0) return null;
      o.inSampleSize = MediaImageLoader.calculateInSampleSize(o.outWidth, o.outHeight, targetPx);
      o.inJustDecodeBounds = false;
      o.inScaled = false;
      Bitmap decoded = BitmapFactory.decodeResource(a.getResources(), resId, o);
      if (decoded != null) BITMAP_CACHE.put(cacheKey, decoded);
      return decoded;
    } catch (Throwable ignored) {
      return null;
    }
  }

  private void loadAssets(Activity a){
    int targetPx = Math.min(512, Math.max(256, Math.round(200f * a.getResources().getDisplayMetrics().density)));
    String frameName = "avatar_frame_" + (id.startsWith("style_") ? id.substring(6) : id);
    frameBitmap = cachedDrawable(a, frameName, targetPx);
    String giftName = id.equals("gift_love") ? "gift_rose" : id.equals("gift_speed") ? "gift_sports_car" : id.equals("gift_royal") ? "gift_crown" : null;
    if (giftName != null) {
      giftBitmap = cachedDrawable(a, giftName, targetPx);
    }
    String resName="store_pkg_"+(id.startsWith("studio_video_")?"studio_video_30":id.startsWith("studio_photo_")?"studio_photo_30":id);
    bannerBitmap = cachedDrawable(a, resName, targetPx);
  }
  int color(JSONArray c,int i,int fallback){try{return Color.parseColor(c.getString(i));}catch(Exception e){return fallback;}}
  void box(Canvas c,float x,float y,float w,float h,float r,int color){p.setShader(null);p.setColor(color);p.setStyle(Paint.Style.FILL);c.drawRoundRect(x,y,x+w,y+h,r,r,p);}
  void icon(Canvas c,String name,float x,float y,int size,int color){Drawable d=WebIcons.load(getContext(),name);d.setTint(color);d.setBounds((int)x,(int)y,(int)x+size,(int)y+size);d.draw(c);}
  void line(Canvas c,float x,float y,float xx,float yy,int color,float width){p.setShader(null);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(width);p.setColor(color);c.drawLine(x,y,xx,yy,p);p.setStyle(Paint.Style.FILL);}
  void dot(Canvas c,float x,float y,float r,int color){p.setShader(null);p.setStyle(Paint.Style.FILL);p.setColor(color);c.drawCircle(x,y,r,p);}
  protected void onDraw(Canvas c){
    super.onDraw(c);
    int w = getWidth(), h = getHeight();
    if (w <= 0 || h <= 0) return;
    int save = c.save();
    float corner = Math.round(10f * getResources().getDisplayMetrics().density * WebDesign.UI_SCALE);
    Path clip = new Path();
    clip.addRoundRect(0, 0, w, h, corner, corner, Path.Direction.CW);
    c.clipPath(clip);

    p.setShader(new LinearGradient(0, 0, w, h, new int[]{first, 0xff1a1430, last}, null, Shader.TileMode.CLAMP));
    c.drawRect(0, 0, w, h, p);
    p.setShader(null);

    if (frameBitmap != null && !frameBitmap.isRecycled()) {
      float cx = w / 2f, cy = h / 2f;
      float fSize = Math.min(w, h) * 0.84f;
      p.setColor(first);
      p.setAlpha(50);
      c.drawCircle(cx, cy, fSize * 0.52f, p);
      p.setColor(0xff23183d);
      p.setAlpha(255);
      c.drawCircle(cx, cy, fSize * 0.36f, p);
      p.setColor(0xffffffff);
      p.setTextSize(fSize * 0.30f);
      p.setTypeface(ApprovedTypography.font((Activity) getContext(), Typeface.BOLD));
      p.setTextAlign(Paint.Align.CENTER);
      c.drawText("K", cx, cy + (p.getTextSize() * 0.35f), p);
      float fl = cx - fSize / 2f, ft = cy - fSize / 2f;
      p.setFilterBitmap(true);
      c.drawBitmap(frameBitmap, null, new RectF(fl, ft, fl + fSize, ft + fSize), p);
      c.restoreToCount(save);
      return;
    }

    if (giftBitmap != null && !giftBitmap.isRecycled()) {
      float cx = w / 2f, cy = h / 2f;
      float gSize = Math.min(w, h) * 0.72f;
      p.setColor(first);
      p.setAlpha(45);
      c.drawCircle(cx, cy, gSize * 0.55f, p);
      p.setAlpha(255);
      p.setFilterBitmap(true);
      float gl = cx - gSize / 2f, gt = cy - gSize / 2f;
      c.drawBitmap(giftBitmap, null, new RectF(gl, gt, gl + gSize, gt + gSize), p);
      c.restoreToCount(save);
      return;
    }

    if (bannerBitmap != null && !bannerBitmap.isRecycled()) {
      float bw = bannerBitmap.getWidth(), bh = bannerBitmap.getHeight();
      float scale = Math.min((float) w / bw, (float) h / bh);
      float dw = bw * scale, dh = bh * scale;
      float dl = (w - dw) / 2f, dt = (h - dh) / 2f;
      p.setFilterBitmap(true);
      c.drawBitmap(bannerBitmap, null, new RectF(dl, dt, dl + dw, dt + dh), p);
      c.restoreToCount(save);
      return;
    }

    float scale=Math.min(w/320f,h/180f);
    c.translate((w-320*scale)/2,(h-180*scale)/2);
    c.scale(scale,scale);
   for(int i=0;i<18;i++)dot(c,12+(i*71)%303,8+(i*43)%164,i%3==0?2:1,0x55ffffff);
   if(id.equals("style_neon")){for(int i=0;i<7;i++){line(c,0,150+i*9,320,150+i*9,0x4467e8f9,1);line(c,160,100,i*65-60,180,0x4467e8f9,1);}box(c,87,24,146,124,20,0x8867e8f9);box(c,90,27,140,118,18,0xff17162d);profile(c,160,68,0xff67e8f9);}
   else if(id.equals("style_aurora")){for(int i=0;i<5;i++){Path wave=new Path();wave.moveTo(-20,30+i*18);wave.cubicTo(90,140,175,-40,350,80+i*12);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(12-i);p.setColor(0x3386efac+i*0x03000000);c.drawPath(wave,p);p.setStyle(Paint.Style.FILL);}profile(c,160,73,0xfff9a8d4);}
   else if(id.equals("style_galaxy")){p.setColor(0x99c4b5fd);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1);c.save();c.rotate(-24,160,85);c.drawOval(55,40,265,130,p);c.drawOval(76,18,244,152,p);c.restore();p.setStyle(Paint.Style.FILL);profile(c,160,73,0xffc4b5fd);icon(c,"star",245,32,20,Color.WHITE);}
   else if(id.equals("style_ice")){for(int i=0;i<4;i++){line(c,25+i*70,20,95+i*50,60,0x88e0f2fe,2);dot(c,60+i*55,40+(i%2)*30,3,0xffffffff);}profile(c,160,73,0xffbae6fd);icon(c,"sparkles",238,28,22,Color.WHITE);}
   else if(id.equals("style_ruby")){for(int i=0;i<3;i++){Path gem=new Path();gem.moveTo(160,18+i*8);gem.lineTo(214,52+i*8);gem.lineTo(160,156);gem.lineTo(106,52+i*8);gem.close();p.setColor(0x22ffffff);c.drawPath(gem,p);}profile(c,160,73,0xfffda4af);icon(c,"heart",240,28,20,Color.WHITE);}
   else if(id.equals("style_forest")){for(int i=0;i<12;i++)dot(c,18+(i*67)%304,18+(i*53)%144,7+(i%3)*3,0x334ade80);profile(c,160,73,0xff86efac);}
   else if(id.equals("style_paper")){box(c,18,18,284,144,14,0x66ffffff);for(int i=0;i<5;i++)line(c,40,48+i*20,276,48+i*20,0x559e9a96,1);profile(c,160,73,0xffd6d3d1);}
   else if(id.equals("style_ember")){for(int i=0;i<14;i++)dot(c,18+(i*73)%304,24+(i*47)%136,3+(i%3)*2,i%2==0?0x66f59e0b:0x66ef4444);profile(c,160,73,0xfffbbf24);icon(c,"wand_sparkles",238,28,20,0xfffff7ed);}
   else if(kind.equals("style")){profile(c,160,73,last);}
   else if(kind.equals("live")){boolean game=id.equals("live_game_30")||id.equals("live_gaming"),spot=id.equals("live_spotlight");if(spot){Path light=new Path();light.moveTo(80,-10);light.lineTo(25,180);light.lineTo(245,180);light.close();p.setColor(0x33fde68a);c.drawPath(light,p);}box(c,24,25,272,130,14,0xdd161624);if(game){for(int i=0;i<4;i++)line(c,35+i*44,140,125+i*44,45,0x554f46e5,5);icon(c,"gamepad",130,45,64,0xffddd6fe);}else{icon(c,spot?"mic":"video",134,43,48,Color.WHITE);if(!spot){Path wave=new Path();wave.moveTo(24,100);wave.cubicTo(90,60,210,170,296,94);p.setColor(0x5538bdf8);p.setStrokeWidth(12);p.setStyle(Paint.Style.STROKE);c.drawPath(wave,p);p.setStyle(Paint.Style.FILL);}}box(c,37,101,66,42,7,first);icon(c,"user_round",58,109,24,Color.WHITE);for(int i=0;i<3;i++)box(c,116,108+i*12,110-i*17,5,3,0x77ffffff);dot(c,277,39,4,0xfffb7185);}
   else if(kind.equals("gifts")){String symbol=id.equals("gift_love")?"heart":id.equals("gift_speed")?"sparkles":"crown";if(id.equals("gift_speed")){for(int i=0;i<6;i++)line(c,10+i*20,45+i*16,115+i*21,45+i*16,0x88a5f3fc,2);box(c,111,90,123,32,12,0xffdbeafe);box(c,139,69,66,37,11,0xffe0e7ff);dot(c,139,124,13,0xff172554);dot(c,211,124,13,0xff172554);}else{dot(c,160,84,56,0x22ffffff);icon(c,symbol,122,46,76,Color.WHITE);for(int i=0;i<5;i++)icon(c,id.equals("gift_love")?"heart":"star",35+i*60,128-(i%2)*90,16,0xaaffffff);}}
   else if(kind.equals("member")){boolean creator=id.equals("member_creator");Path shield=new Path();shield.moveTo(160,25);shield.lineTo(208,47);shield.lineTo(199,109);shield.lineTo(160,143);shield.lineTo(121,109);shield.lineTo(112,47);shield.close();p.setColor(0x44ffffff);c.drawPath(shield,p);icon(c,creator?"clapperboard":"crown",137,54,46,Color.WHITE);if(creator){line(c,82,38,65,38,0xfffed7aa,3);line(c,65,38,65,61,0xfffed7aa,3);line(c,238,135,255,135,0xfffed7aa,3);line(c,255,135,255,112,0xfffed7aa,3);}else{icon(c,"sparkles",66,40,25,0xffddd6fe);icon(c,"sparkles",231,111,25,0xffddd6fe);}}
   else{box(c,35,25,98,130,13,0x55ffffff);box(c,45,37,78,86,7,0xff4c1d95);dot(c,85,65,17,0xfff9a8d4);Path hill=new Path();hill.moveTo(45,123);hill.lineTo(79,83);hill.lineTo(100,104);hill.lineTo(123,82);hill.lineTo(123,123);hill.close();p.setColor(0xffa78bfa);c.drawPath(hill,p);box(c,151,45,134,101,12,0xee1e153c);icon(c,"play",200,62,35,Color.WHITE);for(int i=0;i<5;i++)box(c,161+i*22,113,17,17,3,i%2==0?last:first);icon(c,StorePackageDesign.icon(id),247,12,26,Color.WHITE);}
   c.restoreToCount(save);
  }
  void profile(Canvas c,float x,float y,int color){dot(c,x,y,36,0x33ffffff);p.setColor(color);p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(3);c.drawCircle(x,y,37,p);p.setStyle(Paint.Style.FILL);icon(c,"user_round",x-21,y-21,42,Color.WHITE);box(c,x-55,y+49,110,23,10,0xeeffffff);box(c,x-42,y+58,83,4,2,first);}
 }
}
