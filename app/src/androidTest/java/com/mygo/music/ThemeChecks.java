package com.mygo.music;
import android.app.*;
import android.content.*;
import android.content.pm.ActivityInfo;
import android.graphics.*;
import android.media.*;
import android.os.*;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.*;
import org.json.*;
import java.io.*;
import java.nio.*;
import java.util.*;
/** Real native scene rendering, service clocks, system playback capture, and persistence. */
final class ThemeChecks {
 final Instrumentation test;final Context context;final NowPlayingChecks actions;final CompletionChecks helper;
 ThemeChecks(Instrumentation t){test=t;context=t.getTargetContext();actions=new NowPlayingChecks(t);helper=new CompletionChecks(t);}
 void check(boolean b,String m){NowPlayingChecks.check(b,m);}void ui(NowPlayingChecks.Action a)throws Exception{actions.ui(a);}
 void screenshot(String name)throws Exception{test.waitForIdleSync();SystemClock.sleep(100);Bitmap b=test.getUiAutomation().takeScreenshot();File dir=new File(context.getExternalFilesDir(null),"qa/themes");dir.mkdirs();try(FileOutputStream out=new FileOutputStream(new File(dir,name+".png"))){b.compress(Bitmap.CompressFormat.PNG,100,out);}finally{b.recycle();}}
 void targets(ThemedPlayerDialog p){for(View v:new View[]{p.play,p.previous,p.next,p.shuffle,p.repeat}){Rect r=new Rect();check(v.getGlobalVisibleRect(r)&&r.width()==v.getWidth()&&r.height()==v.getHeight(),"clipped theme transport "+p.theme()+" "+v.getContentDescription());check(v.getWidth()>=p.dp(48)&&v.getHeight()>=p.dp(48),"small theme transport "+p.theme()+" "+v.getContentDescription()+" "+v.getWidth()+"x"+v.getHeight()+" minimum="+p.dp(48));}}
 File wave(String name)throws Exception{int frames=48000*32;ByteBuffer b=ByteBuffer.allocate(44+frames*4).order(ByteOrder.LITTLE_ENDIAN);b.put("RIFF".getBytes("US-ASCII")).putInt(36+frames*4).put("WAVEfmt ".getBytes("US-ASCII")).putInt(16).putShort((short)1).putShort((short)2).putInt(48000).putInt(192000).putShort((short)4).putShort((short)16).put("data".getBytes("US-ASCII")).putInt(frames*4);for(int n=0;n<frames;n++){b.putShort((short)(Math.sin(n*2*Math.PI*440/48000)*12000));b.putShort((short)(Math.sin(n*2*Math.PI*880/48000)*7000));}File f=new File(context.getCacheDir(),name+".wav");try(FileOutputStream out=new FileOutputStream(f)){out.write(b.array());}return f;}
 void fft(){AudioSpectrumMath math=new AudioSpectrumMath();short[] pcm=new short[4096];for(int n=0;n<2048;n++){pcm[n*2]=(short)(12000*Math.sin(n*2*Math.PI*440/48000));pcm[n*2+1]=(short)(6000*Math.sin(n*2*Math.PI*880/48000));}AudioAnalysis.Frame f=math.append(pcm,pcm.length,48000);check(f!=null&&f.stereo&&Math.abs(f.peakLeft-440)<25&&Math.abs(f.peakRight-880)<25&&f.rmsLeft>f.rmsRight*1.8f,"FFT confused distinct genuine stereo PCM");math.reset();f=math.append(new short[4096],4096,48000);for(float v:f.bands)check(v==0,"silence produced invented frequency bars");}
 void input(int action,float x,float y,long down){MotionEvent e=MotionEvent.obtain(down,SystemClock.uptimeMillis(),action,x,y,0);e.setSource(InputDevice.SOURCE_TOUCHSCREEN);test.getUiAutomation().injectInputEvent(e,true);e.recycle();}
 private float measureNativeSpeed(PlaybackService service,MediaPlayer expected)throws Exception{
  float[] rates=new float[3];
  long[] sample=new long[2];
  ui(()->{
   check(Math.abs(expected.getPlaybackParams().getSpeed()-1.5f)<.01f,"native player did not accept 1.5x");
   sample[0]=expected.getCurrentPosition();sample[1]=SystemClock.elapsedRealtimeNanos();
  });
  for(int i=0;i<rates.length;i++){
   long startPosition=sample[0],startTime=sample[1];
   SystemClock.sleep(1500);
   ui(()->{
    PlaybackService.Snapshot state=service.snapshot();
    check(state.playing&&state.player==expected,"speed check did not keep the same active native player");
    sample[0]=state.position;sample[1]=SystemClock.elapsedRealtimeNanos();
   });
   rates[i]=(sample[0]-startPosition)*1_000_000f/(sample[1]-startTime);
  }
  float[] sorted=rates.clone();Arrays.sort(sorted);float median=sorted[1];
  check(median>1.25f&&median<1.8f,"native clock at 1.5x outside expected range: "+Arrays.toString(rates));
  return median;
 }
 void run()throws Exception{
  fft();SharedPreferences prefs=context.getSharedPreferences("library",0);Map<String,?> original=new HashMap<>(prefs.getAll());prefs.edit().putBoolean("player_remember_theme",true).putString("player_theme","dynamic").putBoolean("auto_cache",false).remove("selected_source").putFloat("play_speed",1).commit();MainActivity activity=(MainActivity)test.startActivitySync(new Intent(context,MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));PlaybackService[] svc={null};helper.await(()->{svc[0]=(PlaybackService)FullPortChecks.field(activity,"playbackService");return svc[0]!=null;},"theme service missing");PlaybackService service=svc[0];ThemedPlayerDialog[] page={null};ArrayList<File> files=new ArrayList<>();File custom=ThemeBackdrop.photo(context,"dynamic"),backup=new File(context.getCacheDir(),"theme-background-backup.jpg");boolean hadCustom=custom.isFile();if(hadCustom)check(custom.renameTo(backup),"cannot preserve custom theme background");File art=new File(context.getCacheDir(),"theme-qa-cover.png");Bitmap cover=Bitmap.createBitmap(640,640,Bitmap.Config.ARGB_8888);Canvas cc=new Canvas(cover);Paint cp=new Paint(3);cp.setShader(new LinearGradient(0,0,640,640,0xff467d94,0xffd5b4a5,Shader.TileMode.CLAMP));cc.drawRect(0,0,640,640,cp);cp.setShader(null);cp.setColor(0x669dc8b6);cc.drawCircle(490,145,230,cp);try(FileOutputStream out=new FileOutputStream(art)){cover.compress(Bitmap.CompressFormat.PNG,100,out);}cover.recycle();files.add(art);
  try{
   JSONArray queue=new JSONArray();for(int i=0;i<3;i++){File wav=wave("theme-stereo-"+i);files.add(wav);String uri=android.net.Uri.fromFile(wav).toString();JSONObject track=new JSONObject().put("name",i==0?"海风与星光":i==1?"晨间序曲":"雨后漫步").put("artists",new JSONArray().put(new JSONObject().put("name","MyGo 播放体验"))).put("album",new JSONObject().put("name","双声道原生实测").put("imageUrl",art.toURI().toString()));queue.put(new JSONObject().put("uri",uri).put("title",track.optString("name")).put("track",track));}
   String uri=queue.getJSONObject(0).getString("uri");String raw=new JSONObject().put("lrc","[00:00.00]海风带着星光\n[00:03.00]沿着旋律慢慢走\n[00:06.00]在每个安静的夜晚\n[00:09.00]让歌声陪伴你").put("translation","[00:00.00]The wind carries starlight").put("romanization","[00:00.00]hai feng dai zhe xing guang").toString();ui(()->{HashMap<String,String> saved=(HashMap<String,String>)FullPortChecks.field(activity,"localLyrics");for(int i=0;i<queue.length();i++)saved.put(queue.optJSONObject(i).optString("uri"),raw);PlaybackService.startQueue(context,queue,0,0,80,false,true,"high");});helper.await(()->service.snapshot().playing&&service.snapshot().position>100,"theme native stereo file did not play");ui(()->{NowPlayingChecks.invoke(activity,"showNowPlaying");page[0]=(ThemedPlayerDialog)FullPortChecks.field(activity,"themedPlayer");});helper.await(()->page[0]!=null&&page[0].isShowing()&&page[0].stage.timeline().lines.size()==4&&page[0].host.artwork(uri)!=null,"theme track art/timeline missing");check(!page[0].stage.timeline().lines.get(0).romanization.isEmpty(),"source romanization lost");MediaPlayer core=service.snapshot().player;long generation=service.snapshot().generation;
   for(String id:PlayerThemes.IDS){ui(()->page[0].setTheme(id,true));test.waitForIdleSync();ui(()->targets(page[0]));check(service.snapshot().player==core&&service.snapshot().generation==generation&&service.snapshot().playing,"theme replaced shared playback engine "+id);screenshot(id);}
   ui(()->{page[0].setTheme("dusk",true);service.pause();service.seek(5000);});
   helper.await(()->Math.abs(service.snapshot().position-5000)<180&&page[0].forwardTen.isShown(),
       "dusk jump controls unavailable after seeking");
   ui(()->{
    page[0].refresh();
    check("沿着旋律慢慢走".contentEquals(page[0].duskLyric.getText()),"dusk did not show the current lyric");
    actions.seekEvent(page[0].progress,MotionEvent.ACTION_DOWN,.12f);
    actions.seekEvent(page[0].progress,MotionEvent.ACTION_MOVE,.24f);
    CharSequence preview=page[0].duskLyric.isShown()?page[0].duskLyric.getText():page[0].transportStatus.getText();
    check("在每个安静的夜晚".contentEquals(preview),
        "drag did not show target lyric: "+preview+" slider="+page[0].progress.getProgress());
    if(page[0].duskLyric.isShown())check("松手跳转".contentEquals(page[0].transportStatus.getText()),
        "wide dusk repeated the lyric in the transport status");
    check(Math.abs(service.snapshot().position-5000)<180,"drag preview changed the native position");
    actions.seekEvent(page[0].progress,MotionEvent.ACTION_CANCEL,.24f);
    check(page[0].transportStatus.getText().length()==0,"cancel retained the lyric preview");
    check(Math.abs(service.snapshot().position-5000)<180,"cancel committed the preview");
   });
   System.out.println("MYGO_LYRIC_SCRUB_OK: current line, target line, no playback seek before release, cancel restores status");
   ui(()->page[0].forwardTen.performClick());
   helper.await(()->Math.abs(service.snapshot().position-15000)<180,"dusk fast-forward did not seek ten seconds");
   ui(()->page[0].backTen.performClick());
   helper.await(()->Math.abs(service.snapshot().position-5000)<180,"dusk rewind did not seek ten seconds");
   ui(()->check(!service.snapshot().playing&&service.snapshot().player==core&&service.snapshot().generation==generation,
       "dusk seek started paused audio or replaced the shared player"));
   helper.await(()->service.snapshot().seekTarget<0,"first dusk seek callback did not settle");
   ui(()->{
    page[0].forwardTen.performClick();
    page[0].forwardTen.performClick();
    check(Math.abs(service.snapshot().seekTarget-25000)<180,"rapid dusk fast-forward lost the second press");
    check(Math.abs(page[0].progress.getProgress()-7812)<65,"dusk slider did not preview the combined seek");
   });
   helper.await(()->service.snapshot().seekTarget<0&&Math.abs(service.snapshot().position-25000)<180,
       "rapid dusk fast-forward did not reach the actual combined position");
   ui(()->{
    page[0].backTen.performClick();
    page[0].backTen.performClick();
    page[0].backTen.performClick();
    check(service.snapshot().seekTarget==0,"rapid rewind did not clamp to the start of the song");
   });
   helper.await(()->service.snapshot().seekTarget<0&&service.snapshot().position<180,
       "rapid rewind did not complete at the start");
   ui(()->check(!service.snapshot().playing&&service.snapshot().player==core&&service.snapshot().generation==generation,
       "rapid seek replaced the native player or resumed a paused track"));
   System.out.println("MYGO_DUSK_CONTROLS_OK: forward and reverse ten-second seeks preserve paused native player");
   ui(()->{page[0].setTheme("dynamic",true);service.resume();});
   helper.await(()->service.snapshot().playing,"native clock did not resume after dusk checks");
   ui(()->{page[0].setTheme("dynamic",true);page[0].play.performClick();});helper.await(()->!service.snapshot().playing,"theme pause failed");ui(()->service.seek(1000));helper.await(()->Math.abs(service.snapshot().position-1000)<100,"speed check could not reset within the fixture");int paused=service.snapshot().position;ui(()->check(service.setSpeed(1.5f),"native speed rejected"));SystemClock.sleep(200);check(!service.snapshot().playing&&Math.abs(service.snapshot().position-paused)<100,"speed changed while paused started audio");ui(()->page[0].play.performClick());helper.await(()->service.snapshot().playing,"theme resume failed");int resuming=service.snapshot().position;helper.await(()->service.snapshot().position>resuming+300,"resumed native clock did not advance");float ratio=measureNativeSpeed(service,core);ui(()->{service.setSpeed(1);service.pause();});int held=service.snapshot().position;
   ui(()->{actions.seekEvent(page[0].progress,MotionEvent.ACTION_DOWN,.2f);actions.seekEvent(page[0].progress,MotionEvent.ACTION_MOVE,.5f);check(Math.abs(service.snapshot().position-held)<180,"theme sought during drag preview");actions.seekEvent(page[0].progress,MotionEvent.ACTION_UP,.5f);});int expectedSeek=(Integer)FullPortChecks.field(page[0],"seekPreview");check(expectedSeek>14000&&expectedSeek<18000,"pointer did not choose mid-song seek "+expectedSeek);helper.await(()->Math.abs(service.snapshot().position-expectedSeek)<200,"theme release seek failed expected="+expectedSeek+" position="+service.snapshot().position);ui(()->page[0].stage.setTimeline(LyricsTimeline.parse(raw)));check(page[0].stage.timeline().lines.get(1).start==3000,"source timeline altered");ui(()->page[0].setTheme("immersive",true));helper.await(()->{Map<Integer,Float> centers=(Map<Integer,Float>)FullPortChecks.field(page[0].stage,"drawnCenters");return centers.containsKey(3);},"immersive lyric lines not drawn");ui(()->{Map<Integer,Float> centers=(Map<Integer,Float>)FullPortChecks.field(page[0].stage,"drawnCenters");float y=centers.get(3);actions.event(page[0].stage,MotionEvent.ACTION_DOWN,page[0].stage.getWidth()/2f,y);actions.event(page[0].stage,MotionEvent.ACTION_UP,page[0].stage.getWidth()/2f,y);});helper.await(()->Math.abs(service.snapshot().position-9000)<250,"actual lyric tap did not seek source timestamp");
   ui(()->{page[0].setTheme("professional",true);page[0].tab="queue";page[0].body.requestLayout();});test.waitForIdleSync();check(page[0].queueView.getVisibility()==View.VISIBLE,"professional queue tab did not open");ui(()->NowPlayingChecks.invoke(page[0],"showQueue"));test.waitForIdleSync();ListView list=(ListView)FullPortChecks.field(page[0].floatingQueue,"list");helper.await(()->list.getChildCount()>=3,"floating queue rows missing");Rect first=new Rect(),third=new Rect();ui(()->{((ViewGroup)list.getChildAt(0)).getChildAt(0).getGlobalVisibleRect(first);((ViewGroup)list.getChildAt(2)).getChildAt(0).getGlobalVisibleRect(third);});long down=SystemClock.uptimeMillis();input(MotionEvent.ACTION_DOWN,first.centerX(),first.centerY(),down);SystemClock.sleep(700);for(int i=1;i<=6;i++){input(MotionEvent.ACTION_MOVE,first.centerX(),first.centerY()+(third.centerY()-first.centerY())*i/6f,down);SystemClock.sleep(50);}input(MotionEvent.ACTION_UP,third.centerX(),third.centerY(),down);helper.await(()->service.queueSnapshot().optJSONObject(2).optString("uri").equals(uri),"native queue drag did not reorder service queue");check(service.snapshot().player==core&&service.snapshot().generation==generation,"queue drag restarted selected audio");ui(()->{page[0].host.queueRemove(1);page[0].queueDialog.dismiss();});check(service.queueSnapshot().length()==2,"theme queue remove failed");ui(()->page[0].host.queueAdd());SourcePlaylistUiChecks.click(test,"海风与星光");helper.await(()->service.queueSnapshot().length()==3,"theme queue add did not enqueue selected library track");
   ui(()->{prefs.edit().putInt(PlayerThemes.key("dynamic","background_mode"),1).commit();ThemeBackdrop.importPhoto(context,android.net.Uri.fromFile(art),"dynamic");page[0].setTheme("dynamic",true);});check(ThemeBackdrop.photo(context,"dynamic").isFile(),"theme background not saved");ui(()->{page[0].dismiss();NowPlayingChecks.invoke(activity,"showNowPlaying");page[0]=(ThemedPlayerDialog)FullPortChecks.field(activity,"themedPlayer");});check(page[0].theme().equals("dynamic")&&prefs.getInt(PlayerThemes.key("dynamic","background_mode"),0)==1,"theme reopen lost saved settings");ui(()->{page[0].showThemes();});helper.await(()->SourcePlaylistUiChecks.node(test,"进入主题")!=null,"theme center unavailable");screenshot("theme-center");test.getUiAutomation().performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);helper.await(()->(Boolean)FullPortChecks.field(page[0],"focused"),"theme center did not release window");
   Object retainedLibraryCover=FullPortChecks.field(activity,"coverArt"),retainedBrowser=FullPortChecks.field(activity,"sourceBrowser");ui(()->activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));helper.await(()->page[0].root.getHeight()>page[0].root.getWidth(),"portrait layout did not rotate");ui(()->targets(page[0]));screenshot("portrait");check(service.snapshot().player==core,"rotation replaced audio engine");ui(()->activity.setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));helper.await(()->page[0].root.getWidth()>page[0].root.getHeight(),"landscape layout did not return");helper.await(()->page[0].host.artwork(uri)!=null,"rotation lost active album artwork");check(FullPortChecks.field(activity,"coverArt")==retainedLibraryCover&&FullPortChecks.field(activity,"sourceBrowser")==retainedBrowser,"rotation rebuilt library or lost source browser history");
   test.getUiAutomation().grantRuntimePermission(context.getPackageName(),android.Manifest.permission.RECORD_AUDIO);ui(()->{page[0].setTheme("spectrum",true);service.seek(0);service.resume();});helper.await(()->service.snapshot().position>300,"capture source clock did not advance");ui(()->PlayerAudioPermissions.request(activity));SourcePlaylistUiChecks.click(test,"Start now");helper.await(()->AudioAnalysis.authorized,"system media projection capture unavailable: "+AudioAnalysis.status);helper.await(()->{AudioAnalysis.Frame f=AudioAnalysis.frame();return f.stereo&&f.rmsLeft>.03f&&Math.abs(f.peakLeft-440)<45&&Math.abs(f.peakRight-880)<45;},"real captured stereo frequencies missing: "+AudioAnalysis.status);screenshot("spectrum-measured");int savedVolume=service.snapshot().volume;ui(()->service.setVolume(0));helper.await(()->!AudioAnalysis.playing&&AudioAnalysis.measured.time==0,"muted output retained measured spectrum");ui(()->service.setVolume(savedVolume));helper.await(()->AudioAnalysis.frame().stereo&&AudioAnalysis.frame().rmsLeft>.03f,"unmute did not resume actual capture");ui(()->service.pause());helper.await(()->!AudioAnalysis.playing&&AudioAnalysis.measured.time==0,"paused output retained measured spectrum");ui(()->service.resume());helper.await(()->AudioAnalysis.frame().stereo&&AudioAnalysis.frame().rmsLeft>.03f,"resume did not restore actual capture");ui(()->page[0].setTheme("halo",true));screenshot("halo-measured");ui(()->page[0].setTheme("minimal",true));helper.await(()->AudioAnalysis.measured.time==0&&!AudioAnalysis.visible,"hidden spectrum kept capturing");
   for(int i=0;i<100;i++){final String id=PlayerThemes.IDS[i%PlayerThemes.IDS.length];ui(()->page[0].setTheme(id,true));}check(service.snapshot().player==core&&service.snapshot().generation==generation,"100 theme switches restarted shared audio");ui(()->{prefs.edit().putString("player_default_theme","minimal").putBoolean("player_remember_theme",false).commit();page[0].dismiss();NowPlayingChecks.invoke(activity,"showNowPlaying");page[0]=(ThemedPlayerDialog)FullPortChecks.field(activity,"themedPlayer");});check(page[0].theme().equals("minimal"),"default entry ignored disabled last-theme memory");ui(()->{page[0].setTheme("dynamic",true);page[0].host.queueRemove(2);service.setModes(false,false);actions.seekEvent(page[0].progress,MotionEvent.ACTION_DOWN,.2f);actions.seekEvent(page[0].progress,MotionEvent.ACTION_MOVE,.8f);service.seek(22000);page[0].next.performClick();});helper.await(()->service.snapshot().ready&&!service.snapshot().uri.equals(uri),"theme next did not reach next audio");ui(()->actions.seekEvent(page[0].progress,MotionEvent.ACTION_UP,.8f));check(service.snapshot().position<4000&&service.snapshot().seekTarget<0,"stale theme seek jumped replacement track");
   System.out.println("MYGO_RAPID_SEEK_OK: combined forward and backward taps, immediate elapsed display, paused native clock, and old seek cancellation on track replacement");ui(()->page[0].previous.performClick());helper.await(()->service.snapshot().ready&&service.snapshot().uri.equals(uri),"theme previous did not return to prior audio");System.out.println("MYGO_THEMES_OK scenes=10 stereoCapture=440/880Hz mutePauseResume=true actualQueueDrag=true speedClock="+ratio+" rotations=true switches=100");
  }finally{ui(()->{context.stopService(new Intent(context,PlayerAudioCaptureService.class));if(page[0]!=null)page[0].dismiss();service.setSpeed(1);service.clearQueue();activity.finish();});for(File f:files)f.delete();ThemeBackdrop.photo(context,"dynamic").delete();if(hadCustom)check(backup.renameTo(custom),"cannot restore original theme background");new TurntableLyricsChecks(test).restore(prefs,original);}
 }
}
