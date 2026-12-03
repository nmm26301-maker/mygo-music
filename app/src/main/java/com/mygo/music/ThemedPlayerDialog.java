package com.mygo.music;

import android.app.*;
import android.content.*;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.text.TextUtils;
import android.view.*;
import android.widget.*;
import org.json.*;

/** Presentation-only scenes over one existing service, queue, metadata and lyric timeline. */
final class ThemedPlayerDialog extends Dialog implements PlayerLyricsTarget {
 final Activity activity;final PlayerScreenHost host;final SharedPreferences prefs;final boolean preview;
 final Handler handler=new Handler(Looper.getMainLooper());final FrameLayout root;final SceneBody body;
 final ThemeBackdrop backdrop;final ThemeArtworkView artworkView;final LyricsStageView stage;final LyricsTiming timing;
 final LinearLayout metadata,controls,shortcuts,tabs,browse,jumps;final View duskPanel;final TextView heading,title,artist,album,elapsed,duration,info,transportStatus,duskLyric;
 final ThemeSeekBar progress;final PlayerIconButton collapse,play,previous,next,shuffle,repeat,favorite,queue,lyrics,quality;
 final Button playLine,follow,audio,backTen,forwardTen;final ThemeQueueView queueView;final ScrollView information;
 String theme,tab="lyrics",uri="";private Bitmap artwork;private long generation=Long.MIN_VALUE,seekGeneration;private String seekUri="";private int seekDuration,seekPreview;private boolean seeking,cancelled,focused,closed,quiet,lowPerformance;private String returnTheme;private int sceneVersion;
 AlertDialog settingsDialog,backgroundDialog,timingDialog,queueDialog;ThemeQueueView floatingQueue;ThemeGlass glassPanel;ThemeCenter themeCenter;
 private final Runnable tick=new Runnable(){public void run(){if(closed||!isShowing())return;refresh();PlaybackService.Snapshot s=host.state();handler.postDelayed(this,s.playing||s.loading?(lowPerformance?160:80):350);}};
 private final Runnable changeAppearance=this::appearance;
 private final SharedPreferences.OnSharedPreferenceChangeListener listener=(p,key)->{if(!closed&&key!=null&&(key.startsWith("theme_"+theme+"_")||key.startsWith("lyrics_"))){handler.removeCallbacks(changeAppearance);handler.post(changeAppearance);}};
 ThemedPlayerDialog(Activity activity,PlayerScreenHost host){this(activity,host,false);}
 private ThemedPlayerDialog(Activity activity,PlayerScreenHost host,boolean preview){super(activity,android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);this.activity=activity;this.host=host;this.preview=preview;prefs=activity.getSharedPreferences("library",0);theme=PlayerThemes.valid(PlayerThemes.current(prefs));tab=prefs.getString(PlayerThemes.key(theme,"pane"),"lyrics");
  root=new FrameLayout(activity);root.setPadding(dp(16),dp(4),dp(16),dp(8));backdrop=new ThemeBackdrop(activity,preview);root.setBackground(backdrop);
  LinearLayout header=new LinearLayout(activity);header.setGravity(Gravity.CENTER_VERTICAL);collapse=icon(R.drawable.player_chevron_down,"收起播放页",false);header.addView(collapse,new LinearLayout.LayoutParams(dp(48),dp(48)));collapse.setOnClickListener(v->{if(!restoreTheme())dismiss();});heading=text(13,Color.WHITE);heading.setGravity(Gravity.CENTER);heading.setMaxLines(2);header.addView(heading,new LinearLayout.LayoutParams(0,dp(48),1));gesture(heading,true);PlayerIconButton background=icon(R.drawable.player_sliders_horizontal,"当前主题背景设置",false);header.addView(background,new LinearLayout.LayoutParams(dp(48),dp(48)));background.setOnClickListener(v->backgroundSettings());PlayerIconButton more=icon(R.drawable.player_ellipsis,"更多播放操作",false);header.addView(more,new LinearLayout.LayoutParams(dp(48),dp(48)));more.setOnClickListener(v->more(more));
  body=new SceneBody(activity);duskPanel=new View(activity);duskPanel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);body.addView(duskPanel);artworkView=new ThemeArtworkView(activity);artworkView.setContentDescription("歌曲封面，左右切歌，上下切换主题，点按进入沉浸歌词");gesture(artworkView,false);body.addView(artworkView);
  metadata=new LinearLayout(activity);metadata.setOrientation(1);title=text(22,Color.WHITE);title.setTypeface(Typeface.DEFAULT,Typeface.BOLD);title.setSingleLine(true);artist=text(12,0xffbfd2dc);artist.setSingleLine(true);album=text(10,0xff9eb6c4);album.setSingleLine(true);metadata.addView(title,new LinearLayout.LayoutParams(-1,dp(26)));metadata.addView(artist,new LinearLayout.LayoutParams(-1,dp(17)));metadata.addView(album,new LinearLayout.LayoutParams(-1,dp(14)));body.addView(metadata);
  duskLyric=text(16,Color.WHITE);duskLyric.setGravity(Gravity.CENTER_VERTICAL);
  duskLyric.setMaxLines(2);duskLyric.setEllipsize(TextUtils.TruncateAt.END);
  body.addView(duskLyric);
  controls=new LinearLayout(activity);controls.setOrientation(1);controls.setPadding(dp(12),0,dp(12),0);progress=new ThemeSeekBar(activity);progress.setMax(10000);progress.setPadding(dp(5),0,dp(5),0);progress.setContentDescription("主题播放进度");controls.addView(progress,new LinearLayout.LayoutParams(-1,dp(22)));LinearLayout times=new LinearLayout(activity);elapsed=text(10,0xffc3d7df);duration=text(10,0xffc3d7df);duration.setGravity(Gravity.END);times.addView(elapsed,new LinearLayout.LayoutParams(0,dp(16),1));
  transportStatus=text(10,Color.WHITE);transportStatus.setGravity(Gravity.CENTER);transportStatus.setSingleLine(true);
  times.addView(transportStatus,new LinearLayout.LayoutParams(0,dp(16),2));
  times.addView(duration,new LinearLayout.LayoutParams(0,dp(16),1));controls.addView(times);seek();
  LinearLayout transport=new LinearLayout(activity);transport.setGravity(Gravity.CENTER);shuffle=icon(R.drawable.player_shuffle,"随机播放",false);previous=icon(R.drawable.player_skip_back,"上一首",false);play=icon(R.drawable.player_play,"开始播放",true);next=icon(R.drawable.player_skip_forward,"下一首",false);repeat=icon(R.drawable.player_repeat,"循环播放",false);for(PlayerIconButton button:new PlayerIconButton[]{shuffle,previous,play,next,repeat})transport.addView(button,button==play?new LinearLayout.LayoutParams(dp(60),dp(60)):new LinearLayout.LayoutParams(0,dp(48),1));controls.addView(transport,new LinearLayout.LayoutParams(-1,dp(64)));body.addView(controls);play.setOnClickListener(v->{host.toggle();refresh();});previous.setOnClickListener(v->{host.previous();refresh();});next.setOnClickListener(v->{host.next();refresh();});shuffle.setOnClickListener(v->{PlaybackService.Snapshot s=host.state();host.modes(!s.shuffle,s.repeat);refresh();});repeat.setOnClickListener(v->{PlaybackService.Snapshot s=host.state();host.modes(s.shuffle,!s.repeat);refresh();});
  shortcuts=new LinearLayout(activity);shortcuts.setGravity(Gravity.CENTER);queue=icon(R.drawable.player_list_music,"播放队列",false);favorite=icon(R.drawable.player_heart,"收藏歌曲",false);lyrics=icon(R.drawable.player_mic_vocal,"进入沉浸歌词，长按设置歌词",false);quality=icon(R.drawable.player_sliders_horizontal,"音质与音效",false);for(PlayerIconButton b:new PlayerIconButton[]{queue,favorite,lyrics,quality})shortcuts.addView(b,new LinearLayout.LayoutParams(0,dp(48),1));body.addView(shortcuts);queue.setOnClickListener(v->showQueue());favorite.setOnClickListener(v->{host.like();refresh();});lyrics.setOnClickListener(v->openImmersiveLyrics());lyrics.setOnLongClickListener(v->{lyricSettings();return true;});quality.setOnClickListener(v->host.quality());
  jumps=new LinearLayout(activity);
  backTen=button("−10 秒");backTen.setContentDescription("后退 10 秒");
  forwardTen=button("+10 秒");forwardTen.setContentDescription("快进 10 秒");
  for(Button jump:new Button[]{backTen,forwardTen})jumps.addView(jump,new LinearLayout.LayoutParams(0,dp(48),1));
  backTen.setOnClickListener(v->jumpBy(-10000));forwardTen.setOnClickListener(v->jumpBy(10000));
  body.addView(jumps);
  timing=new LyricsTiming(new LyricsStageView.Clock(){public long position(){return host.state().position;}public boolean playing(){return host.state().playing;}public void seek(long position){PlaybackService.Snapshot s=host.state();if(s.ready&&s.uri.equals(uri)&&s.generation==generation)host.seek((int)Math.min(Integer.MAX_VALUE,Math.max(0,position)));}},prefs);stage=new LyricsStageView(activity,timing);stage.setBackdrop(false);stage.setSoftEdges(true);body.addView(stage);
  tabs=new LinearLayout(activity);for(String target:new String[]{"lyrics","queue","info"}){Button b=button(target.equals("lyrics")?"歌词":target.equals("queue")?"队列":"信息");b.setContentDescription("专业面板："+b.getText());tabs.addView(b,new LinearLayout.LayoutParams(0,dp(48),1));b.setOnClickListener(v->{tab=target;prefs.edit().putString(key("pane"),tab).apply();body.requestLayout();});if(target.equals("queue"))b.setOnLongClickListener(v->{showQueue();return true;});}PlayerIconButton proQuality=icon(R.drawable.player_sliders_horizontal,"专业模式音质",false);tabs.addView(proQuality,new LinearLayout.LayoutParams(dp(48),dp(48)));proQuality.setOnClickListener(v->host.quality());body.addView(tabs);
  queueView=new ThemeQueueView(activity,host,null);body.addView(queueView);information=new ScrollView(activity);info=text(12,0xffd1e1e8);info.setPadding(dp(10),dp(8),dp(10),dp(12));information.addView(info);body.addView(information);
  browse=new LinearLayout(activity);playLine=button("播放这句");follow=button("回到当前");browse.addView(playLine,new LinearLayout.LayoutParams(0,dp(48),1));browse.addView(follow,new LinearLayout.LayoutParams(0,dp(48),1));body.addView(browse);stage.setBrowseListener(this::browseChanged);playLine.setOnClickListener(v->stage.seekBrowse());follow.setOnClickListener(v->stage.follow());
  audio=button("开启真实音频分析");audio.setOnClickListener(v->{if(AudioAnalysis.authorized)themeSettings();else host.requestAnalysis();});body.addView(audio);
  root.addView(body,new FrameLayout.LayoutParams(-1,-1));root.addView(header,new FrameLayout.LayoutParams(-1,dp(48),Gravity.TOP));setContentView(root);setOnShowListener(d->{getWindow().setLayout(-1,-1);immersive();prefs.registerOnSharedPreferenceChangeListener(listener);appearance();refresh();handler.post(tick);});appearance();
 }
 int dp(float v){return(int)(v*getContext().getResources().getDisplayMetrics().density+.5f);}String key(String k){return PlayerThemes.key(theme,k);}private TextView text(int size,int color){TextView t=new TextView(getContext());t.setTextSize(size);t.setTextColor(color);t.setGravity(Gravity.CENTER_VERTICAL);t.setEllipsize(TextUtils.TruncateAt.END);return t;}private PlayerIconButton icon(int res,String label,boolean prominent){return new PlayerIconButton(getContext(),res,label,prominent);}private Button button(String name){Button b=new Button(getContext());b.setText(name);b.setTextSize(11);b.setTextColor(Color.WHITE);b.setAllCaps(false);b.setMinWidth(0);b.setMinimumWidth(0);b.setPadding(dp(6),0,dp(6),0);LyricsPlayerBody.surface(b,0xcc29434f,dp(20));return b;}private static void value(TextView t,String s){if(!s.contentEquals(t.getText()))t.setText(s);}static String time(long ms){ms=Math.max(0,ms);return String.format(java.util.Locale.CHINA,"%02d:%02d",ms/60000,ms/1000%60);}
 @Override public String trackUri(){return uri;}@Override public void setTimeline(LyricsTimeline t){stage.setTimeline(t);if(t.lines.isEmpty())stage.setMessage("暂无歌词，可打开完整歌词页导入");if(isShowing())refresh();}@Override public void setLyricMessage(String m){stage.setMessage(m);}
 String theme(){return theme;}
 void openImmersiveLyrics(){if(theme.equals("immersive"))return;returnTheme=theme;setTheme("immersive",false);}
 private boolean restoreTheme(){if(returnTheme==null)return false;String previous=returnTheme;returnTheme=null;setTheme(previous,false);return true;}
 @Override public void onBackPressed(){if(!restoreTheme())super.onBackPressed();}
 String precisionText(){LyricsTimeline t=stage.timeline();if(t.lines.isEmpty())return "暂无歌词时间信息";if(t.estimatedWordTiming)return "行时间 · 逐字为估算";if(t.wordTimed)return "音源逐字时间";return t.timed?"音源逐行时间":"纯文本 · 未提供时间";}

 void setTheme(String id,boolean remember){
  sceneVersion++;if(seeking)cancelled=true;if(remember)returnTheme=null;
  theme=PlayerThemes.valid(id);
  if(remember)prefs.edit().putString("player_theme",theme).apply();
  tab=prefs.getString(key("pane"),"lyrics");stage.cancelInteraction();stage.follow();
  finishTransitions();appearance();refresh();
  if(focused&&!quiet&&!lowPerformance&&!preview){body.setAlpha(.88f);body.animate().alpha(1).setDuration(180).start();}
 }
 private void finishTransitions(){
  body.animate().cancel();body.setAlpha(1);
  artworkView.animate().cancel();artworkView.setAlpha(1);artworkView.setScaleX(1);artworkView.setScaleY(1);
 }
 void appearance(){
  if(closed)return;
  LyricsAppearance a=LyricsAppearance.read(prefs);
  a.font=LyricsAppearance.clamp(prefs.getInt(key("lyrics_font"),a.font),0,2);
  a.romanization=prefs.getBoolean(key("lyrics_romanization"),a.romanization);
  a.style=LyricsAppearance.clamp(prefs.getInt(key("lyrics_style"),prefs.getInt("lyrics_style",theme.equals("immersive")?6:4)),0,LyricsAppearance.STYLES.length-1);
  a.size=LyricsAppearance.clamp(prefs.getInt(key("lyrics_size"),a.size),80,135);
  a.spacing=LyricsAppearance.clamp(prefs.getInt(key("lyrics_spacing"),75),75,150);
  a.color=LyricsAppearance.clamp(prefs.getInt(key("lyrics_color"),1),0,LyricsAppearance.COLORS.length-1);
  a.centered=prefs.getBoolean(key("lyrics_centered"),true);a.translation=prefs.getBoolean(key("lyrics_translation"),true);
  a.reduceMotion=prefs.getBoolean(key("reduce_motion"),a.reduceMotion);
  try{a.systemReduceMotion=android.provider.Settings.Global.getFloat(getContext().getContentResolver(),android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,1)==0;}catch(Exception ignored){}
  quiet=a.quiet();lowPerformance=prefs.getBoolean(key("low_performance"),false);
  stage.setFrameInterval(lowPerformance?66:0);progress.rendering(quiet,lowPerformance);artworkView.frameInterval(lowPerformance?66:0);
  if(quiet||lowPerformance)finishTransitions();
  stage.setAppearance(a);stage.setRenderActive(focused&&!preview);
  backdrop.scene(theme);backdrop.artwork(artwork,false);applyPalette();
  if(glassPanel!=null){glassPanel.release();glassPanel=null;}
  if(theme.equals("glass")){
   GradientDrawable glass=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0x88426978,0x55405b6c});
   glass.setCornerRadius(dp(24));glass.setStroke(dp(1),0x66c4e5ef);controls.setBackground(glass);
  }else controls.setBackgroundColor(Color.TRANSPARENT);
  body.requestLayout();
 }
 private void applyPalette(){
  boolean light=theme.equals("minimal")&&prefs.getBoolean(key("light"),false)&&prefs.getInt(key("background_mode"),0)!=1;
  int accent=backdrop.accent();
  if(theme.equals("dusk")){
   GradientDrawable panel=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{0xaa23263c,0xdd151729});
   panel.setCornerRadius(dp(24));panel.setStroke(dp(1),0x4d9092b9);duskPanel.setBackground(panel);
  }for(TextView t:new TextView[]{heading,title,artist,album,elapsed,duration,transportStatus})t.setTextColor(light?0xff324751:Color.WHITE);for(PlayerIconButton b:new PlayerIconButton[]{play,previous,next,shuffle,repeat,favorite,queue,lyrics,quality}){b.motion=!quiet&&!lowPerformance;b.themePalette(light,accent);}if(root.getChildCount()>1){ViewGroup header=(ViewGroup)root.getChildAt(1);for(int i=0;i<header.getChildCount();i++)if(header.getChildAt(i) instanceof PlayerIconButton)((PlayerIconButton)header.getChildAt(i)).themePalette(light,accent);}progress.style=prefs.getInt(key("progress"),0);progress.color=accent;progress.setProgressTintList(ColorStateList.valueOf(accent));progress.setThumbTintList(ColorStateList.valueOf(light?0xff365865:Color.WHITE));progress.setProgressBackgroundTintList(ColorStateList.valueOf(0x558ba9b6));progress.setSecondaryProgressTintList(ColorStateList.valueOf(0x889ec3ce));artworkView.theme(theme,accent,light,prefs.getInt(key("spectrum_style"),0),prefs.getInt(key("sensitivity"),100)/100f);
 }
 private String artists(JSONObject track){if(track==null)return "未知歌手";JSONArray a=track.optJSONArray("artists");StringBuilder s=new StringBuilder();if(a!=null)for(int i=0;i<Math.min(3,a.length());i++){String name=a.optJSONObject(i)==null?a.optString(i):a.optJSONObject(i).optString("name");if(s.length()>0)s.append(" / ");s.append(name);}return s.length()>0?s.toString():track.optString("artist","未知歌手");}
 void refresh(){if(closed)return;PlaybackService.Snapshot s=host.state();boolean changed=!s.uri.equals(uri);if(s.generation!=generation){stage.cancelInteraction();stage.follow();generation=s.generation;if(seeking)cancelled=true;}if(changed){if(timingDialog!=null)timingDialog.dismiss();uri=s.uri;timing.select(uri);stage.setTimeline(LyricsTimeline.empty());stage.setMessage("正在获取歌词");if(!preview&&!uri.isEmpty())host.loadThemeLyrics(uri,this);else if(uri.isEmpty())stage.setMessage("选择一首歌曲开始播放");}String name=s.track==null?s.title:s.track.optString("name",s.title),author=artists(s.track);boolean lyricPane=theme.equals("immersive")||theme.equals("vinyl")||theme.equals("professional")&&tab.equals("lyrics");value(heading,PlayerThemes.NAMES[PlayerThemes.index(theme)]+"  ·  "+(name.isEmpty()?"尚未选择歌曲":name)+(lyricPane?"\n"+precisionText():""));collapse.describe(returnTheme==null?"收起播放页":"返回"+PlayerThemes.NAMES[PlayerThemes.index(returnTheme)]+"主题");value(title,name.isEmpty()?"选择一首歌曲":name);value(artist,author);JSONObject al=s.track==null?null:s.track.optJSONObject("album");value(album,al==null?"专辑信息未提供":al.optString("name","专辑信息未提供"));if(theme.equals("professional")&&metadata.getHeight()<dp(57))value(artist,author+" · "+album.getText());Bitmap current=host.artwork(uri);
  if(current!=artwork){
   artwork=current;artworkView.art(current);stage.setArtwork(current);backdrop.artwork(current,false);applyPalette();
   artworkView.animate().cancel();artworkView.setScaleX(1);artworkView.setScaleY(1);
   artworkView.setAlpha(current!=null&&focused&&!quiet&&!lowPerformance&&!preview?.86f:1);
   if(artworkView.getAlpha()<1)artworkView.animate().alpha(1).setDuration(180).start();
  }
  boolean animateAudio=focused&&!preview&&s.playing&&!s.buffering;
  backdrop.state(s.position,animateAudio,quiet);
  artworkView.state(name,author,s.position,s.duration,s.playing&&!s.buffering,focused&&!preview,quiet);
  play.icon(s.pauseAction()?R.drawable.player_pause:R.drawable.player_play);
  play.describe(s.pauseAction()?"暂停播放":s.loading?"继续播放":"开始播放");
  boolean previewing=seeking&&!cancelled;
  updateTransportStatus(s);
  backTen.setEnabled(canJump(s));forwardTen.setEnabled(canJump(s));shuffle.setChecked(s.shuffle);shuffle.describe(s.shuffle?"随机播放：开":"随机播放：关");repeat.setChecked(s.repeat);repeat.describe(s.repeat?"单曲循环":"列表循环");repeat.icon(s.repeat?R.drawable.player_repeat_1:R.drawable.player_repeat);favorite.setChecked(host.liked(uri));favorite.setEnabled(host.canLike(uri)&&!host.likePending(uri)&&!uri.isEmpty());progress.setEnabled(canJump(s));progress.active=focused&&s.playing;if(!previewing){progress.setProgress(s.duration>0?(int)(s.seekPosition()*10000L/s.duration):0);value(elapsed,time(s.seekPosition()));value(duration,s.live?"直播":s.duration>0?time(s.duration):"时长未知");}progress.setSecondaryProgress(s.buffered*100);if(progress.style==2)progress.invalidate();value(info,"歌曲  "+name+"\n歌手  "+author+"\n专辑  "+album.getText()+"\n来源  "+host.source(s)+"\n音质  "+s.qualityInfo+"\n歌词精度  "+precisionText()+"\n速度  "+s.speed+"×\n音量  "+s.volume+"%");if(queueView.getVisibility()==View.VISIBLE)queueView.refresh(false);if(floatingQueue!=null&&queueDialog!=null&&queueDialog.isShowing())floatingQueue.refresh(false);audio.setText(AudioAnalysis.authorized?"真实音频分析设置":"开启真实音频分析");if(!preview)AudioAnalysis.demand(focused&&(PlayerThemes.audio(theme)||progress.style==2),s.playing&&!s.buffering&&s.volume>0,s.remote);if(!lowPerformance||!s.playing)stage.invalidate();}
 void sessionChanged(){if(closed||!isShowing())return;PlaybackService.Snapshot s=host.state();if(timingDialog!=null&&!s.uri.equals(uri))timingDialog.dismiss();if(focused)refresh();else if(s.generation!=generation||!s.uri.equals(uri)){stage.cancelInteraction();stage.follow();}}
 private void browseChanged(){if(browse==null)return;long ms=stage.browseStart();browse.setVisibility(ms>=0&&stage.getVisibility()==View.VISIBLE?View.VISIBLE:View.GONE);if(ms>=0)playLine.setText(time(ms)+"  播放这句");}
 private void immersive(){getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION);}
 private boolean canJump(PlaybackService.Snapshot state){return state.seekable();}
 private void jumpBy(int difference){
  PlaybackService.Snapshot state=host.state();
  if(canJump(state)){
   int target=(int)Math.max(0,Math.min(state.duration-1L,state.seekPosition()+(long)difference));
   host.seek(target);
   refresh();
  }
 }
 private void updateTransportStatus(PlaybackService.Snapshot state){
  boolean previewing=seeking&&!cancelled;
  LyricsTimeline timeline=stage.timeline();
  if(theme.equals("dusk")){
   value(duskLyric,timing.lineAt(timeline,previewing?seekPreview:state.position));
   if(previewing&&duskLyric.isShown()){
    value(transportStatus,"松手跳转");
    return;
   }
  }
  String status=state.error.isEmpty()?state.transportStatus():"播放失败";
  if(status.isEmpty()&&state.qualitySwitching)status="切换音质";
  value(transportStatus,previewing?timing.seekLabel(timeline,seekPreview):status);
 }
 private void seek(){progress.setOnTouchListener((v,e)->{if(e.getActionMasked()==MotionEvent.ACTION_DOWN)cancelled=false;else if(e.getActionMasked()==MotionEvent.ACTION_CANCEL)cancelled=true;return false;});progress.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onStartTrackingTouch(SeekBar b){PlaybackService.Snapshot s=host.state();seeking=true;seekGeneration=s.generation;seekUri=s.uri;seekDuration=s.duration;seekPreview=(int)(seekDuration*(long)b.getProgress()/10000L);}public void onProgressChanged(SeekBar b,int p,boolean user){if(!user)return;if(seeking){if(!cancelled){
     seekPreview=(int)(seekDuration*(long)p/10000L);
     value(elapsed,time(seekPreview));
     updateTransportStatus(host.state());
    }}else{PlaybackService.Snapshot s=host.state();if(canJump(s))host.seek((int)(s.duration*p/10000L));}}public void onStopTrackingTouch(SeekBar b){PlaybackService.Snapshot s=host.state();boolean commit=seeking&&!cancelled&&canJump(s)&&s.generation==seekGeneration&&s.uri.equals(seekUri)&&seekDuration>0;seeking=false;if(commit)host.seek(seekPreview);refresh();}});}
 private void gesture(View view,boolean header){view.setOnClickListener(v->{if(header)showThemes();else openImmersiveLyrics();});view.setOnTouchListener(new View.OnTouchListener(){float x,y;long gen;int version;String track;boolean tracking;public boolean onTouch(View v,MotionEvent e){if(e.getActionMasked()==MotionEvent.ACTION_CANCEL){tracking=false;return true;}if(e.getActionMasked()==MotionEvent.ACTION_DOWN){tracking=true;x=e.getX();y=e.getY();gen=host.state().generation;version=sceneVersion;track=host.state().uri;return true;}if(e.getActionMasked()==MotionEvent.ACTION_UP){if(!tracking)return true;tracking=false;float dx=e.getX()-x,dy=e.getY()-y;if(sceneVersion!=version||host.state().generation!=gen||!track.equals(host.state().uri))return true;if(Math.abs(dy)>dp(60)&&Math.abs(dy)>Math.abs(dx)){int i=PlayerThemes.index(theme);setTheme(PlayerThemes.IDS[(i+(dy<0?1:PlayerThemes.IDS.length-1))%PlayerThemes.IDS.length],true);}else if(Math.abs(dx)>dp(64)){if(dx<0)host.next();else host.previous();refresh();}else if(Math.max(Math.abs(dx),Math.abs(dy))<dp(12))v.performClick();}return true;}});}
 void showThemes(){if(themeCenter!=null&&themeCenter.isShowing())return;themeCenter=new ThemeCenter(activity,this);themeCenter.show();}
 private void more(View anchor){PopupMenu menu=new PopupMenu(getContext(),anchor);String[] items={"播放主题中心","歌词外观与动效","当前主题背景","播放队列","播放速度","播放音量","音效与均衡器","播放音质","定时暂停","完整歌词与导入","歌曲评论","主题独立设置","添加歌曲到队列","停止音频分析","屏幕方向","收藏或取消收藏","播放设备"};for(int i=0;i<items.length;i++)menu.getMenu().add(0,i,i,items[i]);menu.setOnMenuItemClickListener(item->{switch(item.getItemId()){case 0:showThemes();break;case 1:lyricSettings();break;case 2:backgroundSettings();break;case 3:showQueue();break;case 4:speed();break;case 5:volume();break;case 6:host.effects();break;case 7:host.quality();break;case 8:host.sleep();break;case 9:host.lyrics();break;case 10:host.comments();break;case 11:themeSettings();break;case 12:host.queueAdd();break;case 13:getContext().startService(new Intent(getContext(),PlayerAudioCaptureService.class).setAction("stop"));break;case 14:new AlertDialog.Builder(activity).setTitle("屏幕方向").setItems(new String[]{"横屏播放","竖屏播放","随设备旋转"},(d,n)->{int orientation=new int[]{android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR}[n];prefs.edit().putInt("player_orientation",orientation).apply();activity.setRequestedOrientation(orientation);}).show();break;case 15:if(host.canLike(uri))host.like();refresh();break;case 16:if(host.devices())host.showDevices();else Toast.makeText(activity,"当前音源没有远程设备控制",Toast.LENGTH_SHORT).show();break;}return true;});menu.show();}
 @Override public void onWindowFocusChanged(boolean focus){super.onWindowFocusChanged(focus);focused=focus;artworkView.active(focus&&!preview);stage.setRenderActive(focus&&!preview);handler.removeCallbacks(tick);if(focus&&isShowing()){immersive();handler.post(tick);}else{finishTransitions();backdrop.state(host.state().position,false,quiet);if(!preview)AudioAnalysis.demand(false,false,false);}}
 @Override protected void onStop(){handler.removeCallbacks(tick);finishTransitions();artworkView.active(false);stage.setRenderActive(false);if(!preview)AudioAnalysis.demand(false,false,false);super.onStop();}
 @Override public void dismiss(){if(closed)return;closed=true;prefs.unregisterOnSharedPreferenceChangeListener(listener);handler.removeCallbacksAndMessages(null);if(themeCenter!=null)themeCenter.dismiss();if(settingsDialog!=null)settingsDialog.dismiss();if(backgroundDialog!=null)backgroundDialog.dismiss();if(timingDialog!=null)timingDialog.dismiss();if(queueDialog!=null)queueDialog.dismiss();if(!preview)AudioAnalysis.demand(false,false,false);if(glassPanel!=null)glassPanel.release();artworkView.release();stage.release();backdrop.release();super.dismiss();}
 void backgroundChanged(){backdrop.artwork(artwork,true);appearance();}
 private LinearLayout form(){LinearLayout box=new LinearLayout(activity);box.setOrientation(1);box.setPadding(dp(16),dp(8),dp(16),dp(8));return box;}
 private void slider(LinearLayout box,String label,String property,int initial,int min,int max){TextView caption=text(13,Color.WHITE);caption.setText(label+"  "+initial);box.addView(caption,new LinearLayout.LayoutParams(-1,dp(30)));SeekBar bar=new SeekBar(activity);bar.setContentDescription(label);bar.setMax(max-min);bar.setProgress(initial-min);box.addView(bar,new LinearLayout.LayoutParams(-1,dp(48)));final String selectedTheme=theme;bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}public void onProgressChanged(SeekBar b,int v,boolean user){if(user){caption.setText(label+"  "+(v+min));prefs.edit().putInt(PlayerThemes.key(selectedTheme,property),v+min).apply();}}});}
 private void choice(LinearLayout box,String label,String property,String[] labels,int initial){Button b=button(label+"："+labels[Math.max(0,Math.min(labels.length-1,initial))]);box.addView(b,new LinearLayout.LayoutParams(-1,dp(48)));final String selectedTheme=theme;b.setOnClickListener(v->new AlertDialog.Builder(activity).setTitle(label).setSingleChoiceItems(labels,prefs.getInt(PlayerThemes.key(selectedTheme,property),initial),(d,n)->{prefs.edit().putInt(PlayerThemes.key(selectedTheme,property),n).apply();b.setText(label+"："+labels[n]);d.dismiss();if(property.equals("progress")&&n==2&&!AudioAnalysis.authorized)host.requestAnalysis();}).setNegativeButton("取消",null).show());}
 private void check(LinearLayout box,String label,String property,boolean fallback){Switch b=new Switch(activity);b.setText(label);b.setTextColor(Color.WHITE);b.setChecked(prefs.getBoolean(key(property),fallback));box.addView(b,new LinearLayout.LayoutParams(-1,dp(48)));String selectedTheme=theme;b.setOnCheckedChangeListener((v,on)->prefs.edit().putBoolean(PlayerThemes.key(selectedTheme,property),on).apply());}
 private AlertDialog formDialog(String name,LinearLayout content){ScrollView scroll=new ScrollView(activity);scroll.addView(content);AlertDialog dialog=new AlertDialog.Builder(activity).setTitle(name).setView(scroll).setPositiveButton("完成",null).create();dialog.show();return dialog;}
 private void backgroundSettings(){LinearLayout box=form();choice(box,"背景来源","background_mode",new String[]{"跟随歌曲封面","自定义图片","动态渐变"},0);Button photo=button("选择自定义背景图片");box.addView(photo,new LinearLayout.LayoutParams(-1,dp(48)));photo.setOnClickListener(v->host.pickBackground());slider(box,"背景模糊","blur",prefs.getInt(key("blur"),24),0,80);slider(box,"背景亮度","brightness",prefs.getInt(key("brightness"),100),20,150);slider(box,"图片透明度","opacity",prefs.getInt(key("opacity"),100),0,100);slider(box,"暗色遮罩","shade",prefs.getInt(key("shade"),44),0,90);backgroundDialog=formDialog("当前主题背景",box);}
 private void lyricSettings(){LinearLayout box=form();choice(box,"歌词字体","lyrics_font",new String[]{"系统字体","衬线字体","等宽字体"},0);check(box,"显示音译，需音源提供","lyrics_romanization",true);choice(box,"歌词动画","lyrics_style",LyricsAppearance.STYLES,prefs.getInt(key("lyrics_style"),6));choice(box,"歌词颜色","lyrics_color",LyricsAppearance.COLORS,1);slider(box,"歌词大小","lyrics_size",prefs.getInt(key("lyrics_size"),100),80,135);slider(box,"行间距离","lyrics_spacing",prefs.getInt(key("lyrics_spacing"),85),75,150);check(box,"显示翻译","lyrics_translation",true);check(box,"歌词居中","lyrics_centered",true);check(box,"减少动态效果","reduce_motion",false);Button timingButton=button("同步与时间偏移");box.addView(timingButton,new LinearLayout.LayoutParams(-1,dp(48)));timingButton.setOnClickListener(v->{if(settingsDialog!=null)settingsDialog.dismiss();showTiming();});settingsDialog=formDialog("当前主题歌词",box);}
 private void themeSettings(){LinearLayout box=form();choice(box,"进度条","progress",new String[]{"精细线条","柔光进度","实时音频波形"},0);if(PlayerThemes.audio(theme)){choice(box,"频谱样式","spectrum_style",new String[]{"柱形频谱","环形频谱","双声道波形"},0);slider(box,"频谱灵敏度","sensitivity",prefs.getInt(key("sensitivity"),100),25,250);TextView status=text(12,Color.WHITE);status.setText(AudioAnalysis.status);box.addView(status);Button capture=button("授权真实音频分析");box.addView(capture,new LinearLayout.LayoutParams(-1,dp(48)));capture.setOnClickListener(v->host.requestAnalysis());}choice(box,"主题强调色","palette",new String[]{"跟随封面","薄荷绿","暖金色","樱花粉","冰蓝紫"},0);Button tint=button("应用强调色");box.addView(tint,new LinearLayout.LayoutParams(-1,dp(48)));tint.setOnClickListener(v->{int p=prefs.getInt(key("palette"),0);if(p==0)prefs.edit().remove(key("accent")).apply();else prefs.edit().putInt(key("accent"),new int[]{0,0xffa6e7d5,0xffffd391,0xffffb1cf,0xffb6b6ff}[p]).apply();});if(theme.equals("minimal"))check(box,"浅色主题","light",false);check(box,"减少动态效果","reduce_motion",false);check(box,"低性能模式","low_performance",false);Button reset=button("恢复当前主题默认设置");box.addView(reset,new LinearLayout.LayoutParams(-1,dp(48)));reset.setOnClickListener(v->{PlayerThemes.reset(prefs,theme);if(settingsDialog!=null)settingsDialog.dismiss();});settingsDialog=formDialog("主题独立设置",box);}
 void showTiming(){String selected=uri;LinearLayout box=form();TextView label=text(14,Color.WHITE);label.setText("歌词偏移 "+timing.offset()+" 毫秒");box.addView(label);for(int amount:new int[]{-200,200,0}){Button b=button(amount==0?"恢复同步":amount<0?"提前 0.2 秒":"延后 0.2 秒");box.addView(b,new LinearLayout.LayoutParams(-1,dp(48)));b.setOnClickListener(v->{if(!selected.equals(host.state().uri)){timingDialog.dismiss();return;}if(amount==0)timing.set(0);else timing.adjust(amount);label.setText("歌词偏移 "+timing.offset()+" 毫秒");stage.follow();});}timingDialog=formDialog("调整这首歌的歌词同步",box);}
 private void speed(){String[] speeds={"0.5×","0.75×","1×","1.25×","1.5×","1.75×","2×"};float[] values={.5f,.75f,1,1.25f,1.5f,1.75f,2};new AlertDialog.Builder(activity).setTitle("播放速度").setItems(speeds,(d,n)->{if(!host.setSpeed(values[n]))Toast.makeText(activity,"当前播放设备或音频不支持倍速",Toast.LENGTH_LONG).show();}).setNegativeButton("取消",null).show();}
 private void volume(){host.volume();}
 private void showQueue(){ThemeQueueView list=new ThemeQueueView(activity,host,null);floatingQueue=list;queueDialog=new AlertDialog.Builder(activity).setTitle("播放队列，长按手柄拖动排序").setView(list).setNegativeButton("关闭",null).create();list.refresh(true);queueDialog.show();queueDialog.getWindow().setLayout(Math.min(activity.getResources().getDisplayMetrics().widthPixels-dp(24),dp(620)),Math.min(activity.getResources().getDisplayMetrics().heightPixels-dp(32),dp(480)));}
 Bitmap preview(String id,Bitmap photo){ThemedPlayerDialog page=new ThemedPlayerDialog(activity,host,true);page.setTheme(id,false);if(photo!=null)page.backdrop.previewPhoto(photo);page.stage.setTimeline(stage.timeline());int w=dp(640),h=dp(360);page.root.measure(View.MeasureSpec.makeMeasureSpec(w,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(h,View.MeasureSpec.EXACTLY));page.root.layout(0,0,w,h);Bitmap result=Bitmap.createBitmap(640,360,Bitmap.Config.ARGB_8888);Canvas canvas=new Canvas(result);canvas.scale(640f/w,360f/h);page.root.draw(canvas);page.dismiss();return result;}
 final class SceneBody extends ViewGroup {
  private final java.util.HashSet<View> shown=new java.util.HashSet<>();
  SceneBody(Context c){super(c);setClipChildren(true);}
  private void place(View v,int x,int y,int w,int h){shown.add(v);v.setVisibility(VISIBLE);if(v==metadata)album.setVisibility(h<dp(57)?GONE:VISIBLE);if(v==stage)stage.fitInline(theme.equals("professional")&&h<dp(100));v.measure(MeasureSpec.makeMeasureSpec(Math.max(0,w),MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(Math.max(0,h),MeasureSpec.EXACTLY));v.layout(x,y,x+Math.max(0,w),y+Math.max(0,h));}
  @Override protected void onMeasure(int ws,int hs){setMeasuredDimension(MeasureSpec.getSize(ws),MeasureSpec.getSize(hs));}
  @Override protected void onSizeChanged(int w,int h,int oldw,int oldh){super.onSizeChanged(w,h,oldw,oldh);sceneVersion++;if(seeking)cancelled=true;}
  private void dusk(int w,int h,boolean landscape){
   int top=dp(52),bottom=dp(8),meta=dp(46),jump=dp(48),core=dp(102);
   if(landscape){
    int left=Math.max(dp(56),Math.min((w-dp(16))*43/100,w-dp(304))),x=left+dp(16),right=w-x;
    int panelHeight=Math.max(0,h-top-bottom),padding=panelHeight>=dp(216)?dp(10):dp(2);
    if(panelHeight<dp(216))meta=dp(43);
    place(duskPanel,x,top,right,panelHeight);
    place(artworkView,0,top,left,panelHeight-dp(48));
    place(shortcuts,0,h-bottom-dp(48),left,dp(48));
    place(metadata,x+padding,top+padding,right-2*padding,meta);
    place(controls,x+padding,h-bottom-padding-core,right-2*padding,core);
    if(panelHeight>=2*padding+meta+core+jump){
     int jumpTop=h-bottom-padding-core-jump;
     place(jumps,x+padding,jumpTop,right-2*padding,jump);
     int lyricTop=top+padding+meta+dp(6);
     int lyricHeight=jumpTop-lyricTop-dp(8);
     if(lyricHeight>=dp(32))place(duskLyric,x+padding,lyricTop,right-2*padding,lyricHeight);
    }
   }else{
    int tray=meta+core+2*jump+dp(12),y=Math.max(top,h-bottom-tray);
    place(artworkView,0,top,w,y-top);
    place(duskPanel,0,y,w,Math.max(0,h-bottom-y));
    place(metadata,dp(12),y+dp(6),w-dp(24),meta);
    place(jumps,dp(12),y+dp(6)+meta,w-dp(24),jump);
    place(controls,dp(4),y+dp(6)+meta+jump,w-dp(8),core);
    place(shortcuts,dp(12),y+dp(6)+meta+jump+core,w-dp(24),jump);
   }
  }
  @Override protected void onLayout(boolean changed,int l,int t,int r,int b){
   int w=r-l,h=b-t;shown.clear();artworkView.setContentDescription("歌曲封面，左右切歌，上下切换主题，点按进入沉浸歌词");boolean landscape=w>=dp(320)&&w>h*1.2f,wide=w>=dp(580)&&landscape,compact=landscape&&(!wide||h<dp(300));int top=dp(52),gap=dp(16),bottom=dp(104);
   if(theme.equals("dusk"))dusk(w,h,landscape);
   else if(theme.equals("immersive")){place(stage,0,top,w,Math.max(dp(48),h-top-bottom));place(controls,0,h-bottom,w,bottom);}
   else if(compact){
    int left=(int)(w*.30f),x=left+dp(12),right=w-x,available=Math.max(0,h-top-bottom),side=Math.min(left-dp(8),available);place(artworkView,(left-side)/2,top+(available-side)/2,side,side);place(controls,0,h-bottom,w,bottom);
    if(theme.equals("professional")){place(tabs,x,top,right,dp(48));place(tab.equals("queue")?queueView:tab.equals("info")?information:stage,x,top+dp(48),right,Math.max(0,available-dp(48)));}
    else{place(metadata,x,top,right,dp(44));place(shortcuts,x,top+dp(44),right,dp(48));}
    if(PlayerThemes.audio(theme)){audio.setVisibility(GONE);artworkView.setContentDescription("真实频谱，音频分析可从更多播放操作中设置");}
   }else if(wide){
    int left=Math.min(Math.max(dp(280),(int)(w*.45f)),w-dp(280)-gap),x=left+gap,right=w-x;
    if(theme.equals("vinyl")){int side=Math.max(0,Math.min(left-dp(16),h-top-bottom));place(artworkView,(left-side)/2,top,side,side);place(controls,0,h-bottom,left,bottom);place(stage,x,top,right,h-top-dp(48));place(shortcuts,x,h-dp(48),right,dp(48));}
    else if(theme.equals("professional")){int side=Math.max(0,Math.min(left-dp(12),h-top-bottom));place(artworkView,(left-side)/2,top+(h-top-bottom-side)/2,side,side);place(controls,0,h-bottom,left,bottom);int meta=h<dp(360)?dp(44):dp(57);place(metadata,x,top,right,meta);place(tabs,x,top+meta,right,dp(48));int y=top+meta+dp(48);place(tab.equals("queue")?queueView:tab.equals("info")?information:stage,x,y,right,Math.max(0,h-y));}
    else{int reserve=PlayerThemes.audio(theme)?dp(48):0,side=Math.max(0,Math.min(left-dp(16),h-top-reserve));place(artworkView,(left-side)/2,top+(h-top-reserve-side)/2,side,side);int y=Math.max(top,(h-dp(220))/2);place(metadata,x,y,right,dp(57));place(controls,x,y+dp(64),right,bottom);place(shortcuts,x,y+dp(172),right,dp(48));if(PlayerThemes.audio(theme))place(audio,0,h-dp(48),left,dp(48));}
   }else if(theme.equals("professional")){
    int side=Math.max(0,Math.min(w-dp(32),h-dp(370)));place(artworkView,(w-side)/2,top,side,side);int y=top+side+dp(8);place(metadata,dp(8),y,w-dp(16),dp(57));y+=dp(57);place(tabs,0,y,w,dp(48));y+=dp(48);place(tab.equals("queue")?queueView:tab.equals("info")?information:stage,0,y,w,Math.max(0,h-bottom-y));place(controls,0,h-bottom,w,bottom);
   }else{int reserve=PlayerThemes.audio(theme)?dp(48):0,side=Math.max(0,Math.min(w-dp(32),h-top-dp(235)-reserve));place(artworkView,(w-side)/2,top,side,side);place(metadata,dp(8),top+side+dp(8),w-dp(16),dp(57));place(controls,0,h-bottom-dp(48)-reserve,w,bottom);place(shortcuts,0,h-dp(48)-reserve,w,dp(48));if(reserve>0)place(audio,0,h-dp(48),w,dp(48));}
   if(theme.equals("glass")&&glassPanel==null&&controls.getWidth()>0){glassPanel=new ThemeGlass(backdrop,controls.getWidth(),controls.getHeight(),dp(24));controls.setBackground(glassPanel);}
   if(shown.contains(stage)&&stage.browseStart()>=0)place(browse,stage.getLeft(),stage.getBottom()-dp(48),stage.getWidth(),dp(48));for(int i=0;i<getChildCount();i++)if(!shown.contains(getChildAt(i)))getChildAt(i).setVisibility(GONE);
  }
 }
}
