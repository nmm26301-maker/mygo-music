package com.mygo.music;

import android.app.*;
import android.content.*;
import android.graphics.Color;
import android.media.*;
import android.media.session.*;
import android.net.Uri;
import android.os.*;
import org.json.*;
import java.io.*;
import java.lang.ref.WeakReference;
import java.util.*;

/** One player and queue survive Activity recreation, foreground/background changes and media controls. */
public class PlaybackService extends Service {
    public static final String ACTION_PLAY="com.mygo.music.PLAY",ACTION_QUEUE="com.mygo.music.QUEUE",ACTION_PAUSE="com.mygo.music.PAUSE",ACTION_RESUME="com.mygo.music.RESUME",ACTION_STOP="com.mygo.music.STOP",ACTION_NEXT="com.mygo.music.NEXT",ACTION_PREVIOUS="com.mygo.music.PREVIOUS";
    static final String ACTION_OPEN_PLAYER="com.mygo.music.OPEN_PLAYER";
    interface Listener {void changed(Snapshot snapshot);}
    static final class Snapshot {
        MediaPlayer player;boolean playRequested;long queueRevision;float speed=1;boolean buffering;int buffered,queueSize;boolean ready,loading,playing,remote,shuffle,repeat,qualitySwitching,offlineOnly,live,cacheHit;String toneInfo="",qualityIssue="",failedQuality="";long sleepRemaining;boolean sleepAfterTrack;long qualityIssueId;String uri="",title="",error="",source="",stream="",requestedQuality=AudioQuality.DEFAULT,qualityInfo="";long errorId,generation;int position,duration,volume,index,seekTarget=-1;HashMap<String,String> headers=new HashMap<>();JSONObject track;
        boolean pauseAction(){return loading||buffering?playRequested:playing;}
        int seekPosition(){return seekTarget>=0?seekTarget:position;}
        boolean seekable(){return ready&&!live&&!uri.isEmpty()&&duration>0;}
        String artist(){
            if(track==null)return "";
            JSONArray values=track.optJSONArray("artists");
            StringBuilder artists=new StringBuilder();
            if(values!=null)for(int i=0;i<Math.min(values.length(),3);i++){
                JSONObject entry=values.optJSONObject(i);
                String name=entry==null?values.optString(i,""):entry.optString("name");
                if(name.isEmpty())continue;
                if(artists.length()>0)artists.append(" / ");
                artists.append(name);
            }
            return artists.length()>0?artists.toString():track.optString("artist");
        }
        String transportStatus(){
            if(loading)return playRequested?"准备音频":"已暂停";
            if(buffering&&playRequested)return "缓冲中";
            return "";
        }
    }
    public class Binder extends android.os.Binder {PlaybackService getService(){return PlaybackService.this;}}
    private final IBinder binder=new Binder();private final Handler main=new Handler(Looper.getMainLooper());private final ArrayList<WeakReference<Listener>> listeners=new ArrayList<>();
    private long queueRevision=System.nanoTime();private float speed=1,appliedSpeed=1;private MediaPlayer speedTarget;
    private final ArrayList<JSONObject> requestedNext=new ArrayList<>();private final ShuffleOrder<JSONObject> shuffleOrder=new ShuffleOrder<>();private ArrayList<JSONObject> queue=new ArrayList<>();private int index=-1,percent=80,initialPosition,lastKnownPosition;private volatile long generation=System.nanoTime(),errorId=System.nanoTime();
    private boolean ready,loading,wanted,shuffle,repeat,foreground,resumeAfterFocus,ducked,closed,trackReported,currentCached;private String error="",quality=AudioQuality.DEFAULT,stream="",streamKind="";
    private final java.util.concurrent.ExecutorService mediaWorkers=java.util.concurrent.Executors.newFixedThreadPool(2);
    private PluginMedia.PlaybackProbe playbackProbe;
    private final Set<AudioCache.Entry> pendingCacheLyrics=new HashSet<>();
    private String radioSource="",radioId="",radioFailure="";private long radioRevision;private boolean radioFetching,radioWaiting;
    private final PlaybackTone tone=new PlaybackTone(()->main.post(()->{if(!closed){applyVolume();publish();}}));
    private long sleepDeadline;private String sleepEndTrack="";
    private final Runnable sleepTask=()->checkSleepTimer();
    private final PlaybackLoudness loudness=new PlaybackLoudness();private JSONObject audioInfo=new JSONObject();private final RemoteCompletion remoteCompletion=new RemoteCompletion();
    private boolean codecAttempted,sourceResolved,qualityReload;private File decodedFile;
    private AudioQualitySwitch qualityChange;private String activeQuality=AudioQuality.DEFAULT,qualityIssue="",failedQuality="";private long qualityIssueId,seekRevision;
    private int seekingTo=-1,seekTarget=-1;
    private HlsPlayback hlsPlayback;private LiveAacPlayback liveAacPlayback;private boolean liveSource;private long livePausedAt;private Runnable prepareTimeout,clockGuard;
    private boolean buffering;private int buffered;private MediaPlayer player;private HashMap<String,String> headers=new HashMap<>();private PluginManager plugins;private PluginRemote remote;private AudioCache cache;private SharedPreferences prefs;private AudioManager audio;private MediaSession session;private long sessionId;private int notificationId=7;private AudioFocusRequest focusRequest;private VolumeProvider remoteVolume;
    private MediaMetadata publishedMetadata;
    private String notificationTitle,notificationText;
    private boolean notificationPause,notificationOngoing;
    private final AudioManager.OnAudioFocusChangeListener focusListener=focus->{if(closed||remote.active())return;if(focus==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK){ducked=true;applyVolume();return;}if(focus==AudioManager.AUDIOFOCUS_GAIN){ducked=false;applyVolume();if(resumeAfterFocus){resumeAfterFocus=false;if(liveSource){resume();return;}resume();}return;}if(focus<0){boolean resume=wanted;pauseInternal(false);resumeAfterFocus=focus==AudioManager.AUDIOFOCUS_LOSS_TRANSIENT&&resume;}};
    private final BroadcastReceiver noisy=new BroadcastReceiver(){@Override public void onReceive(Context context,Intent intent){if(AudioManager.ACTION_AUDIO_BECOMING_NOISY.equals(intent.getAction())&&!remote.active())pause();}};
    @Override public IBinder onBind(Intent intent){return binder;}
    @Override public void onCreate(){super.onCreate();prefs=getSharedPreferences("library",0);audio=(AudioManager)getSystemService(AUDIO_SERVICE);speed=Math.max(.5f,Math.min(2,prefs.getFloat("play_speed",1)));plugins=new PluginManager(getApplicationContext());cache=AudioCache.shared(this);shuffle=prefs.getBoolean("shuffle",false);repeat=prefs.getBoolean("repeat",false);remote=new PluginRemote(plugins,new PluginRemote.Listener(){public void state(JSONObject value){if(closed)return;boolean ended=remoteCompletion.update(value);String track=value.optString("trackId");for(int i=0;i<queue.size();i++){Uri uri=Uri.parse(queue.get(i).optString("uri"));if(remote.source().equals(uri.getAuthority())&&track.equals(uri.getQueryParameter("id"))){if(index!=i){requestedNext.remove(queue.get(i));if(shuffle)shuffleOrder.select(queue,queue.get(i));index=i;generation++;trackReported=false;}break;}}ready=remote.ready();loading=false;wanted=remote.playing();if(!sleepEndTrack.isEmpty()&&!track.isEmpty()&&!track.equals(Uri.parse(sleepEndTrack).getQueryParameter("id"))){clearSleepTimer();pause();return;}percent=Math.max(0,Math.min(100,value.optInt("volume",percent)));if(remoteVolume!=null)remoteVolume.setCurrentVolume(percent);if(wanted)recordAndCache();publish();if(ended){if(finishSleepTrack())return;if(repeat)resolve(index,0,true);else next();}}public void error(String message){fail(message);}});
        createSession();
        if(Build.VERSION.SDK_INT>=26){NotificationChannel channel=new NotificationChannel("mygo-playback","MyGo Music 播放",NotificationManager.IMPORTANCE_LOW);getSystemService(NotificationManager.class).createNotificationChannel(channel);}
        IntentFilter filter=new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY);if(Build.VERSION.SDK_INT>=33)registerReceiver(noisy,filter,Context.RECEIVER_NOT_EXPORTED);else registerReceiver(noisy,filter);
        main.postDelayed(new Runnable(){public void run(){if(closed)return;if(index>=0&&(ready||loading)){Snapshot state=snapshot();persist(state);updateMediaState(state);if(foreground&&sleepDeadline>0)notifyPlayback(state);}main.postDelayed(this,1000);}},1000);
    }
    // A stopped session is finished. Late framework controls must retain its old identity.
    private void createSession(){
        if(session!=null)notificationId=notificationId==Integer.MAX_VALUE?7:notificationId+1;sessionId=System.nanoTime();MediaSession created=new MediaSession(this,"MyGo Music");session=created;publishedMetadata=null;created.setSessionActivity(playerActivity());created.setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS|MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS);
        created.setCallback(new MediaSession.Callback(){private boolean current(){return !closed&&session==created;}@Override public void onPlay(){if(current())resume();}@Override public void onPause(){if(current())pause();}@Override public void onStop(){if(current())stopPlayback();}@Override public void onSkipToNext(){if(current())next();}@Override public void onSkipToPrevious(){if(current())previous();}@Override public void onSeekTo(long position){if(current()&&snapshot().seekable())seek((int)Math.max(0,Math.min(Integer.MAX_VALUE,position)));}});
        created.setPlaybackToLocal(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());
    }
    @Override public int onStartCommand(Intent intent,int flags,int startId){
        if(intent==null||intent.hasExtra("sessionId")&&intent.getLongExtra("sessionId",0)!=sessionId)
            return START_NOT_STICKY;
        String action=intent.getAction();
        try{
            if(ACTION_QUEUE.equals(action)||ACTION_PLAY.equals(action)){
                // Meet the foreground start deadline before opening a potentially large queue file.
                ensureForeground();
                int target=ACTION_QUEUE.equals(action)?intent.getIntExtra("index",0):0;
                ArrayList<JSONObject> next;
                try{
                    JSONArray values=ACTION_QUEUE.equals(action)?new JSONArray(readQueue(intent)):new JSONArray().put(
                        new JSONObject().put("uri",intent.getStringExtra("uri")).put("title",intent.getStringExtra("title")));
                    next=validatedQueue(values,target);
                }catch(Exception invalid){
                    android.util.Log.w("MyGoPlayback","Rejected playback request",invalid);
                    if(index<0||index>=queue.size()){
                        fail("播放队列无效，请重新选择歌曲");
                        stopSession();
                    }
                    return START_NOT_STICKY;
                }
                queue=next;requestedNext.clear();shuffleOrder.reset(queue,null);queueRevision++;
                if(ACTION_QUEUE.equals(action)){
                    selectRadio(target);
                    shuffle=intent.getBooleanExtra("shuffle",false);repeat=intent.getBooleanExtra("repeat",false);
                    percent=Math.max(0,Math.min(100,intent.getIntExtra("volume",80)));
                    quality=AudioQuality.normalize(intent.getStringExtra("quality"));
                    prefs.edit().putString("play_quality",quality).apply();
                }else clearRadio();
                resolve(target,intent.getIntExtra("position",0),true);
            }else if(ACTION_PAUSE.equals(action))pause();
            else if(ACTION_RESUME.equals(action))resume();
            else if(ACTION_NEXT.equals(action))next();
            else if(ACTION_PREVIOUS.equals(action))previous();
            else if(ACTION_STOP.equals(action)||"STOP".equals(action))stopPlayback();
        }catch(Exception failure){fail(failure.getMessage()==null?"播放启动失败":failure.getMessage());}
        return START_NOT_STICKY;
    }
    private static ArrayList<JSONObject> validatedQueue(JSONArray values,int index)throws JSONException,IOException{
        if(index<0||index>=values.length())throw new IOException("播放队列位置无效");
        ArrayList<JSONObject> queue=new ArrayList<>();
        for(int i=0;i<values.length();i++){
            JSONObject item=values.getJSONObject(i);
            if(item.optString("uri").trim().isEmpty())throw new IOException("歌曲缺少地址");
            queue.add(item);
        }
        return queue;
    }
    private String readQueue(Intent intent)throws Exception{String file=intent.getStringExtra("queueFile");if(file==null)return intent.getStringExtra("queue");if(!file.matches("mygo-queue-[A-Za-z0-9-]+\\.json"))throw new IOException("无效的播放队列文件");File path=new File(getCacheDir(),file);try{if(path.length()>8*1024*1024)throw new IOException("播放队列超过大小限制");return PluginIdentity.read(path);}finally{path.delete();}}
    static void startQueue(Context context,JSONArray queue,int index,int position,int volume,boolean shuffle,boolean repeat,String quality)throws IOException{
        byte[] data=queue.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);if(data.length>8*1024*1024)throw new IOException("播放队列超过 8 MB");Intent intent=new Intent(context,PlaybackService.class).setAction(ACTION_QUEUE).putExtra("index",index).putExtra("position",position).putExtra("volume",volume).putExtra("shuffle",shuffle).putExtra("repeat",repeat).putExtra("quality",quality);File file=null;
        try{if(data.length>200000){file=File.createTempFile("mygo-queue-",".json",context.getCacheDir());try(FileOutputStream output=new FileOutputStream(file)){output.write(data);}intent.putExtra("queueFile",file.getName());}else intent.putExtra("queue",new String(data,java.nio.charset.StandardCharsets.UTF_8));if(Build.VERSION.SDK_INT>=26)context.startForegroundService(intent);else context.startService(intent);}catch(Exception error){if(file!=null)file.delete();if(error instanceof IOException)throw (IOException)error;throw new IOException(error);}
    }

    void addListener(Listener listener){for(WeakReference<Listener> reference:listeners)if(reference.get()==listener)return;listeners.add(new WeakReference<>(listener));listener.changed(snapshot());}
    void removeListener(Listener listener){listeners.removeIf(reference->reference.get()==null||reference.get()==listener);}
    MediaSession.Token token(){return session.getSessionToken();}
    Snapshot snapshot(){Snapshot value=new Snapshot();value.queueRevision=queueRevision;value.speed=speed;value.buffering=buffering;value.buffered=buffered;value.queueSize=queue.size();value.sleepRemaining=Math.max(0,sleepDeadline-SystemClock.elapsedRealtime());value.sleepAfterTrack=!sleepEndTrack.isEmpty();value.toneInfo=remote.active()?"远程播放的音效由设备端控制":!ready?(prefs.getBoolean("tone_enabled",false)?"均衡器已保存，等待本机播放":"均衡器未启用"):tone.status;value.qualitySwitching=qualityChange!=null;value.qualityIssue=qualityIssue;value.failedQuality=failedQuality;value.qualityIssueId=qualityIssueId;value.offlineOnly=offlineOnly();value.cacheHit=currentCached&&!sourceResolved;value.live=liveSource;value.requestedQuality=quality;value.qualityInfo=remote.active()?"远程设备控制音质":liveSource?"AAC 直播 · 原始编码"+(liveAacPlayback!=null&&liveAacPlayback.sampleRate()>0?" · "+(liveAacPlayback.sampleRate()/1000.0)+" kHz":""):AudioQuality.describe(audioInfo);if(value.offlineOnly)value.qualityInfo="离线缓存 · "+AudioQuality.label(quality)+"\n"+value.qualityInfo;value.player=player;value.ready=ready;value.loading=loading;value.playRequested=wanted;value.remote=remote.active();value.playing=remote.active()?remote.playing():ready&&player!=null&&safePlaying();value.position=position();value.duration=duration();value.seekTarget=seekTarget;value.index=index;value.volume=percent;value.shuffle=shuffle;value.repeat=repeat;value.error=error;value.errorId=errorId;value.generation=generation;value.stream=stream;value.headers=new HashMap<>(headers);if(index>=0&&index<queue.size()){value.uri=queue.get(index).optString("uri");value.title=queue.get(index).optString("title","歌曲");value.track=queue.get(index).optJSONObject("track");Uri uri=Uri.parse(value.uri);if("plugin".equals(uri.getScheme()))value.source=uri.getAuthority();}return value;}
    private boolean safePlaying(){try{return player.isPlaying();}catch(Exception ignored){return false;}}
    private int position(){
        try{
            int current=remote.active()?remote.position():ready&&player!=null?player.getCurrentPosition():initialPosition;
            if(current>0&&!liveSource)lastKnownPosition=current;
            return Math.max(0,current);
        }catch(RuntimeException failure){
            return liveSource?0:lastKnownPosition;
        }
    }
    private void keepRecoveryPosition(){
        if(liveSource){
            initialPosition=0;lastKnownPosition=0;
        }else{
            int current=position();
            initialPosition=current>0?current:lastKnownPosition;
        }
    }
    private int duration(){if(liveSource)return 0;try{return remote.active()?remote.duration():ready&&player!=null?player.getDuration():0;}catch(Exception ignored){return 0;}}
    private void resolve(int target,int position,boolean play){if(closed||target<0||target>=queue.size())return;requestedNext.remove(queue.get(target));if(shuffle)shuffleOrder.select(queue,queue.get(target));cancelQualitySwitch();qualityIssue="";long request=++generation;quality=AudioQuality.normalize(queue.get(target).optBoolean("cacheOnly")?queue.get(target).optString("cachedQuality"):prefs.getString("play_quality",quality));activeQuality=quality;remoteCompletion.reset();audioInfo=new JSONObject();codecAttempted=false;sourceResolved=false;Uri incoming=Uri.parse(queue.get(target).optString("uri"));if(!sleepEndTrack.isEmpty()&&!sleepEndTrack.equals(incoming.toString()))sleepEndTrack="";boolean sameRemote=!queue.get(target).optBoolean("cacheOnly")&&remote.active()&&"plugin".equals(incoming.getScheme())&&remote.source().equals(incoming.getAuthority());remote.clear(!sameRemote);releasePlayer();index=target;initialPosition=Math.max(0,position);lastKnownPosition=initialPosition;wanted=play;loading=true;ready=false;trackReported=false;qualityReload=false;currentCached=false;error="";resumeAfterFocus=false;stream="";streamKind="";headers.clear();session.setActive(true);session.setPlaybackToLocal(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());ensureForeground();publish();JSONObject item=queue.get(index);String original=item.optString("uri");Uri uri=Uri.parse(original);String name=item.optString("title","歌曲");File saved=cache.find(original,quality);if(saved!=null){audioInfo=cache.metadata(original,quality);prepare(request,Uri.fromFile(saved),new HashMap<>(),true);return;}
        if(item.optBoolean("cacheOnly")){fail("此音质的离线缓存已失效，请联网重新缓存，或在离线缓存中选择其他歌曲");return;}
        if(!"plugin".equals(uri.getScheme())){prepare(request,uri,new HashMap<>(),false);return;}
        PluginManager.PluginInfo selected=null;for(PluginManager.PluginInfo info:plugins.list())if(info.enabled&&info.id.equals(uri.getAuthority())){selected=info;break;}if(selected==null){fail("插件未启用，且歌曲尚未完整缓存");return;}final PluginManager.PluginInfo source=selected;
        if("remote".equals(source.playback)){abandonFocus();JSONArray ids=new JSONArray();int start=0;for(int i=0;i<queue.size();i++){Uri song=Uri.parse(queue.get(i).optString("uri"));if("plugin".equals(song.getScheme())&&source.id.equals(song.getAuthority())){if(i==index)start=ids.length();ids.put(song.getQueryParameter("id"));}}remoteVolume=new VolumeProvider(VolumeProvider.VOLUME_CONTROL_ABSOLUTE,100,percent){@Override public void onSetVolumeTo(int value){setVolume(value);}@Override public void onAdjustVolume(int direction){setVolume(percent+direction*5);}};session.setPlaybackToRemote(remoteVolume);remote.play(source.id,ids,start,initialPosition,(ok,raw)->{if(closed||request!=generation)return;if(!ok){fail(raw);return;}loading=false;ready=true;if(!wanted)remote.pause();publish();});return;}
        try{plugins.export(source.id,"stream",new JSONObject().put("id",uri.getQueryParameter("id")).put("quality",quality),(ok,raw)->{if(closed||request!=generation)return;if(!ok){fail(raw);return;}try{JSONObject result=new JSONObject(raw);audioInfo=AudioQuality.info(result);sourceResolved=true;streamKind=result.optString("type");if(streamKind.isEmpty())streamKind=result.optString("codec");String address=result.optString("url");if(!address.startsWith("https://")&&!address.startsWith("http://"))throw new IOException("插件未返回音频地址");HashMap<String,String> values=plugins.mediaHeaders(source.id,address,"audio",result.optJSONObject("headers"));
            probePlayback(request,address,values);
        }catch(Exception exception){fail(exception.getMessage());}});}catch(Exception exception){fail(exception.getMessage());}
    }

    private void probePlayback(long request,String address,HashMap<String,String> values){
        PluginMedia.PlaybackProbe probe=new PluginMedia.PlaybackProbe();
        playbackProbe=probe;
        mediaWorkers.execute(()->{
            try{
                String finalAddress;
                HashMap<String,String> finalHeaders;
                boolean live;
                try(PluginMedia.Connection connection=probe.open(address,values)){
                    finalAddress=connection.http.getURL().toString();
                    finalHeaders=new HashMap<>(connection.headers);
                    live=LiveAacPlayback.matches(connection.http);
                }
                main.post(()->{
                    if(!finishPlaybackProbe(request,probe))return;
                    liveSource=live;
                    if(live)initialPosition=0;
                    if(!live&&streamKind.equalsIgnoreCase("alac"))decode(request,Uri.parse(finalAddress),finalHeaders,false);
                    else prepare(request,Uri.parse(finalAddress),finalHeaders,false);
                });
            }catch(Exception error){
                main.post(()->{if(finishPlaybackProbe(request,probe))fail(error.getMessage());});
            }
        });
    }

    private boolean finishPlaybackProbe(long request,PluginMedia.PlaybackProbe probe){
        if(closed||request!=generation||playbackProbe!=probe)return false;
        playbackProbe=null;
        return true;
    }

    private void cancelPlaybackProbe(){
        if(playbackProbe==null)return;
        playbackProbe.cancel();
        playbackProbe=null;
    }
    private void prepare(long request,Uri address,HashMap<String,String> values,boolean cached){try{if(request!=generation||closed)return;stream=address.toString();currentCached=cached;headers=new HashMap<>(values);if(!PluginMedia.contains(headers,"User-Agent"))headers.put("User-Agent","MyGoMusic/5.11");cache.pin(cached?new File(address.getPath()):null);MediaPlayer created=new MediaPlayer();player=created;created.setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build());created.setWakeMode(getApplicationContext(),PowerManager.PARTIAL_WAKE_LOCK);if("http".equals(address.getScheme())||"https".equals(address.getScheme())){HashMap<String,String> playerHeaders=PluginMedia.progressiveHeaders(headers);playerHeaders.put("android-allow-cross-domain-redirect","0");Uri playable=address;if(!cached&&liveSource){liveAacPlayback=new LiveAacPlayback(address.toString(),headers);playable=Uri.parse(liveAacPlayback.address());playerHeaders.clear();}else if(!cached&&HlsPlayback.matches(address,streamKind)){String source=index>=0&&index<queue.size()?Uri.parse(queue.get(index).optString("uri")).getAuthority():"";hlsPlayback=new HlsPlayback(plugins,source==null?"":source,address.toString(),headers);playable=hlsPlayback.address;playerHeaders.clear();}created.setDataSource(this,playable,playerHeaders);}else created.setDataSource(this,address);
        created.setOnPreparedListener(mp->{
            if(closed||request!=generation||player!=mp)return;
            cancelPrepareTimeout();ready=true;loading=false;
            if(liveSource&&liveAacPlayback!=null)try{
                audioInfo.put("sourceCodec","aac").put("sourceSampleRate",liveAacPlayback.sampleRate());
            }catch(JSONException ignored){}
            if(cached||"file".equals(address.getScheme()))buffered=100;
            try{
                applyVolume();
                if(initialPosition>0&&!liveSource&&mp.getDuration()>0)requestNativeSeek(Math.min(initialPosition,mp.getDuration()-1));
                if(wanted&&requestFocus()){mp.start();applySavedSpeed(mp);}else wanted=false;
            }catch(IllegalStateException failure){fail("音频无法开始播放，请重试");return;}
            if(liveAacPlayback!=null)liveAacPlayback.setPaused(!wanted);
            if(safePlaying()){armClockGuard();recordAndCache();}
            publish();
        });
        attachPlaybackListeners(request,created,address,values,cached);prepareTimeout=()->{if(closed||request!=generation||player!=created||ready)return;String reason=transportFailure();if(!liveSource&&!codecAttempted&&!cached&&(HlsPlayback.matches(address,streamKind)||sourceResolved&&AudioDecodeJob.candidate(address,streamKind,-1010))&&reason.isEmpty())decode(request,address,values,false);else fail(reason.isEmpty()?"音频准备超时，请检查网络或切换音乐源后重试":"分段音频准备失败："+reason);};main.postDelayed(prepareTimeout,30000);created.prepareAsync();publish();
    }catch(Exception exception){fail(exception.getMessage()==null?"音频无法准备":exception.getMessage());}}
    private String transportFailure(){return liveAacPlayback!=null?liveAacPlayback.failure():hlsPlayback==null?"":hlsPlayback.failure();}
    private void cancelClockGuard(){if(clockGuard!=null){main.removeCallbacks(clockGuard);clockGuard=null;}}
    private boolean clockDecodeCandidate(){return liveSource||hlsPlayback!=null||sourceResolved&&!stream.isEmpty()&&AudioDecodeJob.candidate(Uri.parse(stream),streamKind,-1010);}
    private void armClockGuard(){
        cancelClockGuard();if(!ready||!wanted||codecAttempted||currentCached||!clockDecodeCandidate()||player==null)return;
        MediaPlayer watched=player;long request=generation,startedAt=SystemClock.elapsedRealtime();int started=position();clockGuard=()->checkClock(watched,request,started,startedAt);main.postDelayed(clockGuard,5000);
    }
    private void checkClock(MediaPlayer watched,long request,int started,long startedAt){
        clockGuard=null;if(closed||request!=generation||player!=watched||!ready||!wanted||codecAttempted||!clockDecodeCandidate()||position()>started+100)return;
        String reason=transportFailure();if(!reason.isEmpty()){fail("分段音频没有开始播放："+reason);return;}
        if(AudioDecodeJob.hasAudio(watched)&&SystemClock.elapsedRealtime()-startedAt<30000){clockGuard=()->checkClock(watched,request,started,startedAt);main.postDelayed(clockGuard,5000);return;}
        if(liveSource){fail("直播音频未开始播放，请重新连接");return;}decode(request,Uri.parse(stream),new HashMap<>(headers),false);
    }
    private void attachPlaybackListeners(long request,MediaPlayer created,Uri address,HashMap<String,String> values,boolean cached){
        created.setOnSeekCompleteListener(mp->{
            if(closed||request!=generation||player!=mp||seekingTo<0)return;
            int completed=seekingTo;
            seekingTo=-1;
            if(seekTarget!=completed){
                try{requestNativeSeek(seekTarget);}
                catch(IllegalStateException failure){fail("音频跳转失败，请重试");}
            }else{
                seekTarget=-1;
                armClockGuard();
                publish();
            }
        });
        created.setOnBufferingUpdateListener((mp,percent)->{if(request!=generation||closed||player!=mp)return;int next=cached||"file".equals(address.getScheme())?100:Math.max(0,Math.min(100,percent));if(buffered!=next){buffered=next;publish();}});
        created.setOnInfoListener((mp,what,extra)->{if(request!=generation||closed||player!=mp)return false;if(what==MediaPlayer.MEDIA_INFO_BUFFERING_START||what==MediaPlayer.MEDIA_INFO_BUFFERING_END){buffering=what==MediaPlayer.MEDIA_INFO_BUFFERING_START;publish();}return false;});
        created.setOnCompletionListener(mp->{if(request!=generation||closed||player!=mp||!wanted)return;if(finishSleepTrack())return;if(repeat)resolve(index,0,true);else next();});
        created.setOnErrorListener((mp,what,extra)->{if(request!=generation||closed||player!=mp)return true;String reason=transportFailure();if(!liveSource&&reason.isEmpty()&&!codecAttempted&&AudioDecodeJob.candidate(address,streamKind,extra)){decode(request,address,values,cached);return true;}if(cached&&index>=0&&index<queue.size())cache.remove(queue.get(index).optString("uri"),activeQuality);fail(cached?"缓存音频无法播放，已清理，请重新播放":reason.isEmpty()?"音频播放失败："+what+" / "+extra:"分段音频播放失败："+reason);return true;});
    }
    private void decode(long request,Uri address,Map<String,String> values,boolean wasCached){
        if(codecAttempted||request!=generation||closed)return;codecAttempted=true;keepRecoveryPosition();releasePlayer();loading=true;error="";publish();String original=queue.get(index).optString("uri"),title=queue.get(index).optString("title","歌曲"),selectedQuality=activeQuality,decodeKind=streamKind;JSONObject metadata=AudioQuality.info(audioInfo);long epoch=cache.epoch();
        mediaWorkers.execute(()->{File converted=null;try{NativeAudio.Check check=()->{if(closed||request!=generation||Thread.currentThread().isInterrupted())throw new IOException("音频解码已取消");};converted=HlsPlayback.matches(address,decodeKind)?AudioDecodeJob.decodeHls(getApplicationContext(),plugins,Uri.parse(original).getAuthority(),address,values,check):AudioDecodeJob.decode(getApplicationContext(),address,values,check);File cached=null;if(prefs.getBoolean("auto_cache",true))try{cached=cache.importFile(original,title,selectedQuality,metadata,converted,epoch);}catch(Exception error){prefs.edit().putString("cache_status",error.getMessage()).apply();}final File result=converted,stored=cached;
            main.post(()->{if(closed||request!=generation){result.delete();return;}if(stored!=null){result.delete();prepare(request,Uri.fromFile(stored),new HashMap<>(),true);}else{decodedFile=result;prepare(request,Uri.fromFile(result),new HashMap<>(),false);}});
        }catch(Exception error){if(converted!=null)converted.delete();main.post(()->{if(!closed&&request==generation){if(wasCached)cache.remove(original,selectedQuality);fail(error.getMessage());}});}});
    }
    private void recordAndCache(){refillRadio();if(trackReported||index<0||index>=queue.size())return;trackReported=true;String original=queue.get(index).optString("uri");ArrayList<String> recent=new ArrayList<>();String old=prefs.getString("recent","");if(!old.isEmpty())recent.addAll(Arrays.asList(old.split("\n")));recent.remove(original);recent.add(0,original);while(recent.size()>30)recent.remove(recent.size()-1);prefs.edit().putString("recent",String.join("\n",recent)).apply();Uri uri=Uri.parse(original);if((currentCached&&!sourceResolved)||!"plugin".equals(uri.getScheme()))return;if(!qualityReload)try{plugins.export(uri.getAuthority(),"played",new JSONObject().put("id",uri.getQueryParameter("id")),(ok,raw)->{});}catch(Exception ignored){}if(!liveSource&&!currentCached&&prefs.getBoolean("auto_cache",true)&&hasHttpStream())storeCurrentStream((ok,message)->{});}

    void cacheCurrentSong(AudioCache.Callback callback){
        if(closed||index<0||index>=queue.size()||!ready){callback.done(false,"请先打开一首在线歌曲，等待音频就绪");return;}
        Uri source=Uri.parse(queue.get(index).optString("uri"));
        String selectedQuality=activeQuality;
        boolean saveLyrics=!offlineOnly()&&"plugin".equals(source.getScheme());
        AudioCache.Callback done=(ok,message)->{
            if(ok&&saveLyrics){
                AudioCache.Entry saved=cache.entry(source.toString(),selectedQuality);
                if(saved!=null)main.post(()->cacheSongLyrics(saved,source));
            }
            callback.done(ok,message);
        };
        if(currentCached){done.done(true,"已有缓存");return;}
        if(liveSource){callback.done(false,"直播音频无法保存为完整离线歌曲");return;}
        if(remote.active()||!"plugin".equals(source.getScheme())||
            !(hasHttpStream()||sourceResolved&&decodedFile!=null)){
            callback.done(false,"当前播放的音频不支持离线缓存");return;
        }
        storeCurrentStream(done);
    }
    private void cacheSongLyrics(AudioCache.Entry entry,Uri source){
        String id=source.getQueryParameter("id"),provider=source.getAuthority();
        if(closed||id==null||id.isEmpty()||provider==null||provider.isEmpty()
            ||cache.entry(entry.track,entry.quality)!=entry||cache.hasLyrics(entry)||!pendingCacheLyrics.add(entry))return;
        plugins.lyrics(provider,id,(ok,raw)->{
            if(!ok||closed){pendingCacheLyrics.remove(entry);return;}
            mediaWorkers.execute(()->{
                try{cache.saveLyrics(entry,raw);}
                catch(IOException|JSONException ignored){}
                finally{main.post(()->pendingCacheLyrics.remove(entry));}
            });
        });
    }
    private boolean hasHttpStream(){return stream.startsWith("https://")||stream.startsWith("http://");}
    private void storeCurrentStream(AudioCache.Callback callback){
        JSONObject item=queue.get(index);
        String track=item.optString("uri"),title=item.optString("title","歌曲");
        AudioCache.Callback done=(ok,message)->{
            prefs.edit().putString("cache_status",message).apply();
            callback.done(ok,message);
        };
        if(decodedFile!=null)cache.storeDecoded(track,title,activeQuality,audioInfo,decodedFile,done);
        else if(HlsPlayback.matches(Uri.parse(stream),streamKind))cache.storeHls(track,title,activeQuality,stream,headers,audioInfo,done);
        else cache.store(track,title,activeQuality,stream,headers,audioInfo,done);
    }
    private void clearRadio(){radioRevision++;radioSource="";radioId="";radioFailure="";radioFetching=false;radioWaiting=false;}
    private void selectRadio(int start){clearRadio();if(start<0||start>=queue.size())return;JSONObject item=queue.get(start);String station=item.optString("stationId");Uri uri=Uri.parse(item.optString("uri"));if(!station.isEmpty()&&"plugin".equals(uri.getScheme())){radioId=station;radioSource=uri.getAuthority();}}
    private void refillRadio(){
        if(closed||radioId.isEmpty()||radioFetching||!radioFailure.isEmpty()||!radioWaiting&&queue.size()-index>3)return;
        radioFetching=true;long ticket=radioRevision;String source=radioSource,station=radioId;
        plugins.export(source,"stationNext",SourceBrowser.arg("id",station),(ok,raw)->{
            if(closed||ticket!=radioRevision)return;radioFetching=false;
            try{if(!ok)throw new IOException(raw);JSONArray tracks=new JSONArray(raw);HashSet<String> seen=new HashSet<>();for(int i=Math.max(0,queue.size()-50);i<queue.size();i++)seen.add(queue.get(i).optString("uri"));int added=0;
                for(int i=0;i<tracks.length()&&added<100;i++){JSONObject track=tracks.optJSONObject(i);if(track==null||track.optString("id").isEmpty()||track.optBoolean("unavailable"))continue;String uri=new Uri.Builder().scheme("plugin").authority(source).appendQueryParameter("id",track.getString("id")).build().toString();if(!seen.add(uri))continue;track.put("_stationId",station);queue.add(new JSONObject().put("uri",uri).put("title",SourceBrowser.trackName(track)).put("track",track).put("stationId",station));added++;}
                if(added>0)queueRevision++;if(added==0)throw new IOException("电台没有返回新歌曲，请稍后重试");while(queue.size()>500&&index>50){queue.remove(0);index--;}
                if(radioWaiting){radioWaiting=false;resolve(index+1,0,wanted);}else publish();
            }catch(Exception error){radioFailure=error.getMessage()==null?"电台加载失败":error.getMessage();if(radioWaiting){String failure=radioFailure;radioFailure="";fail(failure);}}
        });
    }
    void enqueue(JSONObject value,boolean next)throws Exception{
        if(offlineOnly()&&!value.optBoolean("cacheOnly"))throw new IOException("离线队列仅支持已缓存歌曲，请从离线缓存选择，或重新开始在线播放");
        if(queue.size()>=500)throw new IOException("播放队列已达到 500 首，请先移除部分歌曲");String uri=value.optString("uri");if(uri.isEmpty())throw new IOException("歌曲缺少地址");clearRadio();queueRevision++;JSONObject item=new JSONObject(value.toString());if(queue.isEmpty()){queue.add(item);index=0;initialPosition=0;}else queue.add(next?Math.max(0,index+1):queue.size(),item);if(next)requestedNext.add(item);publish();
    }
    void moveQueue(int from,int to){if(from<0||to<0||from>=queue.size()||to>=queue.size()||from==to)return;clearRadio();queueRevision++;JSONObject current=index>=0?queue.get(index):null;JSONObject moving=queue.remove(from);queue.add(to,moving);index=queue.indexOf(current);if(remote.active())resolve(index,position(),wanted);else publish();}
    void removeQueue(int at){
        if(at<0||at>=queue.size())return;
        if(queue.size()==1){clearQueue();return;}
        clearRadio();
        queueRevision++;
        boolean selected=at==index;
        requestedNext.remove(queue.remove(at));
        if(at<index)index--;
        if(selected)resolve(Math.min(at,queue.size()-1),0,wanted);
        else if(remote.active())resolve(index,position(),wanted);
        else publish();
    }
    void removeOfflineCacheEntry(String track,String quality){
        for(int i=queue.size()-1;i>=0;i--){
            JSONObject item=queue.get(i);
            if(item.optBoolean("cacheOnly")&&track.equals(item.optString("uri"))&&quality.equals(item.optString("cachedQuality")))removeQueue(i);
        }
    }
    void clearQueue(){
        if(closed)return;
        queueRevision++;
        queue.clear();
        requestedNext.clear();
        shuffleOrder.reset(queue,null);
        index=-1;
        initialPosition=0;
        lastKnownPosition=0;
        error="";
        failedQuality="";
        stream="";
        streamKind="";
        headers.clear();
        currentCached=false;
        audioInfo=new JSONObject();
        prefs.edit().remove("last_uri").remove("last_pos").remove("last_offline")
            .remove("last_cache_quality").apply();
        stopSession();
    }
    void pause(){remoteCompletion.pause();pauseInternal(true);}
    private void pauseInternal(boolean clearResume){if(closed)return;if(liveSource){livePausedAt=SystemClock.elapsedRealtime();if(liveAacPlayback!=null)liveAacPlayback.setPaused(true);}if(clearResume)resumeAfterFocus=false;wanted=false;if(remote.active())remote.pause();else if(ready&&player!=null)try{player.pause();}catch(Exception ignored){}if(clearResume&&!remote.active())abandonFocus();publish();}
    // Retry the failed session in place. A login callback may outlive a skip, stop or replacement queue.
    boolean retryFailed(Snapshot failed){
        if(closed||failed==null||failed.error.isEmpty()||error.isEmpty()||generation!=failed.generation||errorId!=failed.errorId||index!=failed.index||index<0||index>=queue.size()||!queue.get(index).optString("uri").equals(failed.uri))return false;
        if(radioWaiting){error="";resume();}else retryCurrent(failed.position);
        return true;
    }
    private void retryCurrent(int position){
        boolean acknowledged=trackReported||qualityReload;
        resolve(index,position,true);
        qualityReload=acknowledged;
    }
    void resume(){if(closed)return;if(liveSource&&livePausedAt>0&&SystemClock.elapsedRealtime()-livePausedAt>45000){boolean acknowledged=trackReported;resolve(index,0,true);qualityReload=acknowledged;return;}livePausedAt=0;if(liveAacPlayback!=null)liveAacPlayback.setPaused(false);remoteCompletion.resume();if(radioWaiting){radioFailure="";wanted=true;refillRadio();return;}resumeAfterFocus=false;if(index<0||queue.isEmpty())return;wanted=true;ensureForeground();session.setActive(true);if(remote.active()){remote.resume();publish();}else if(ready&&player!=null){if(requestFocus()){
            try{applyVolume();player.start();applySavedSpeed(player);}
            catch(IllegalStateException failure){fail("音频无法继续播放，请重试");return;}
            armClockGuard();recordAndCache();publish();
        }else{wanted=false;publish();}}else if(!loading){
            if(error.isEmpty())resolve(index,initialPosition,true);else retryCurrent(initialPosition);
        }else publish();}
    boolean setSpeed(float value){if(remote.active())return false;value=Math.max(.5f,Math.min(2,value));float old=speed;speed=value;if(ready&&player!=null&&safePlaying()&&!applySpeed(player)){speed=old;applySpeed(player);return false;}prefs.edit().putFloat("play_speed",speed).apply();publish();return true;}
    private boolean applySpeed(MediaPlayer target){if(speedTarget!=target){speedTarget=target;appliedSpeed=1;}if(Math.abs(speed-appliedSpeed)<.001f)return true;try{target.setPlaybackParams(new PlaybackParams().allowDefaults().setSpeed(speed).setPitch(1));appliedSpeed=speed;return true;}catch(Exception error){return false;}}
    private void applySavedSpeed(MediaPlayer target){if(!applySpeed(target)){speed=1;prefs.edit().putFloat("play_speed",1).apply();applySpeed(target);}}
    private boolean offlineOnly(){return index>=0&&index<queue.size()&&queue.get(index).optBoolean("cacheOnly");}
    // A quality-error window and its login callback belong to exactly one failed replacement.
    boolean retryQuality(Snapshot failed){
        if(closed||failed==null||failed.qualityIssue.isEmpty()||qualityIssue.isEmpty()||qualityChange!=null||generation!=failed.generation||qualityIssueId!=failed.qualityIssueId||index<0||index>=queue.size()||!queue.get(index).optString("uri").equals(failed.uri))return false;
        return changeQuality(failed.failedQuality);
    }
    boolean changeQuality(String selected){
        if(offlineOnly()){prefs.edit().putString("play_quality",AudioQuality.normalize(selected)).apply();publish();return false;}
        if(closed)return false;String next=AudioQuality.normalize(selected);boolean changed=!next.equals(quality);if(!changed)return false;
        cancelQualitySwitch();qualityIssue="";prefs.edit().putString("play_quality",next).apply();quality=next;
        if(index<0||index>=queue.size()||remote.active()||!"plugin".equals(Uri.parse(queue.get(index).optString("uri")).getScheme())){publish();return false;}
        if(ready&&player!=null){
            if(next.equals(activeQuality)){publish();return false;}
            AudioQualitySwitch change=new AudioQualitySwitch(this,plugins,cache,mediaWorkers,next,generation,new AudioQualitySwitch.Listener(){
                public void prepared(AudioQualitySwitch change){alignQualitySwitch(change);}
                public void failed(AudioQualitySwitch change,String message){if(!currentQualitySwitch(change))return;failedQuality=change.quality;cancelQualitySwitch();quality=activeQuality;prefs.edit().putString("play_quality",quality).apply();qualityIssue=message;qualityIssueId++;publish();}
            });
            qualityChange=change;publish();change.start(queue.get(index).optString("uri"),queue.get(index).optString("title","歌曲"));return true;
        }
        int at=position();boolean play=wanted,acknowledged=trackReported||qualityReload;resolve(index,at,play);qualityReload=acknowledged;return true;
    }
    private boolean currentQualitySwitch(AudioQualitySwitch change){return !closed&&qualityChange==change&&!change.closed&&generation==change.generation;}
    private void cancelQualitySwitch(){if(qualityChange!=null){AudioQualitySwitch old=qualityChange;qualityChange=null;old.close();}}
    private void alignQualitySwitch(AudioQualitySwitch change){
        if(!currentQualitySwitch(change))return;
        try{
            int target=Math.min(seekTarget>=0?seekTarget:position(),Math.max(0,change.player.getDuration()-1));long revision=seekRevision;
            if(target==0){adoptQualitySwitch(change);return;}
            change.player.setOnSeekCompleteListener(mp->{if(!currentQualitySwitch(change))return;if(revision!=seekRevision)alignQualitySwitch(change);else adoptQualitySwitch(change);});
            change.player.seekTo(target);
        }catch(Exception error){change.listener.failed(change,error.getMessage());}
    }
    private void adoptQualitySwitch(AudioQualitySwitch change){
        if(!currentQualitySwitch(change))return;
        boolean play=wanted,acknowledged=trackReported||qualityReload;MediaPlayer replacement=change.player;int aligned;
        try{aligned=replacement.getCurrentPosition();replacement.setVolume(0,0);play=play&&requestFocus();if(play){replacement.start();applySavedSpeed(replacement);}}catch(Exception error){change.listener.failed(change,error.getMessage());return;}
        replacement.setOnPreparedListener(null);replacement.setOnSeekCompleteListener(null);
        releasePlayer();player=replacement;hlsPlayback=change.hlsPlayback;change.hlsPlayback=null;liveAacPlayback=change.liveAacPlayback;change.liveAacPlayback=null;liveSource=change.liveSource;livePausedAt=liveSource&&!play?SystemClock.elapsedRealtime():0;if(liveAacPlayback!=null)liveAacPlayback.setPaused(!play);decodedFile=change.temporary;audioInfo=change.info;streamKind=change.kind;stream=change.address.toString();headers=new HashMap<>(change.headers);currentCached=change.cached;sourceResolved=change.sourceResolved;codecAttempted=change.decoded;
        buffered=change.cached||"file".equals(change.address.getScheme())?100:change.buffered;buffering=false;activeQuality=change.quality;quality=activeQuality;initialPosition=aligned;wanted=play;ready=true;loading=false;trackReported=false;qualityReload=acknowledged;qualityChange=null;
        cache.pin(currentCached?new File(change.address.getPath()):null);change.transferred();long request=++generation;attachPlaybackListeners(request,replacement,Uri.parse(stream),headers,currentCached);applyVolume();
        if(safePlaying()){armClockGuard();recordAndCache();}publish();
    }
    // MediaPlayer seeks asynchronously. Keep one active request and the latest desired position.
    private void requestNativeSeek(int target){
        seekTarget=target;
        if(seekingTo>=0)return;
        player.seekTo(target);
        seekingTo=target;
    }
    void seek(int position){
        int length=duration();
        if(closed||!ready||liveSource||length<=0)return;
        int target=Math.max(0,Math.min(position,length-1));
        if(remote.active())remote.seek(target);
        else if(player!=null){
            try{requestNativeSeek(target);}
            catch(IllegalStateException failure){fail("音频跳转失败，请重试");return;}
        }else return;
        AudioAnalysis.reset();seekRevision++;remoteCompletion.resume();initialPosition=target;lastKnownPosition=target;
        armClockGuard();publish();
    }
    void setVolume(int value){percent=Math.max(0,Math.min(100,value));if(remote.active())remote.volume(percent);else applyVolume();publish();}
    void setModes(boolean shuffled,boolean repeated){if(shuffle!=shuffled)shuffleOrder.reset(queue,index>=0&&index<queue.size()?queue.get(index):null);shuffle=shuffled;repeat=repeated;prefs.edit().putBoolean("shuffle",shuffle).putBoolean("repeat",repeat).apply();publish();}
    void toggle(){if(snapshot().pauseAction())pause();else resume();}
    JSONArray queueSnapshot(){JSONArray copy=new JSONArray();for(JSONObject item:queue)try{copy.put(new JSONObject(item.toString()));}catch(JSONException ignored){}return copy;}
    void playQueueIndex(int target){if(!closed&&target>=0&&target<queue.size())resolve(target,0,true);}
    void next(){if(closed)return;if(queue.isEmpty())return;requestedNext.retainAll(queue);if(!requestedNext.isEmpty()){JSONObject selected=requestedNext.remove(requestedNext.size()-1);resolve(queue.indexOf(selected),0,true);return;}if(!radioId.isEmpty()&&index+1>=queue.size()){radioWaiting=true;loading=true;wanted=true;publish();if(!radioFailure.isEmpty()){String failure=radioFailure;radioFailure="";fail(failure);}else refillRadio();return;}JSONObject selected=shuffle?shuffleOrder.next(queue):null;resolve(shuffle?queue.indexOf(selected):(index+1)%queue.size(),0,true);}
    void previous(){if(closed)return;if(queue.isEmpty())return;JSONObject selected=shuffle?shuffleOrder.previous(queue):null;resolve(shuffle?queue.indexOf(selected):index<=0?queue.size()-1:index-1,0,true);}
    void stopPlayback(){
        if(closed)return;
        initialPosition=position();
        persist(snapshot());
        stopSession();
    }
    private void stopSession(){
        clearSleepTimer();
        cancelQualitySwitch();
        qualityIssue="";
        remoteCompletion.reset();
        clearRadio();
        ++generation;
        wanted=false;
        loading=false;
        resumeAfterFocus=false;
        remote.clear(true);
        releasePlayer();
        cache.pin(null);
        abandonFocus();
        session.setActive(false);
        foreground=false;
        stopForeground(true);
        publish();
        session.release();
        createSession();
        stopSelf();
    }
    void setSleepTimer(long millis,boolean afterTrack){clearSleepTimer();if(afterTrack&&index>=0&&index<queue.size())sleepEndTrack=queue.get(index).optString("uri");else if(millis>0){long delay=Math.min(12*60*60*1000L,millis);sleepDeadline=SystemClock.elapsedRealtime()+delay;main.postDelayed(sleepTask,delay);}publish();}
    private void clearSleepTimer(){main.removeCallbacks(sleepTask);sleepDeadline=0;sleepEndTrack="";}
    private void checkSleepTimer(){if(closed||sleepDeadline==0)return;long left=sleepDeadline-SystemClock.elapsedRealtime();if(left>0){main.postDelayed(sleepTask,left);return;}clearSleepTimer();pause();}
    private boolean finishSleepTrack(){if(sleepEndTrack.isEmpty()||index<0||index>=queue.size()||!sleepEndTrack.equals(queue.get(index).optString("uri")))return false;clearSleepTimer();pause();return true;}
    private boolean requestFocus(){if(Build.VERSION.SDK_INT>=26){if(focusRequest==null)focusRequest=new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()).setOnAudioFocusChangeListener(focusListener,main).build();return audio.requestAudioFocus(focusRequest)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;}return audio.requestAudioFocus(focusListener,AudioManager.STREAM_MUSIC,AudioManager.AUDIOFOCUS_GAIN)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED;}
    private void abandonFocus(){ducked=false;if(Build.VERSION.SDK_INT>=26&&focusRequest!=null)audio.abandonAudioFocusRequest(focusRequest);else audio.abandonAudioFocus(focusListener);}
    void refreshVolume(){applyVolume();publish();}
    private void applyVolume(){if(ready&&player!=null)loudness.apply(player,percent,ducked,prefs.getBoolean("normalize",true),audioInfo,tone.apply(player,prefs));}
    private void cancelPrepareTimeout(){if(prepareTimeout!=null){main.removeCallbacks(prepareTimeout);prepareTimeout=null;}}
    private void releasePlayer(){seekingTo=-1;seekTarget=-1;cancelPlaybackProbe();AudioAnalysis.reset();speedTarget=null;appliedSpeed=1;buffering=false;buffered=0;cancelClockGuard();cancelPrepareTimeout();if(hlsPlayback!=null){hlsPlayback.close();hlsPlayback=null;}if(liveAacPlayback!=null){liveAacPlayback.close();liveAacPlayback=null;}liveSource=false;livePausedAt=0;ready=false;tone.close();loudness.close();if(decodedFile!=null){decodedFile.delete();decodedFile=null;}if(player!=null){player.setOnPreparedListener(null);player.setOnCompletionListener(null);player.setOnSeekCompleteListener(null);player.setOnErrorListener(null);player.setOnBufferingUpdateListener(null);player.setOnInfoListener(null);player.release();player=null;}}
    private void fail(String message){if(closed)return;keepRecoveryPosition();clearSleepTimer();cancelQualitySwitch();qualityIssue="";error=message==null||message.isEmpty()?"播放失败":message;errorId++;wanted=false;loading=false;resumeAfterFocus=false;remote.clear(true);releasePlayer();cache.pin(null);abandonFocus();publish();}
    private void persist(Snapshot state){if(!state.uri.isEmpty())prefs.edit().putString("last_uri",state.uri).putInt("last_pos",state.position).putBoolean("last_offline",state.offlineOnly).putString("last_cache_quality",state.offlineOnly?quality:"").apply();}
    private void publish(){
        if(closed)return;
        Snapshot value=snapshot();AudioAnalysis.transport(value.playing&&!value.buffering&&value.volume>0,value.remote);
        persist(value);updateMediaState(value);if(foreground)notifyPlayback(value);
        for(Iterator<WeakReference<Listener>> iterator=listeners.iterator();iterator.hasNext();){
            Listener listener=iterator.next().get();
            if(listener==null)iterator.remove();else listener.changed(value);
        }
    }
    private void updateMediaState(Snapshot value){
        int state;
        if(!value.error.isEmpty())state=PlaybackState.STATE_ERROR;
        else if(value.playRequested&&(value.loading||value.buffering))state=PlaybackState.STATE_BUFFERING;
        else if(value.playing)state=PlaybackState.STATE_PLAYING;
        else if(value.ready||value.loading)state=PlaybackState.STATE_PAUSED;
        else state=PlaybackState.STATE_STOPPED;
        long actions=0;
        if(value.queueSize>0){
            actions=PlaybackState.ACTION_PLAY|PlaybackState.ACTION_PAUSE|PlaybackState.ACTION_PLAY_PAUSE|PlaybackState.ACTION_STOP;
            if(value.queueSize>1||!radioId.isEmpty())actions|=PlaybackState.ACTION_SKIP_TO_NEXT;
            if(value.queueSize>1)actions|=PlaybackState.ACTION_SKIP_TO_PREVIOUS;
            if(value.seekable())actions|=PlaybackState.ACTION_SEEK_TO;
        }
        PlaybackState.Builder playback=new PlaybackState.Builder().setActions(actions)
            .setState(state,value.duration>0?value.position:PlaybackState.PLAYBACK_POSITION_UNKNOWN,
                state==PlaybackState.STATE_PLAYING?value.speed:0f,SystemClock.elapsedRealtime())
            .setBufferedPosition(value.duration>0?(long)value.duration*Math.max(0,Math.min(100,value.buffered))/100L:0);
        if(!value.error.isEmpty())playback.setErrorMessage(value.error);
        session.setPlaybackState(playback.build());
        MediaMetadata.Builder metadata=new MediaMetadata.Builder().putString(MediaMetadata.METADATA_KEY_TITLE,mediaTitle(value))
            .putString(MediaMetadata.METADATA_KEY_MEDIA_ID,value.uri).putString(MediaMetadata.METADATA_KEY_ARTIST,value.artist());
        JSONObject album=value.track==null?null:value.track.optJSONObject("album");
        if(album!=null)metadata.putString(MediaMetadata.METADATA_KEY_ALBUM,album.optString("name"));
        if(value.duration>0)metadata.putLong(MediaMetadata.METADATA_KEY_DURATION,value.duration);
        MediaMetadata info=metadata.build();
        if(!info.equals(publishedMetadata)){publishedMetadata=info;session.setMetadata(info);}
    }
    static String sleepLabel(Snapshot value){if(value.sleepAfterTrack)return "本曲结束暂停";if(value.sleepRemaining<=0)return "";long seconds=(value.sleepRemaining+999)/1000;return String.format(java.util.Locale.CHINA,"定时 %02d:%02d",seconds/60,seconds%60);}
    private PendingIntent action(String action,int request){return PendingIntent.getService(this,request,new Intent(this,PlaybackService.class).setAction(action).setData(Uri.parse("mygo-playback://controls/"+sessionId+"/"+action)).putExtra("sessionId",sessionId),PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);}
    private PendingIntent playerActivity(){
        Intent intent=new Intent(this,MainActivity.class).setAction(ACTION_OPEN_PLAYER)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP|Intent.FLAG_ACTIVITY_CLEAR_TOP);
        return PendingIntent.getActivity(this,0,intent,PendingIntent.FLAG_IMMUTABLE|PendingIntent.FLAG_UPDATE_CURRENT);
    }
    private static String mediaTitle(Snapshot state){return state.title.isEmpty()?"MyGo Music":state.title;}
    private static String notificationText(Snapshot state){
        String status=!state.error.isEmpty()?state.error:state.transportStatus();
        if(status.isEmpty())status=state.playing?"正在播放":"已暂停";
        String artist=state.artist(),timer=sleepLabel(state);
        return (artist.isEmpty()?"":artist+" · ")+status+(timer.isEmpty()?"":" · "+timer);
    }
    private Notification notification(Snapshot value){
        notificationTitle=mediaTitle(value);notificationText=notificationText(value);
        notificationPause=value.pauseAction();notificationOngoing=value.playing||value.loading&&value.playRequested;
        Notification.Builder builder=Build.VERSION.SDK_INT>=26?new Notification.Builder(this,"mygo-playback"):new Notification.Builder(this);
        builder.setContentTitle(notificationTitle).setContentText(notificationText).setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(playerActivity()).setColor(Color.rgb(147,88,190)).setVisibility(Notification.VISIBILITY_PUBLIC)
            .setCategory(Notification.CATEGORY_TRANSPORT).setShowWhen(false).setOngoing(notificationOngoing)
            .setOnlyAlertOnce(true).setDeleteIntent(action(ACTION_STOP,14));
        builder.addAction(new Notification.Action.Builder(R.drawable.player_skip_back,"上一首",action(ACTION_PREVIOUS,10)).build());
        builder.addAction(new Notification.Action.Builder(notificationPause?R.drawable.player_pause:R.drawable.player_play,
            notificationPause?"暂停":"继续",action(notificationPause?ACTION_PAUSE:ACTION_RESUME,11)).build());
        builder.addAction(new Notification.Action.Builder(R.drawable.player_skip_forward,"下一首",action(ACTION_NEXT,12)).build());
        builder.addAction(new Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"停止",action(ACTION_STOP,13)).build());
        builder.setStyle(new Notification.MediaStyle().setMediaSession(session.getSessionToken()).setShowActionsInCompactView(0,1,2));
        return builder.build();
    }
    private void notifyPlayback(Snapshot value){
        if(!mediaTitle(value).equals(notificationTitle)||!notificationText(value).equals(notificationText)
            ||notificationPause!=value.pauseAction()||notificationOngoing!=(value.playing||value.loading&&value.playRequested))
            getSystemService(NotificationManager.class).notify(notificationId,notification(value));
    }
    private void ensureForeground(){
        if(!foreground){foreground=true;session.setActive(true);startForeground(notificationId,notification(snapshot()));}
    }
    @Override public void onDestroy(){closed=true;cancelQualitySwitch();clearRadio();main.removeCallbacksAndMessages(null);try{unregisterReceiver(noisy);}catch(Exception ignored){}remote.close();releasePlayer();cache.pin(null);abandonFocus();plugins.close();mediaWorkers.shutdownNow();session.release();listeners.clear();super.onDestroy();}
}
