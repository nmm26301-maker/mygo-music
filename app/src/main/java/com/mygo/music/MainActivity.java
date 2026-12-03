package com.mygo.music;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.graphics.Color;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.provider.OpenableColumns;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import android.text.*;
import java.util.*;
import java.net.*;
import java.io.*;
import org.json.*;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;
import java.util.concurrent.*;
import java.util.regex.*;

public class MainActivity extends Activity {
    private static final int PICK_AUDIO = 1001, PICK_LRC = 1003, PICK_PLUGIN = 1004, EXPORT_DATA = 2001, IMPORT_DATA = 2002, SAVE_LOGIN_QR=3001, PICK_PLAYER_BACKGROUND=3002;
    private Bitmap pendingLoginQr;private Runnable pendingLoginQrSaved;
    private final ArrayList<Uri> tracks = new ArrayList<>();
    private final ArrayList<String> names = new ArrayList<>();
    private ArrayAdapter<String> adapter;
    private MediaPlayer player;
    private boolean playerReady=false;
    private int pendingTrack=-1;
    private TextView nowPlaying, headingView;
    private ImageView coverArt;
    private SeekBar volume;
    private MiniPlayerProgress miniProgress;
    private Button playButton, shuffleButton, repeatButton, lyricsButton, likeButton,landscapeAccount;
    private final HashSet<String> liked = new HashSet<>();
    private final HashSet<String> likePending=new HashSet<>();
    private final LinkedHashMap<String, HashSet<String>> playlists = new LinkedHashMap<>();
    private final HashMap<String,String> covers = new HashMap<>();
    private final HashMap<String,String> pluginTrackRefs = new HashMap<>();
    private final HashMap<String,String> localLyrics = new HashMap<>();
    private LyricsStageDialog lyricsStage;private NowPlayingDialog nowPlayingDialog;private ThemedPlayerDialog themedPlayer;private String pendingBackgroundTheme="legacy";
    private AlertDialog playbackQueueDialog;
    private ThemeQueueView playbackQueueView;
    private String coverRequest="";
    private int lyricsRequest,playerLyricsRequest;
    private Future<?> playerLyricsFetch;
    private final ExecutorService playerLyricsNetwork=Executors.newFixedThreadPool(2);
    private final ExecutorService backgroundExecutor=Executors.newSingleThreadExecutor();
    private String pendingLyricUri;
    private final ExecutorService lyricsExecutor=Executors.newSingleThreadExecutor();
    private final ArrayList<String> recentUris = new ArrayList<>();
    private final LinkedHashMap<String, ArrayList<String>> comments = new LinkedHashMap<>();
    private int current = -1;
    private int resumeIndex = -1, resumePosition = 0;
    private boolean shuffle = false, repeat = false;
    private final Handler handler = new Handler();
    private final Random random = new Random();
    private SharedPreferences prefs;
    private PluginManager pluginManager;
    private PlaybackService playbackService;
    private boolean playbackBound,playerUiResumed,openPlayerPending;
    private PlaybackService.Snapshot playbackSnapshot;
    private long lastPlaybackError,lastStartedGeneration=-1;
    private final PlaybackService.Listener playbackListener=this::onPlaybackChanged;
    private final ServiceConnection playbackConnection=new ServiceConnection(){public void onServiceConnected(ComponentName name,android.os.IBinder binder){playbackService=((PlaybackService.Binder)binder).getService();playbackService.addListener(playbackListener);}public void onServiceDisconnected(ComponentName name){playbackService=null;playbackSnapshot=null;player=null;playerReady=false;}};
    private AudioCache audioCache;
    private AudioManager audioManager;
    private LinearLayout landscapeGrid,landscapeShortcuts;
    private ScrollView sourceScroll;
    private LocalMusicGrid localMusicGrid;
    private SourceBrowser sourceBrowser;
    private String searchKind="tracks";
    private SourceSuggestions sourceSuggestions;
    private final HashMap<String,JSONObject> trackMetadata=new HashMap<>();
    private String landscapeSource="";
    private Uri playingUri;
    private HashMap<String,String> playingHeaders=new HashMap<>();

    private String appVersion(){try{return getPackageManager().getPackageInfo(getPackageName(),0).versionName;}catch(Exception error){return "未知";}}
    private int dp(float v) { return (int)(v * getResources().getDisplayMetrics().density + .5f); }
    private TextView text(String s, float size, int color) { TextView t = new TextView(this); t.setText(s); t.setTextSize(size); t.setTextColor(color); t.setGravity(Gravity.CENTER_VERTICAL); return t; }
    private GradientDrawable bg(int color, float radius) { GradientDrawable d = new GradientDrawable(); d.setColor(color); d.setCornerRadius(dp(radius)); return d; }
    private Button control(String label) { Button b = new Button(this); b.setText(label); b.setTextSize(16); b.setTextColor(Color.WHITE); b.setAllCaps(false); b.setBackground(bg(Color.rgb(48,38,57), 24)); return b; }

    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().setStatusBarColor(Color.rgb(14,11,18));
        prefs = getSharedPreferences("library", MODE_PRIVATE);setRequestedOrientation(prefs.getInt("player_orientation",android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));shuffle=prefs.getBoolean("shuffle",false);repeat=prefs.getBoolean("repeat",false);
        pluginManager = new PluginManager(this);audioCache=AudioCache.shared(this);

        audioManager=(AudioManager)getSystemService(AUDIO_SERVICE);
        loadLibrary();
        loadLiked();
        loadPlaylists();
        loadRecent();
        loadComments();
        loadCovers();loadTrackMetadata();
        loadLocalLyrics();
        buildLandscapeUi();
    }
    @Override protected void onNewIntent(Intent intent){super.onNewIntent(intent);setIntent(intent);handleEntryIntent(intent);}
    private void handleEntryIntent(Intent intent){
        if(intent!=null&&PlaybackService.ACTION_OPEN_PLAYER.equals(intent.getAction())){
            setIntent(new Intent(intent).setAction(null));
            openPlayerPending=true;
            openRequestedPlayer();
        }else handlePluginLink(intent);
    }
    private void openRequestedPlayer(){
        if(!openPlayerPending||!playerUiResumed||playbackSnapshot==null||isFinishing()||isDestroyed())return;
        openPlayerPending=false;
        if(!playbackSnapshot.uri.isEmpty()&&(lyricsStage==null||!lyricsStage.isShowing()))showNowPlaying();
    }
    private void handlePluginLink(Intent intent){Uri uri=intent==null?null:intent.getData();if(uri==null||!getString(R.string.plugin_link_scheme).equals(uri.getScheme())||!"install-plugin".equals(uri.getHost()))return;String repo=uri.getQueryParameter("repo");if(repo==null||!repo.matches("[A-Za-z0-9_.-]+/[A-Za-z0-9_.-]+")){showPluginError("插件链接缺少有效仓库地址");return;}setIntent(new Intent(intent).setData(null));new AlertDialog.Builder(this).setTitle("安装音乐源插件").setMessage("仓库："+repo+"\n安装后可查看账号、权限与可用性检查。网络和辅助程序权限由你单独授权。").setNegativeButton("取消",null).setPositiveButton("下载安装",(dialog,which)->pluginManager.installFromGitHub(repo,(ok,raw)->runOnUiThread(()->{if(ok){refreshSourceTabs();showPlugins();}else showPluginError(raw);}))).show();}
    private Button landscapeButton(String label){Button b=control(label);b.setPadding(0,0,0,0);b.setMinHeight(0);b.setMinimumHeight(0);b.setMinWidth(0);b.setMinimumWidth(0);b.setIncludeFontPadding(false);b.setTextSize(14);b.setSingleLine(true);b.setEllipsize(android.text.TextUtils.TruncateAt.END);b.setGravity(Gravity.CENTER);b.setBackground(bg(Color.rgb(48,38,57),16));return b;}
    private boolean rebuildingUi;private LinearLayout libraryRoot,librarySide,libraryMain;private Button miniPrevious,miniNext;
    private void buildLandscapeUi(){
        boolean portrait=getResources().getConfiguration().orientation==android.content.res.Configuration.ORIENTATION_PORTRAIT;
        landscapeSource=prefs.getString("selected_source","");
        LinearLayout root=new LinearLayout(this);root.setOrientation(portrait?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);root.setPadding(dp(14),dp(6),dp(14),dp(6));root.setBackgroundColor(Color.rgb(20,18,23));
        LinearLayout side=new LinearLayout(this);side.setOrientation(LinearLayout.VERTICAL);side.setPadding(dp(8),dp(4),dp(10),dp(4));side.setBackground(bg(Color.rgb(31,29,35),14));TextView logo=text("MyGo Music\nv"+appVersion(),18,Color.WHITE);logo.setTypeface(null,1);side.addView(logo,new LinearLayout.LayoutParams(-1,dp(48)));TextView group=text("平台聚合",12,Color.rgb(170,165,175));side.addView(group,new LinearLayout.LayoutParams(-1,dp(28)));
        Button selected=landscapeButton("精选歌单");AppIcons.apply(selected,"home");side.addView(selected,new LinearLayout.LayoutParams(-1,dp(42)));selected.setOnClickListener(v->{showLocalLibrary();});TextView mine=text("我的音乐",12,Color.rgb(170,165,175));mine.setPadding(dp(4),dp(14),0,dp(4));side.addView(mine,new LinearLayout.LayoutParams(-1,dp(34)));Button local=landscapeButton("本地音乐");AppIcons.apply(local,"music");side.addView(local,new LinearLayout.LayoutParams(-1,dp(42)));local.setOnClickListener(v->{showLocalLibrary();});Button fav=landscapeButton("我的收藏");AppIcons.apply(fav,"heart");side.addView(fav,new LinearLayout.LayoutParams(-1,dp(42)));fav.setOnClickListener(v->showFavorites());Button queueButton=landscapeButton("播放队列");AppIcons.apply(queueButton,"queue");side.addView(queueButton,new LinearLayout.LayoutParams(-1,dp(42)));queueButton.setOnClickListener(v->showQueue());Button cacheButton=landscapeButton("离线缓存");AppIcons.apply(cacheButton,"download");side.addView(cacheButton,new LinearLayout.LayoutParams(-1,dp(42)));cacheButton.setOnClickListener(v->showAudioCache());Button plugins=landscapeButton("插件与账号");AppIcons.apply(plugins,"plug");side.addView(plugins,new LinearLayout.LayoutParams(-1,dp(42)));plugins.setOnClickListener(v->showPlugins());TextView playlistTitle=text("创建的歌单",12,Color.rgb(170,165,175));playlistTitle.setPadding(dp(4),dp(18),0,dp(4));side.addView(playlistTitle,new LinearLayout.LayoutParams(-1,dp(34)));Button add=landscapeButton("添加音乐");AppIcons.apply(add,"add");side.addView(add,new LinearLayout.LayoutParams(-1,dp(42)));add.setOnClickListener(v->pickAudio());Button list=landscapeButton("我的歌单");AppIcons.apply(list,"playlist");side.addView(list,new LinearLayout.LayoutParams(-1,dp(42)));list.setOnClickListener(v->showPlaylists());Button backup=landscapeButton("备份与恢复");AppIcons.apply(backup,"download");side.addView(backup,new LinearLayout.LayoutParams(-1,dp(42)));backup.setOnClickListener(v->showBackup());if(portrait){side.setOrientation(LinearLayout.HORIZONTAL);for(int i=side.getChildCount()-1;i>=0;i--){View v=side.getChildAt(i);if(!(v instanceof Button))v.setVisibility(View.GONE);else v.setLayoutParams(new LinearLayout.LayoutParams(dp(116),dp(48)));}HorizontalScrollView navigation=new HorizontalScrollView(this);navigation.setHorizontalScrollBarEnabled(false);navigation.addView(side);root.addView(navigation,new LinearLayout.LayoutParams(-1,dp(56)));}else{ScrollView sideScroll=new ScrollView(this);sideScroll.addView(side);root.addView(sideScroll,new LinearLayout.LayoutParams(dp(156),-1));}
        LinearLayout main=new LinearLayout(this);main.setOrientation(LinearLayout.VERTICAL);main.setPadding(portrait?0:dp(14),0,0,0);
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);AutoCompleteTextView search=new AutoCompleteTextView(this);search.setSingleLine(true);search.setHint("输入歌曲名、歌手或专辑");search.setPadding(dp(10),0,dp(10),0);search.setTextColor(Color.WHITE);search.setHintTextColor(Color.rgb(150,145,155));search.setTextSize(15);search.setBackground(bg(Color.rgb(39,36,44),10));top.addView(search,new LinearLayout.LayoutParams(0,dp(34),1));Spinner kind=new Spinner(this);kind.setContentDescription("搜索类型");ArrayAdapter<String> kinds=new ArrayAdapter<String>(this,android.R.layout.simple_spinner_item,new String[]{"歌曲","专辑","歌手","歌单","播客"}){public View getView(int position,View convert,ViewGroup parent){TextView view=(TextView)super.getView(position,convert,parent);view.setTextColor(Color.WHITE);view.setTextSize(13);view.setSingleLine(true);view.setPadding(dp(4),0,dp(4),0);return view;}public View getDropDownView(int position,View convert,ViewGroup parent){TextView view=(TextView)super.getDropDownView(position,convert,parent);view.setTextColor(Color.WHITE);view.setTextSize(14);view.setBackgroundColor(Color.rgb(39,36,44));return view;}};kinds.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);kind.setAdapter(kinds);kind.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener(){public void onItemSelected(AdapterView<?> parent,View view,int index,long id){searchKind=new String[]{"tracks","albums","artists","playlists","shows"}[index];}public void onNothingSelected(AdapterView<?> parent){}});top.addView(kind,new LinearLayout.LayoutParams(dp(112),dp(40)));Button go=landscapeButton("搜索");top.addView(go,new LinearLayout.LayoutParams(dp(66),dp(40)));go.setOnClickListener(v->landscapeSearch(search.getText().toString().trim()));search.setOnEditorActionListener((v,a,e)->{landscapeSearch(search.getText().toString().trim());return true;});main.addView(top,new LinearLayout.LayoutParams(-1,dp(42)));sourceSuggestions=new SourceSuggestions(this,pluginManager,search,new SourceSuggestions.Host(){public PluginManager.PluginInfo source(){return selectedSource();}public void search(String query){landscapeSearch(query);}});
        HorizontalScrollView sourcesScroll=new HorizontalScrollView(this);sourcesScroll.setHorizontalScrollBarEnabled(false);LinearLayout sources=new LinearLayout(this);landscapeSources=sources;sources.setGravity(Gravity.CENTER_VERTICAL);sources.setPadding(0,dp(4),0,dp(4));refreshSourceTabs();sourcesScroll.addView(sources);LinearLayout sourceRow=new LinearLayout(this);sourceRow.setGravity(Gravity.CENTER_VERTICAL);sourceRow.addView(sourcesScroll,new LinearLayout.LayoutParams(0,dp(38),1));landscapeAccount=landscapeButton("账号登录");landscapeAccount.setContentDescription("当前音乐源的账号与扫码登录");AppIcons.apply(landscapeAccount,"user");sourceRow.addView(landscapeAccount,new LinearLayout.LayoutParams(dp(102),dp(38)));landscapeAccount.setOnClickListener(view->{PluginManager.PluginInfo currentSource=selectedSource();if(currentSource!=null)showPluginAccount(currentSource);else showPlugins();});Button qualityShortcut=landscapeButton("音质");qualityShortcut.setContentDescription("播放音质与音源信息");sourceRow.addView(qualityShortcut,new LinearLayout.LayoutParams(dp(58),dp(38)));qualityShortcut.setOnClickListener(view->showPlaybackQuality());main.addView(sourceRow,new LinearLayout.LayoutParams(-1,dp(38)));
        LinearLayout shortcuts=new LinearLayout(this);landscapeShortcuts=shortcuts;for(String label:new String[]{"来源首页","插件歌单","来源收藏","账号登录"}){Button b=landscapeButton(label);shortcuts.addView(b,new LinearLayout.LayoutParams(0,dp(34),1));b.setOnClickListener(v->{PluginManager.PluginInfo selectedSource=selectedSource();if(selectedSource==null){showPlugins();return;}if(label.equals("账号登录")){showPluginAccount(selectedSource);return;}openSource(selectedSource,label.equals("来源首页")?"home":label.equals("插件歌单")?"playlists":"liked",new JSONObject(),label);});}main.addView(shortcuts,new LinearLayout.LayoutParams(-1,dp(36)));
        FrameLayout libraryContent=new FrameLayout(this);
        sourceScroll=new ScrollView(this);
        landscapeGrid=new LinearLayout(this);
        landscapeGrid.setOrientation(LinearLayout.VERTICAL);
        sourceScroll.addView(landscapeGrid);
        libraryContent.addView(sourceScroll,new FrameLayout.LayoutParams(-1,-1));
        localMusicGrid=new LocalMusicGrid(this,tracks,names,new LocalMusicGrid.Host(){
            public void artwork(ImageView image,Uri uri){loadGridArtwork(image,covers.get(uri.toString()),artworkSource(uri));}
            public void play(Uri uri){
                int index=tracks.indexOf(uri);
                if(index>=0)playIndex(index);
            }
        });
        libraryContent.addView(localMusicGrid,new FrameLayout.LayoutParams(-1,-1));
        main.addView(libraryContent,new LinearLayout.LayoutParams(-1,0,1));
        LinearLayout bottom=new LinearLayout(this);bottom.setGravity(Gravity.CENTER_VERTICAL);bottom.setPadding(dp(8),dp(4),dp(8),dp(4));bottom.setBackground(bg(Color.rgb(35,31,40),14));coverArt=new ImageView(this);coverArt.setImageResource(com.mygo.music.R.drawable.ic_launcher);coverArt.setScaleType(ImageView.ScaleType.CENTER_CROP);bottom.addView(coverArt,new LinearLayout.LayoutParams(dp(42),dp(42)));coverArt.setOnClickListener(v->showNowPlaying());nowPlaying=text("尚未选择歌曲",15,Color.WHITE);nowPlaying.setMaxLines(2);nowPlaying.setEllipsize(android.text.TextUtils.TruncateAt.END);bottom.addView(nowPlaying,new LinearLayout.LayoutParams(0,dp(42),1));nowPlaying.setOnClickListener(v->showNowPlaying());nowPlaying.setOnLongClickListener(v->{addCurrentToSourcePlaylist();return true;});Button prev=landscapeButton("");prev.setContentDescription("上一首");AppIcons.apply(prev,"previous");bottom.addView(prev,new LinearLayout.LayoutParams(dp(40),dp(40)));prev.setOnClickListener(v->previous());playButton=landscapeButton("播放");playButton.setBackground(bg(Color.rgb(147,88,190),22));bottom.addView(playButton,new LinearLayout.LayoutParams(dp(64),dp(40)));playButton.setOnClickListener(v->toggle());Button next=landscapeButton("");next.setContentDescription("下一首");AppIcons.apply(next,"next");bottom.addView(next,new LinearLayout.LayoutParams(dp(40),dp(40)));next.setOnClickListener(v->next());lyricsButton=landscapeButton("歌词");bottom.addView(lyricsButton,new LinearLayout.LayoutParams(dp(50),dp(40)));lyricsButton.setOnClickListener(v->showLyrics());likeButton=landscapeButton("");likeButton.setContentDescription("收藏歌曲");AppIcons.apply(likeButton,"heart");bottom.addView(likeButton,new LinearLayout.LayoutParams(dp(40),dp(40)));likeButton.setOnClickListener(v->toggleLike());miniProgress=new MiniPlayerProgress(this,this::miniPlaybackState,this::seekPlayback);volume=new SeekBar(this);volume.setMax(100);volume.setProgress(80);;volume.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar s,int p,boolean f){if(f)setPlaybackVolume(p);}public void onStartTrackingTouch(SeekBar s){}public void onStopTrackingTouch(SeekBar s){}});main.addView(miniProgress,new LinearLayout.LayoutParams(-1,dp(20)));main.addView(bottom,new LinearLayout.LayoutParams(-1,dp(50)));if(portrait){prev.setVisibility(View.GONE);next.setVisibility(View.GONE);root.addView(main,new LinearLayout.LayoutParams(-1,0,1));}else root.addView(main,new LinearLayout.LayoutParams(0,-1,1));libraryRoot=root;librarySide=side;libraryMain=main;miniPrevious=prev;miniNext=next;main.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{if(r-l!=or-ol)handler.post(()->{if(!isFinishing()&&!isDestroyed()){refreshLandscapeGrid();if(sourceBrowser!=null)sourceBrowser.reflow();}});});adapter=new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,names);setContentView(root);ensureSourceBrowser();refreshLandscapeGrid();if(!rebuildingUi)restoreSession();updateLike();if(!rebuildingUi)updateProgress();PluginManager.PluginInfo initial=selectedSource();if(!landscapeSource.isEmpty()&&initial!=null)selectSource(initial);if(!rebuildingUi)handler.post(()->handleEntryIntent(getIntent()));
    }
    private LinearLayout landscapeSources;
    private void refreshSourceTabs(){
        if(landscapeSources==null)return;landscapeSources.removeAllViews();boolean selectedExists=false;
        for(PluginManager.PluginInfo plugin:pluginManager.list()){
            if(!plugin.enabled||(!plugin.supports("search")&&!plugin.supports("home")&&!plugin.supports("stream")))continue;
            if(plugin.id.equals(landscapeSource))selectedExists=true;Button button=landscapeButton(plugin.name);button.setTextColor(plugin.id.equals(landscapeSource)?Color.rgb(220,170,255):Color.LTGRAY);landscapeSources.addView(button,new LinearLayout.LayoutParams(dp(112),dp(38)));button.setOnClickListener(view->selectSource(plugin));
        }
        if(!selectedExists&&!landscapeSource.isEmpty()){landscapeSource="";prefs.edit().remove("selected_source").apply();if(sourceBrowser!=null)sourceBrowser.clear();refreshLandscapeGrid();}
        if(landscapeSources.getChildCount()==0){Button install=landscapeButton("安装音乐源");landscapeSources.addView(install);install.setOnClickListener(view->showPluginMarket());}
    }
    private PluginManager.PluginInfo selectedSource(){PluginManager.PluginInfo first=null;for(PluginManager.PluginInfo plugin:pluginManager.list())if(plugin.enabled&&(plugin.supports("search")||plugin.supports("home")||plugin.supports("stream"))){if(plugin.id.equals(landscapeSource))return plugin;if(first==null)first=plugin;}return first;}
    private void ensureSourceBrowser(){
        if(sourceBrowser!=null||landscapeGrid==null)return;
        sourceBrowser=new SourceBrowser(this,pluginManager,landscapeGrid,new SourceBrowser.Host(){
            public void error(PluginManager.PluginInfo source,String message,Runnable retry){showSourceError(source.id,message,"内容加载失败",retry);}
            public void play(PluginManager.PluginInfo source,ArrayList<JSONObject> items,int index){playSourceQueue(source,items,index);}
            public void track(PluginManager.PluginInfo source,JSONObject track){showSourceTrackActions(source,track);}
            public void playlist(PluginManager.PluginInfo source,JSONObject playlist){sourcePlaylists().open(source,playlist);}
            public void account(PluginManager.PluginInfo source){showPluginAccount(source);}
            public void image(PluginManager.PluginInfo source,ImageView image,String address){loadGridArtwork(image,address,source.id);}
        });
    }
    private void selectSource(PluginManager.PluginInfo source){if(sourceSuggestions!=null)sourceSuggestions.changed();ensureSourceBrowser();showSourceContent();landscapeSource=source.id;prefs.edit().putString("selected_source",source.id).apply();refreshSourceTabs();if(sourceBrowser!=null)sourceBrowser.select(source);}
    private void openSource(PluginManager.PluginInfo source,String method,JSONObject args,String title){
        if(!source.supports(method)){showPluginError("此音乐源未提供这项功能");return;}ensureSourceBrowser();showSourceContent();landscapeSource=source.id;prefs.edit().putString("selected_source",source.id).apply();refreshSourceTabs();if(sourceBrowser!=null)sourceBrowser.open(source,method,args,title);
    }
    private void showLocalLibrary(){if(sourceSuggestions!=null)sourceSuggestions.changed();landscapeSource="";prefs.edit().remove("selected_source").apply();if(sourceBrowser!=null)sourceBrowser.clear();refreshSourceTabs();refreshLandscapeGrid();}
    private void playSourceQueue(PluginManager.PluginInfo source,ArrayList<JSONObject> items,int index){
        if(index<0||index>=items.size())return;final long request=++playRequest;final String quality=AudioQuality.normalize(prefs.getString("play_quality",AudioQuality.DEFAULT));final JSONArray queue=new JSONArray();int selected=-1;
        int first=(index/500)*500;for(int i=first;i<items.size()&&queue.length()<500;i++){JSONObject item=items.get(i);String id=item.optString("id");if(id.isEmpty()||item.optBoolean("unavailable"))continue;
            Uri uri=new Uri.Builder().scheme("plugin").authority(source.id).appendQueryParameter("id",id).build();String title=SourceBrowser.trackName(item);int found=tracks.indexOf(uri);if(found<0){tracks.add(uri);names.add(title);}else names.set(found,title);pluginTrackRefs.put(uri.toString(),source.id+"\n"+id);String art=SourceBrowser.artwork(item);if(!art.isEmpty())covers.put(uri.toString(),art);
            trackMetadata.put(uri.toString(),item);if(i==index)selected=queue.length();try{queue.put(new JSONObject().put("uri",uri.toString()).put("title",title).put("track",item).put("stationId",item.optString("_stationId")));}catch(JSONException ignored){}
        }
        if(selected<0&&index==0&&queue.length()>0)selected=0;if(selected<0){showPluginError("这首歌曲暂不可播放");return;}saveLibrary();saveCovers();saveTrackMetadata();if(adapter!=null)adapter.notifyDataSetChanged();final int start=selected;String uri=queue.optJSONObject(start).optString("uri");Runnable begin=()->{if(isDestroyed()||request!=playRequest)return;try{PlaybackService.startQueue(this,queue,start,0,volume.getProgress(),shuffle,repeat,AudioQuality.normalize(prefs.getString("play_quality",AudioQuality.DEFAULT)));}catch(Exception error){showPluginError(error.getMessage());}};
        if(audioCache.find(uri,quality)!=null)begin.run();else pluginManager.authorizeSource(source.id,(ok,raw)->{if(request!=playRequest)return;if(ok)begin.run();else showPluginError(raw);});
    }

    private final ExecutorService artworkExecutor=Executors.newFixedThreadPool(3);
    private final android.util.LruCache<String,Bitmap> artworkCache=new android.util.LruCache<>(24);
    private void loadGridArtwork(ImageView view,String address,String sourceId){
        if(address==null||!address.startsWith("http"))return;address=PluginProtocol.image(address,Math.max(80,view==coverArt?600:view.getWidth()>0?view.getWidth():240));final String resolvedAddress=address;
        final HashMap<String,String> headers;try{headers=pluginManager.mediaHeaders(sourceId,address,"image",null);}catch(Exception ignored){return;}
        // Include account-dependent headers in the cache key, never in URLs or logs.
        String cacheKey=sourceId+"\n"+address+"\n"+new java.util.TreeMap<>(headers).toString();view.setTag(cacheKey);Bitmap cached=artworkCache.get(cacheKey);if(cached!=null){view.setImageBitmap(cached);if(view==coverArt)updateLyricsArtwork();return;}
        artworkExecutor.execute(()->{try(PluginMedia.Connection connection=PluginMedia.open(resolvedAddress,headers,false);InputStream input=connection.http.getInputStream()){
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buffer=new byte[8192];int n;while((n=input.read(buffer))!=-1){if(bytes.size()+n>4*1024*1024)throw new IOException("封面超过大小限制");bytes.write(buffer,0,n);}byte[] data=bytes.toByteArray();BitmapFactory.Options options=new BitmapFactory.Options();options.inJustDecodeBounds=true;BitmapFactory.decodeByteArray(data,0,data.length,options);options.inSampleSize=1;while(options.outWidth/options.inSampleSize>400||options.outHeight/options.inSampleSize>400)options.inSampleSize*=2;options.inJustDecodeBounds=false;Bitmap bitmap=BitmapFactory.decodeByteArray(data,0,data.length,options);if(bitmap!=null){artworkCache.put(cacheKey,bitmap);runOnUiThread(()->{if(!isDestroyed()&&cacheKey.equals(view.getTag())){view.setImageBitmap(bitmap);if(view==coverArt)updateLyricsArtwork();}});}
        }catch(Exception ignored){}});
    }
    private String artworkSource(Uri uri){return "plugin".equals(uri.getScheme())?uri.getAuthority():"";}
    private void refreshLandscapeGrid(){
        if(localMusicGrid==null||(sourceBrowser!=null&&sourceBrowser.active()))return;
        if(landscapeShortcuts!=null)landscapeShortcuts.setVisibility(getResources().getConfiguration().screenHeightDp<300?View.GONE:View.VISIBLE);
        sourceScroll.setVisibility(View.GONE);
        localMusicGrid.setVisibility(View.VISIBLE);
        localMusicGrid.refresh();
    }
    private void showSourceContent(){
        if(landscapeShortcuts!=null)landscapeShortcuts.setVisibility(View.GONE);
        if(localMusicGrid!=null)localMusicGrid.setVisibility(View.GONE);
        if(sourceScroll!=null)sourceScroll.setVisibility(View.VISIBLE);
    }
    private void landscapeSearch(String query){
        if(query.isEmpty()){PluginManager.PluginInfo selected=selectedSource();if(sourceBrowser!=null&&sourceBrowser.active()&&selected!=null)selectSource(selected);else refreshLandscapeGrid();return;}
        PluginManager.PluginInfo source=selectedSource();if(source==null){showPluginError("先安装并启用一个音乐源插件");showPlugins();return;}if(!source.supports("search")){showPluginError("此音乐源没有提供搜索接口，请切换音乐源");return;}
        ensureSourceBrowser();showSourceContent();landscapeSource=source.id;prefs.edit().putString("selected_source",source.id).apply();refreshSourceTabs();if(!source.id.equals(sourceBrowser.sourceId()))sourceBrowser.select(source);sourceBrowser.search(query,searchKind);
    }
    private void updateModes(){updateModeLabels();if(playbackService!=null)playbackService.setModes(shuffle,repeat);}
    private void restoreSession(){String uri=prefs.getString("last_uri","");if(uri.isEmpty())return;for(int i=0;i<tracks.size();i++){if(tracks.get(i).toString().equals(uri)){resumeIndex=i;resumePosition=Math.max(0,prefs.getInt("last_pos",0));current=i;nowPlaying.setText(names.get(i));loadCover(tracks.get(i));if(playButton!=null)playButton.setText("继续");break;}}}
    private void saveSession(){if(playbackService==null)return;PlaybackService.Snapshot state=playbackService.snapshot();if(!state.uri.isEmpty())prefs.edit().putString("last_uri",state.uri).putInt("last_pos",state.position).putBoolean("last_offline",state.offlineOnly).putString("last_cache_quality",state.offlineOnly?state.requestedQuality:"").apply();}
    private void pickAudio(){ Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT); i.setType("audio/*"); i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true); i.addCategory(Intent.CATEGORY_OPENABLE); i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION); startActivityForResult(i,PICK_AUDIO); }
    @Override protected void onActivityResult(int r,int c,Intent d){super.onActivityResult(r,c,d);if(PlayerAudioPermissions.result(this,r,c,d))return;if(r==PICK_PLAYER_BACKGROUND){if(c==RESULT_OK&&d!=null&&d.getData()!=null){Uri image=d.getData();final String selectedTheme=pendingBackgroundTheme;backgroundExecutor.execute(()->{try{if(selectedTheme.equals("legacy"))PlayerBackground.importPhoto(getApplicationContext(),image);else ThemeBackdrop.importPhoto(getApplicationContext(),image,selectedTheme);runOnUiThread(()->{if(isDestroyed())return;if(nowPlayingDialog!=null)nowPlayingDialog.backgroundChanged();if(themedPlayer!=null&&themedPlayer.theme().equals(selectedTheme))themedPlayer.backgroundChanged();Toast.makeText(this,"播放背景已保存",Toast.LENGTH_SHORT).show();});}catch(Exception error){runOnUiThread(()->{if(!isDestroyed())Toast.makeText(this,"背景保存失败："+error.getMessage(),Toast.LENGTH_LONG).show();});}});}return;}if(r==SAVE_LOGIN_QR){Bitmap bitmap=pendingLoginQr;Runnable saved=pendingLoginQrSaved;pendingLoginQr=null;pendingLoginQrSaved=null;try{if(c==RESULT_OK&&d!=null&&bitmap!=null){try(OutputStream out=getContentResolver().openOutputStream(d.getData())){if(out==null||!bitmap.compress(Bitmap.CompressFormat.PNG,100,out))throw new IOException();}Toast.makeText(this,"二维码已保存，请在本机扫码应用中从相册选择",Toast.LENGTH_LONG).show();if(saved!=null)saved.run();}}catch(Exception error){showPluginError("二维码保存失败");}finally{if(bitmap!=null)bitmap.recycle();}return;}if(c==RESULT_OK&&d!=null&&r==PICK_PLUGIN){pluginManager.installZip(d.getData(),(ok,message)->runOnUiThread(()->{if(ok){refreshSourceTabs();showPlugins();}else showPluginError(message);}));return;}if(c==RESULT_OK&&d!=null&&r==EXPORT_DATA){writeBackup(d.getData());return;}if(c==RESULT_OK&&d!=null&&r==IMPORT_DATA){readBackup(d.getData());return;}if(c==RESULT_OK&&d!=null&&r==PICK_LRC){readLocalLyrics(d.getData());return;}if(r!=PICK_AUDIO||c!=RESULT_OK||d==null)return;try{if(d.getClipData()!=null){for(int i=0;i<d.getClipData().getItemCount();i++){Uri u=d.getClipData().getItemAt(i).getUri();persist(u);add(u);}}else if(d.getData()!=null){persist(d.getData());add(d.getData());}}catch(Exception ignored){}adapter.notifyDataSetChanged();refreshLandscapeGrid(); if(headingView!=null)headingView.setText("本地歌曲  ·  "+names.size());}
    private void persist(Uri u){try{getContentResolver().takePersistableUriPermission(u,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(Exception ignored){}}
    private void loadLibrary(){StringJoiner us=new StringJoiner("\n");String raw=prefs.getString("uris","");String ns=prefs.getString("names","");if(raw.isEmpty())return;String[] a=raw.split("\\n",-1),b=ns.split("\\n",-1);for(int i=0;i<a.length;i++)try{tracks.add(Uri.parse(a[i]));if(a[i].startsWith("plugin:")){Uri pu=Uri.parse(a[i]);pluginTrackRefs.put(a[i],pu.getAuthority()+"\n"+pu.getQueryParameter("id"));}names.add(i<b.length?b[i]:a[i]);}catch(Exception ignored){}}
    private void saveLibrary(){StringJoiner u=new StringJoiner("\n"),n=new StringJoiner("\n");for(Uri x:tracks)u.add(x.toString());for(String x:names)n.add(x);prefs.edit().putString("uris",u.toString()).putString("names",n.toString()).apply();}
    private void removeTrack(int i){if(i<0||i>=tracks.size())return; if(current==i){if(playbackService!=null)playbackService.stopPlayback();current=-1;nowPlaying.setText("尚未选择歌曲");playButton.setText("播放");} tracks.remove(i); names.remove(i); saveLibrary(); adapter.notifyDataSetChanged();refreshLandscapeGrid(); if(headingView!=null)headingView.setText("本地歌曲  ·  "+names.size()); Toast.makeText(this,"已移除歌曲",Toast.LENGTH_SHORT).show();}
    private void loadLiked(){String raw=prefs.getString("liked",""); if(!raw.isEmpty()) liked.addAll(Arrays.asList(raw.split("\n")));}
    private void saveLiked(){StringJoiner j=new StringJoiner("\n"); for(String x:liked)j.add(x); prefs.edit().putString("liked",j.toString()).apply();}
    private void updateLike(){if(likeButton==null)return;if(current<0||current>=tracks.size()){likeButton.setVisibility(View.VISIBLE);likeButton.setEnabled(false);return;}Uri uri=tracks.get(current);PluginManager.PluginInfo source="plugin".equals(uri.getScheme())?sourceInfo(uri.getAuthority()):null;boolean supported=source==null||source.supports(episode(uri)?"likeEpisode":"like");likeButton.setVisibility(supported?View.VISIBLE:View.INVISIBLE);likeButton.setEnabled(!likePending.contains(uri.toString()));likeButton.setText("");likeButton.setContentDescription(liked.contains(uri.toString())?"取消收藏":"收藏歌曲");AppIcons.apply(likeButton,"heart",liked.contains(uri.toString()));}

    private void toggleLocalLike(String key){if(liked.contains(key))liked.remove(key);else liked.add(key);saveLiked();updateLike();}
    private JSONObject likeArgs(String id,boolean on){JSONObject args=SourceBrowser.arg("id",id);try{args.put("on",on);}catch(JSONException ignored){}return args;}
    private void toggleLike(){
        if(current<0||current>=tracks.size())return;String key=tracks.get(current).toString();Uri uri=tracks.get(current);if(!"plugin".equals(uri.getScheme())){toggleLocalLike(key);return;}PluginManager.PluginInfo source=sourceInfo(uri.getAuthority());String method=episode(uri)?"likeEpisode":"like";
        if(source==null||!source.supports(method)){showPluginError("此来源未提供这项收藏接口");return;}if(likePending.contains(key))return;boolean desired=!liked.contains(key);likePending.add(key);updateLike();
        pluginManager.export(source.id,method,likeArgs(uri.getQueryParameter("id"),desired),(ok,raw)->{likePending.remove(key);if(ok){if(desired)liked.add(key);else liked.remove(key);saveLiked();}else showSourceError(source.id,raw,"收藏操作失败",()->{if(current>=0&&current<tracks.size()&&tracks.get(current).toString().equals(key))toggleLike();});updateLike();});
    }


    private void showFavorites(){ArrayList<String> favNames=new ArrayList<>(); ArrayList<Integer> indexes=new ArrayList<>(); for(int i=0;i<tracks.size();i++)if(liked.contains(tracks.get(i).toString())){favNames.add(names.get(i));indexes.add(i);} if(favNames.isEmpty()){Toast.makeText(this,"还没有收藏歌曲",Toast.LENGTH_SHORT).show();return;} ListView lv=new ListView(this); ArrayAdapter<String> a=new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,favNames); lv.setAdapter(a); AlertDialog dialog=new AlertDialog.Builder(this).setTitle("我的收藏").setView(lv).setNegativeButton("关闭",null).create(); lv.setOnItemClickListener((p,v,pos,id)->{dialog.dismiss();playIndex(indexes.get(pos));}); dialog.show();}
    private void loadPlaylists(){try{JSONObject all=new JSONObject(prefs.getString("playlists","{}")); java.util.Iterator<String> it=all.keys(); while(it.hasNext()){String n=it.next(); JSONArray a=all.getJSONArray(n); HashSet<String> set=new HashSet<>(); for(int i=0;i<a.length();i++)set.add(a.getString(i)); playlists.put(n,set);}}catch(Exception ignored){}}
    private void savePlaylists(){try{JSONObject all=new JSONObject(); for(String n:playlists.keySet()){JSONArray a=new JSONArray(); for(String u:playlists.get(n))a.put(u); all.put(n,a);} prefs.edit().putString("playlists",all.toString()).apply();}catch(Exception ignored){}}
    private void showBackup(){new AlertDialog.Builder(this).setTitle("备份与恢复").setMessage("导出或导入本地账号数据。音乐文件本身不会被复制。\n\n包含：音乐库记录、收藏、歌单、最近播放、评论、昵称和本地歌词。").setPositiveButton("导出",(d,w)->{Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT);i.setType("application/json");i.putExtra(Intent.EXTRA_TITLE,"mygo-music-backup.json");startActivityForResult(i,EXPORT_DATA);}).setNeutralButton("导入",(d,w)->{Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT);i.setType("application/json");i.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(i,IMPORT_DATA);}).setNegativeButton("关闭",null).show();}
    private String backupJson(){try{JSONObject o=new JSONObject();for(String k:new String[]{"uris","names","liked","playlists","recent","comments","account_name","local_lyrics","lyrics_offsets"})o.put(k,prefs.getString(k,""));return o.toString(2);}catch(Exception e){return "{}";}}
    private void writeBackup(Uri u){try{OutputStream out=getContentResolver().openOutputStream(u);out.write(backupJson().getBytes("UTF-8"));out.close();Toast.makeText(this,"备份已导出",Toast.LENGTH_SHORT).show();}catch(Exception e){Toast.makeText(this,"导出失败",Toast.LENGTH_SHORT).show();}}
    private void readBackup(Uri u){try{InputStream in=getContentResolver().openInputStream(u);ByteArrayOutputStream buf=new ByteArrayOutputStream();byte[] b=new byte[4096];int n;while((n=in.read(b))>0)buf.write(b,0,n);in.close();JSONObject o=new JSONObject(new String(buf.toByteArray(),"UTF-8"));SharedPreferences.Editor e=prefs.edit();for(String k:new String[]{"uris","names","liked","playlists","recent","comments","account_name","local_lyrics","lyrics_offsets"})if(o.has(k))e.putString(k,o.optString(k,""));e.apply();Toast.makeText(this,"备份已导入，正在刷新",Toast.LENGTH_SHORT).show();recreate();}catch(Exception e){Toast.makeText(this,"导入失败，文件格式不正确",Toast.LENGTH_SHORT).show();}}
    private int positionMs(){if(playbackService!=null)return playbackService.snapshot().position;return 0;}
    private void seekPlayback(int position){if(playbackService!=null)playbackService.seek(position);}
    private void setPlaybackVolume(int percent){if(playbackService!=null)playbackService.setVolume(percent);}
    private void showRemoteDevices(PluginManager.PluginInfo plugin){pluginManager.export(plugin.id,"remoteDevices",new JSONObject(),(ok,raw)->{if(!ok){showPluginError(raw);return;}try{JSONArray devices=new JSONArray(raw);ArrayList<String> labels=new ArrayList<>(),ids=new ArrayList<>();for(int i=0;i<devices.length();i++){JSONObject device=devices.getJSONObject(i);ids.add(device.getString("id"));labels.add(device.optString("name",device.optString("id"))+(device.optBoolean("active")?" · 当前设备":""));}if(ids.isEmpty()){showPluginError("没有在线播放设备，请先打开对应音乐应用");return;}new AlertDialog.Builder(this).setTitle(plugin.name+" · 播放设备").setItems(labels.toArray(new String[0]),(dialog,index)->{try{pluginManager.export(plugin.id,"remoteUse",new JSONObject().put("deviceId",ids.get(index)),(done,result)->{if(!done)showPluginError(result);else Toast.makeText(this,"已切换播放设备",Toast.LENGTH_SHORT).show();});}catch(Exception error){showPluginError(error.getMessage());}}).setNegativeButton("关闭",null).show();}catch(Exception error){showPluginError("播放设备结果格式无效");}});}
    private String cacheSize(long bytes){return String.format(Locale.CHINA,"%.1f MB",bytes/(1024.0*1024));}
    private void stopCachedPlayback(){if(playbackService!=null&&playbackSnapshot!=null&&playbackSnapshot.stream.startsWith("file:")&&audioCache.owns(new File(Uri.parse(playbackSnapshot.stream).getPath())))playbackService.stopPlayback();}
    private AlertDialog showAudioCache(){
        LinearLayout box=new LinearLayout(this);box.setOrientation(1);box.setPadding(dp(16),dp(8),dp(16),dp(8));
        TextView capacity=text("",16,Color.WHITE);box.addView(capacity);
        box.addView(text("点选后仅连续播放此处的缓存，每首保留自己的音质。自动缓存会额外下载完整音频，手动缓存也会尝试保存音源歌词。单曲音频上限 128 MB，总容量不足时清理较久未使用的歌曲。",13,Color.LTGRAY));
        Switch automatic=new Switch(this);automatic.setText("自动缓存播放过的插件歌曲");automatic.setChecked(prefs.getBoolean("auto_cache",true));automatic.setOnCheckedChangeListener((button,on)->prefs.edit().putBoolean("auto_cache",on).apply());box.addView(automatic);
        Button save=landscapeButton("缓存当前歌曲");box.addView(save,new LinearLayout.LayoutParams(-1,dp(48)));
        TextView status=text(audioCache.busy()?"正在缓存音频…":prefs.getString("cache_status",""),13,Color.LTGRAY);
        status.setVisibility(status.getText().length()==0?View.GONE:View.VISIBLE);box.addView(status);
        LinearLayout songs=new LinearLayout(this);songs.setOrientation(LinearLayout.VERTICAL);box.addView(songs);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("离线缓存").setView(scrollContent(box)).setNeutralButton("刷新",null).setPositiveButton("清理缓存",null).setNegativeButton("关闭",null).create();
        renderAudioCacheEntries(dialog,capacity,songs);
        save.setOnClickListener(view->{
            if(playbackService==null){status.setVisibility(View.VISIBLE);status.setText("请先打开一首在线歌曲");return;}
            save.setEnabled(false);status.setVisibility(View.VISIBLE);status.setText("正在缓存当前歌曲…");
            playbackService.cacheCurrentSong((ok,message)->runOnUiThread(()->{
                if(isDestroyed()||!dialog.isShowing())return;
                save.setEnabled(true);status.setText(message);
                if(ok)renderAudioCacheEntries(dialog,capacity,songs);
            }));
        });
        dialog.setOnShowListener(value->{dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view->{renderAudioCacheEntries(dialog,capacity,songs);status.setText(audioCache.busy()?"正在缓存音频…":prefs.getString("cache_status",""));status.setVisibility(status.getText().length()==0?View.GONE:View.VISIBLE);});dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view->new AlertDialog.Builder(this).setTitle("清理离线缓存").setMessage("将删除已缓存的音频，并停止正在播放的缓存歌曲。歌单和收藏会保留。").setNegativeButton("取消",null).setPositiveButton("清理",(confirm,which)->{stopCachedPlayback();audioCache.clear();prefs.edit().remove("cache_status").apply();dialog.dismiss();showAudioCache();}).show());});dialog.show();return dialog;
    }
    private void renderAudioCacheEntries(AlertDialog dialog,TextView capacity,LinearLayout songs){
        ArrayList<AudioCache.Entry> entries=audioCache.list();
        capacity.setText(entries.size()+" 份缓存 · "+cacheSize(audioCache.bytes())+" / 512 MB");
        songs.removeAllViews();
        if(entries.isEmpty())songs.addView(text("暂无完整缓存。歌曲保存完成后会显示在这里。",14,Color.LTGRAY));
        for(AudioCache.Entry entry:entries){
            String quality=AudioQuality.label(entry.quality);
            LinearLayout row=new LinearLayout(this);
            Button song=landscapeButton(entry.title+" · "+quality+" · "+cacheSize(entry.bytes));
            song.setContentDescription("播放离线缓存："+entry.key);
            song.setOnClickListener(view->{if(startOfflineQueue(audioCache.list(),entry.key,0))dialog.dismiss();});
            row.addView(song,new LinearLayout.LayoutParams(0,dp(48),1));
            Button remove=landscapeButton("删除");
            remove.setContentDescription("删除离线缓存："+entry.title+" · "+quality);
            remove.setOnClickListener(view->confirmCacheRemoval(dialog,entry));
            row.addView(remove,new LinearLayout.LayoutParams(dp(64),dp(48)));
            songs.addView(row,new LinearLayout.LayoutParams(-1,-2));
        }
    }
    private void confirmCacheRemoval(AlertDialog picker,AudioCache.Entry entry){
        new AlertDialog.Builder(this).setTitle("删除这份离线缓存？")
            .setMessage(entry.title+" · "+AudioQuality.label(entry.quality))
            .setNegativeButton("取消",null)
            .setPositiveButton("删除",(dialog,which)->{
                try{audioCache.removeSaved(entry);}
                catch(IOException error){Toast.makeText(this,error.getMessage(),Toast.LENGTH_LONG).show();return;}
                if(playbackService!=null)playbackService.removeOfflineCacheEntry(entry.track,entry.quality);
                prefs.edit().remove("cache_status").apply();
                picker.dismiss();showAudioCache();
            }).show();
    }
    private boolean startOfflineQueue(ArrayList<AudioCache.Entry> entries,String selectedKey,int position){
        try{JSONArray queue=new JSONArray();int selected=-1;for(AudioCache.Entry entry:entries){if(entry.key.equals(selectedKey))selected=queue.length();queue.put(new JSONObject().put("uri",entry.track).put("title",entry.title).put("track",trackMetadata.get(entry.track)).put("cacheOnly",true).put("cachedQuality",entry.quality));}
            if(selected<0)throw new IOException("这首歌曲的缓存已不存在，请重新缓存或选择其他歌曲");
            ++playRequest;PlaybackService.startQueue(this,queue,selected,position,volume.getProgress(),shuffle,repeat,AudioQuality.normalize(prefs.getString("play_quality",AudioQuality.DEFAULT)));return true;
        }catch(Exception error){showPluginError(error.getMessage());return false;}
    }

    private void showAudioNormalization(){new AlertDialog.Builder(this).setTitle("播放与离线缓存").setMultiChoiceItems(new String[]{"音量均衡","自动缓存完整音频"},new boolean[]{prefs.getBoolean("normalize",true),prefs.getBoolean("auto_cache",true)},(dialog,index,enabled)->{prefs.edit().putBoolean(index==0?"normalize":"auto_cache",enabled).apply();if(playbackService!=null)playbackService.refreshVolume();}).setPositiveButton("完成",null).show();}
    private AudioExperienceDialog audioExperience;
    private void showAudioExperience(){audioExperience=new AudioExperienceDialog(this,()->playbackService);audioExperience.show();}
    private void showSleepTimer(){if(playbackService==null){Toast.makeText(this,"请先播放歌曲",Toast.LENGTH_SHORT).show();return;}PlaybackService.Snapshot state=playbackService.snapshot();String status=state.sleepAfterTrack?"本曲结束后暂停":state.sleepRemaining>0?"剩余 "+((state.sleepRemaining+59999)/60000)+" 分钟":"当前未开启";new AlertDialog.Builder(this).setTitle("定时暂停 · "+status).setItems(new String[]{"关闭定时暂停","播完本曲后暂停","15 分钟后暂停","30 分钟后暂停","60 分钟后暂停"},(dialog,choice)->{if(playbackService!=null){playbackService.setSleepTimer(choice<2?0:new long[]{0,0,900000,1800000,3600000}[choice],choice==1);Toast.makeText(this,choice==0?"已取消定时暂停":choice==1?"本曲自然结束后暂停，手动切歌会取消":"定时暂停已开启，可在后台生效",Toast.LENGTH_LONG).show();}}).setNegativeButton("返回",null).show();}
    private AlertDialog qualityDialog;private TextView qualityDetails;private long lastQualityIssue;
    private String qualityReport(){String saved=AudioQuality.normalize(prefs.getString("play_quality",AudioQuality.DEFAULT));String report=playbackSnapshot==null?"尚未播放歌曲":(playbackSnapshot.qualitySwitching?"正在准备新音质，当前音频继续播放\n":"")+playbackSnapshot.qualityInfo;return "当前请求："+AudioQuality.label(saved)+"\n"+report;}
    private void refreshQualityDialog(){if(qualityDialog==null||!qualityDialog.isShowing()||qualityDetails==null)return;qualityDetails.setText(qualityReport());qualityDialog.getListView().setItemChecked(Arrays.asList(AudioQuality.VALUES).indexOf(AudioQuality.normalize(prefs.getString("play_quality",AudioQuality.DEFAULT))),true);}
    private void showPlaybackQuality(){String saved=AudioQuality.normalize(prefs.getString("play_quality",AudioQuality.DEFAULT));LinearLayout header=new LinearLayout(this);header.setOrientation(1);header.setPadding(dp(18),dp(12),dp(18),dp(4));header.addView(text("播放音质",18,Color.WHITE));TextView details=text(qualityReport(),12,Color.LTGRAY);qualityDetails=details;details.setMaxLines(3);details.setEllipsize(android.text.TextUtils.TruncateAt.END);header.addView(details);LinearLayout actions=new LinearLayout(this);Button toneButton=control("音效与均衡器"),sleepButton=control("定时暂停");actions.addView(toneButton,new LinearLayout.LayoutParams(0,dp(38),1));actions.addView(sleepButton,new LinearLayout.LayoutParams(0,dp(38),1));toneButton.setOnClickListener(v->showAudioExperience());sleepButton.setOnClickListener(v->showSleepTimer());header.addView(actions);qualityDialog=new AlertDialog.Builder(this).setCustomTitle(header).setNeutralButton("音量均衡",(dialog,which)->showAudioNormalization()).setSingleChoiceItems(AudioQuality.LABELS,Arrays.asList(AudioQuality.VALUES).indexOf(saved),(dialog,index)->{String chosen=AudioQuality.VALUES[index];prefs.edit().putString("play_quality",chosen).apply();boolean switched=playbackService!=null&&playbackService.changeQuality(chosen);dialog.dismiss();String notice=switched?"正在准备新音质，完成后保留进度切换":playbackSnapshot!=null&&playbackSnapshot.offlineOnly?"在线音质偏好已保存；离线队列保留每首歌曲的缓存音质":playbackSnapshot!=null&&playbackSnapshot.remote?"本机偏好已保存；远程设备音质由设备端控制":playbackSnapshot!=null&&!playbackSnapshot.uri.isEmpty()&&!playbackSnapshot.uri.startsWith("plugin:")?"在线音质偏好已保存；当前文件或直链保持原始音频":"音质偏好已保存；实际结果由音乐源与账号授权决定";Toast.makeText(this,notice,Toast.LENGTH_LONG).show();}).setNegativeButton("关闭",null).create();qualityDialog.show();}

    private ScrollView scrollContent(View content){ScrollView scroll=new ScrollView(this);scroll.addView(content);return scroll;}
    private PlaybackService.Snapshot fullPlayerState(){
        if(playbackService!=null){PlaybackService.Snapshot active=playbackService.snapshot();if(!active.uri.isEmpty())return active;}
        PlaybackService.Snapshot state=new PlaybackService.Snapshot();state.index=current;state.volume=volume==null?80:volume.getProgress();state.shuffle=shuffle;state.repeat=repeat;state.queueSize=tracks.size();state.qualityInfo="音源未报告音质参数";
        if(current>=0&&current<tracks.size()){state.uri=tracks.get(current).toString();state.title=names.get(current);state.track=trackMetadata.get(state.uri);if("plugin".equals(tracks.get(current).getScheme()))state.source=tracks.get(current).getAuthority();}return state;
    }
    private PlayerScreenHost playerHost(){return new PlayerScreenHost(){
            public PlaybackService.Snapshot state(){return fullPlayerState();}
            public Bitmap artwork(String uri){return coverRequest.equals(uri)&&coverArt!=null&&coverArt.getDrawable() instanceof android.graphics.drawable.BitmapDrawable?((android.graphics.drawable.BitmapDrawable)coverArt.getDrawable()).getBitmap():null;}
            public String source(PlaybackService.Snapshot state){PluginManager.PluginInfo p=state.source.isEmpty()?null:sourceInfo(state.source);return state.offlineOnly?"离线缓存":p!=null?p.name:state.uri.startsWith("http")?"直链音频":"本地音乐";}
            public boolean liked(String uri){return liked.contains(uri);}public boolean likePending(String uri){return likePending.contains(uri);}
            public boolean canLike(String value){Uri uri=Uri.parse(value);if(!"plugin".equals(uri.getScheme()))return true;PluginManager.PluginInfo p=sourceInfo(uri.getAuthority());return p!=null&&p.supports(episode(uri)?"likeEpisode":"like");}
            public void toggle(){MainActivity.this.toggle();}public void next(){MainActivity.this.next();}public void previous(){MainActivity.this.previous();}public void seek(int value){seekPlayback(value);}public void modes(boolean shuffled,boolean repeated){shuffle=shuffled;repeat=repeated;updateModes();}
            public void loadLyrics(String uri,NowPlayingDialog page){loadPlayerLyrics(uri,page);}public void pickBackground(){pickPlayerBackground();}public void like(){toggleLike();}public void queue(){showQueue();}public void lyrics(){showLyrics();}public void quality(){showPlaybackQuality();}public void effects(){showAudioExperience();}public void sleep(){showSleepTimer();}public void volume(){showPlayerVolume();}public void comments(){showComments();}
            public boolean devices(){PluginManager.PluginInfo p=sourceInfo(fullPlayerState().source);return fullPlayerState().remote&&p!=null&&p.supports("remoteDevices");}public void showDevices(){PluginManager.PluginInfo p=sourceInfo(fullPlayerState().source);if(p!=null)showRemoteDevices(p);}
            public void loadThemeLyrics(String uri,PlayerLyricsTarget target){loadPlayerLyrics(uri,target);}
            public void useTheme(String id){prefs.edit().putString("player_theme",PlayerThemes.valid(id)).apply();if(themedPlayer!=null)themedPlayer.setTheme(id,true);else{if(nowPlayingDialog!=null)nowPlayingDialog.dismiss();showThemePlayer();}}
            public void themes(){showThemePlayer();themedPlayer.showThemes();}
            public JSONArray queueItems(){return playbackService==null?new JSONArray():playbackService.queueSnapshot();}
            public void queuePlay(int at){if(playbackService!=null)playbackService.playQueueIndex(at);}
            public void queueMove(int from,int to){if(playbackService!=null)playbackService.moveQueue(from,to);}
            public void queueRemove(int at){if(playbackService!=null)playbackService.removeQueue(at);}
            public void queueAdd(){addThemeQueueSong();}
            public void setVolume(int value){setPlaybackVolume(value);}
            public boolean setSpeed(float value){return playbackService!=null&&playbackService.setSpeed(value);}
            public void requestAnalysis(){PlayerAudioPermissions.request(MainActivity.this);}
        };}
    private void showThemePlayer(){if(themedPlayer!=null&&themedPlayer.isShowing())return;ThemedPlayerDialog page=new ThemedPlayerDialog(this,playerHost());themedPlayer=page;page.setOnDismissListener(d->{if(themedPlayer==page)themedPlayer=null;});page.show();}
    private void showNowPlaying(){if(!PlayerThemes.current(prefs).equals("legacy")){showThemePlayer();return;}if(current<0||current>=names.size()){Toast.makeText(this,"请先播放一首歌曲",Toast.LENGTH_SHORT).show();return;}if(nowPlayingDialog!=null&&nowPlayingDialog.isShowing()){nowPlayingDialog.refresh();return;}NowPlayingDialog page=new NowPlayingDialog(this,playerHost());nowPlayingDialog=page;page.setOnDismissListener(d->{if(nowPlayingDialog==page)nowPlayingDialog=null;});page.show();}
    private void addThemeQueueSong(){if(tracks.isEmpty()){pickAudio();return;}new AlertDialog.Builder(this).setTitle("添加歌曲到播放队列").setItems(names.toArray(new String[0]),(d,n)->{try{if(playbackService==null)throw new IOException("播放器尚未连接");String uri=tracks.get(n).toString();playbackService.enqueue(new JSONObject().put("uri",uri).put("title",names.get(n)).put("track",trackMetadata.get(uri)),false);}catch(Exception e){showPluginError(e.getMessage());}}).setNeutralButton("导入本地音乐",(d,w)->pickAudio()).setNegativeButton("取消",null).show();}
    private void pickPlayerBackground(){pendingBackgroundTheme=themedPlayer!=null?themedPlayer.theme():"legacy";Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT);pick.setType("image/*");pick.addCategory(Intent.CATEGORY_OPENABLE);pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);try{startActivityForResult(pick,PICK_PLAYER_BACKGROUND);}catch(ActivityNotFoundException error){Toast.makeText(this,"没有可用的图片选择器",Toast.LENGTH_LONG).show();}}
    private boolean playerLyricsCurrent(String uri,PlayerLyricsTarget page,int request){return !isDestroyed()&&(nowPlayingDialog==page||themedPlayer==page)&&page.isShowing()&&page.trackUri().equals(uri)&&fullPlayerState().uri.equals(uri)&&playerLyricsRequest==request;}
    private void applyPlayerLyrics(String uri,PlayerLyricsTarget page,int request,String raw,boolean save){lyricsExecutor.execute(()->{try{LyricsTimeline timeline=LyricsTimeline.parse(raw);runOnUiThread(()->{if(!playerLyricsCurrent(uri,page,request))return;page.setTimeline(timeline);if(save&&!timeline.lines.isEmpty()){localLyrics.put(uri,raw);saveLocalLyrics();}});}catch(Exception error){runOnUiThread(()->{if(playerLyricsCurrent(uri,page,request))page.setLyricMessage("歌词格式无效，请重新导入");});}});}
    private void loadPlayerLyrics(String uri,PlayerLyricsTarget page){
        final int request=++playerLyricsRequest;if(playerLyricsFetch!=null)playerLyricsFetch.cancel(true);String saved=localLyrics.get(uri);if(saved!=null&&!saved.trim().isEmpty()){applyPlayerLyrics(uri,page,request,saved,false);return;}
        PlaybackService.Snapshot state=fullPlayerState();
        if(loadCachedLyrics(uri,state.requestedQuality,timeline->{
            if(!playerLyricsCurrent(uri,page,request))return;
            if(timeline.lines.isEmpty())loadSourcePlayerLyrics(uri,page,request);
            else page.setTimeline(timeline);
        }))return;
        loadSourcePlayerLyrics(uri,page,request);
    }
    private void loadSourcePlayerLyrics(String uri,PlayerLyricsTarget page,int request){
        PlaybackService.Snapshot state=fullPlayerState();
        if(state.offlineOnly){page.setLyricMessage("暂无离线歌词，可导入");return;}
        String ref=pluginTrackReference(uri);if(ref!=null){String[] parts=ref.split("\\n",2);pluginManager.lyrics(parts[0],parts.length>1?parts[1]:"",(ok,raw)->runOnUiThread(()->{if(!playerLyricsCurrent(uri,page,request))return;if(ok)applyPlayerLyrics(uri,page,request,raw,true);else page.setLyricMessage("暂无歌词，点歌词按钮重试");}));return;}
        String rawTitle=state.title;int cut=rawTitle.indexOf("  ·  ");String title=cut>0?rawTitle.substring(0,cut).trim():rawTitle.trim(),artist=cut>0?rawTitle.substring(cut+4).trim():"";
        playerLyricsFetch=playerLyricsNetwork.submit(()->{try{if(Thread.currentThread().isInterrupted())return;String raw="";if(uri.contains("type=url&id=")){String id=uri.substring(uri.indexOf("id=")+3);int amp=id.indexOf('&');if(amp>=0)id=id.substring(0,amp);raw=readLyricsUrl("https://api.qijieya.cn/meting/?server=netease&type=lrc&id="+URLEncoder.encode(id,"UTF-8"));}if(raw.trim().isEmpty())raw=fetchLrclib(title,artist);String value=raw;runOnUiThread(()->{if(playerLyricsCurrent(uri,page,request))applyPlayerLyrics(uri,page,request,value,true);});}catch(Exception error){runOnUiThread(()->{if(playerLyricsCurrent(uri,page,request))page.setLyricMessage("暂无歌词，点歌词按钮重试");});}});
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] grants){super.onRequestPermissionsResult(request,permissions,grants);PlayerAudioPermissions.permission(this,request,grants);}
    private void showPlayerVolume(){LinearLayout box=new LinearLayout(this);box.setOrientation(1);box.setPadding(dp(20),dp(12),dp(20),dp(8));TextView value=text("播放音量 "+fullPlayerState().volume+"%",16,Color.WHITE);box.addView(value);SeekBar bar=new SeekBar(this);bar.setContentDescription("播放音量");bar.setMax(100);bar.setProgress(fullPlayerState().volume);box.addView(bar);bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){public void onProgressChanged(SeekBar b,int percent,boolean user){if(user){value.setText("播放音量 "+percent+"%");setPlaybackVolume(percent);}}public void onStartTrackingTouch(SeekBar b){}public void onStopTrackingTouch(SeekBar b){}});new AlertDialog.Builder(this).setTitle("播放音量").setView(box).setPositiveButton("完成",null).show();}
    private void pickPluginZip(){Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT);pick.setType("*/*");pick.putExtra(Intent.EXTRA_MIME_TYPES,new String[]{"application/zip","application/x-zip-compressed","application/octet-stream"});pick.addCategory(Intent.CATEGORY_OPENABLE);startActivityForResult(pick,PICK_PLUGIN);}
    private void showPlugins(){
        ArrayList<PluginManager.PluginInfo> infos=pluginManager.list();
        ArrayList<String> rows=new ArrayList<>();
        for(PluginManager.PluginInfo p:infos) rows.add((p.enabled?"已启用  ":"已停用  ")+p.summary());
        if(rows.isEmpty()) rows.add("暂无插件");
        ListView lv=new ListView(this);
        lv.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,rows));
        AlertDialog d=new AlertDialog.Builder(this).setTitle("插件").setView(lv).setPositiveButton("安装 GitHub 插件",null).setNeutralButton("插件市场",null).setNegativeButton("关闭",null).create();
        lv.setOnItemClickListener((parent,v,pos,id)->{
            if(pos>=infos.size()) return;
            d.dismiss();
            showPluginDetail(infos.get(pos));
        });
        d.setOnShowListener(x->{
            d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{
                d.dismiss();final EditText input=new EditText(this);
                input.setSingleLine(true);
                input.setHint("owner/repo 或 GitHub 地址");
                AlertDialog install=new AlertDialog.Builder(this).setTitle("安装插件").setView(input).setNeutralButton("导入 ZIP",(dialog,which)->pickPluginZip()).setNegativeButton("取消",null).setPositiveButton("安装",(a,b)->{
                    Toast.makeText(this,"正在安装插件…",Toast.LENGTH_SHORT).show();
                    pluginManager.installFromGitHub(input.getText().toString(),(ok,msg)->runOnUiThread(()->{
                        Toast.makeText(this,msg,Toast.LENGTH_LONG).show();
                        if(ok){refreshSourceTabs();showPlugins();}
                    }));
                }).create();
                install.show();
            });
            d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{d.dismiss();showPluginMarket();});
        });
        d.show();
    }
    private void showPluginMarket(){
        ArrayList<String[]> data=new ArrayList<>();JSONArray catalog=pluginManager.marketSnapshot();for(int i=0;i<catalog.length();i++){JSONObject item=catalog.optJSONObject(i);if(item!=null)data.add(new String[]{item.optString("name"),item.optString("repo"),item.optString("description"),item.isNull("stars")?"":item.optString("stars","")});}ArrayList<View> cards=new ArrayList<>();

        LinearLayout list=new LinearLayout(this);list.setOrientation(LinearLayout.VERTICAL);list.setPadding(dp(12),dp(8),dp(12),dp(8));
        EditText filter=new EditText(this);filter.setSingleLine(true);filter.setHint("搜索 "+data.size()+" 个插件");list.addView(filter);
        for(String[] item:data){
            LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);card.setPadding(dp(16),dp(14),dp(16),dp(14));card.setBackground(bg(Color.rgb(35,29,43),18));
            LinearLayout.LayoutParams cp=new LinearLayout.LayoutParams(-1,dp(268));cp.setMargins(0,dp(7),0,dp(7));list.addView(card,cp);cards.add(card);
            LinearLayout header=new LinearLayout(this);header.setGravity(Gravity.CENTER_VERTICAL);
            TextView icon=text(item[0].substring(0,1).toUpperCase(),24,Color.WHITE);icon.setGravity(Gravity.CENTER);icon.setBackground(bg(Color.rgb(119,78,151),18));header.addView(icon,new LinearLayout.LayoutParams(dp(56),dp(56)));
            LinearLayout titleBox=new LinearLayout(this);titleBox.setOrientation(LinearLayout.VERTICAL);titleBox.setPadding(dp(12),0,dp(4),0);TextView name=text(item[0],20,Color.WHITE);name.setTypeface(null,1);titleBox.addView(name,new LinearLayout.LayoutParams(-1,dp(29)));TextView repo=text(item[1],13,Color.rgb(185,170,195));titleBox.addView(repo,new LinearLayout.LayoutParams(-1,dp(25)));header.addView(titleBox,new LinearLayout.LayoutParams(0,dp(56),1));
            TextView stars=text(item[3].isEmpty()?"":"★ "+item[3],14,Color.rgb(205,195,215));stars.setGravity(Gravity.TOP|Gravity.RIGHT);header.addView(stars,new LinearLayout.LayoutParams(dp(58),dp(28)));card.addView(header);
            TextView desc=text(item[2],14,Color.rgb(220,210,225));desc.setMaxLines(3);desc.setEllipsize(android.text.TextUtils.TruncateAt.END);desc.setPadding(0,dp(10),0,dp(7));card.addView(desc,new LinearLayout.LayoutParams(-1,dp(62)));
            JSONObject audit=pluginManager.marketCheck(item[1]);TextView compatibility=text(PluginManager.checkSummary(audit),13,Color.rgb(210,190,225));compatibility.setMaxLines(2);card.addView(compatibility,new LinearLayout.LayoutParams(-1,dp(40)));compatibility.setOnClickListener(view->showMarketCheck(item[0],audit));
            LinearLayout buttons=new LinearLayout(this);buttons.setGravity(Gravity.CENTER_VERTICAL);Button install=control("↓  安装");install.setTextSize(14);install.setTextColor(Color.WHITE);install.setBackground(bg(Color.rgb(210,54,68),22));buttons.addView(install,new LinearLayout.LayoutParams(0,dp(44),1));Button github=control("GitHub");github.setTextSize(14);github.setTextColor(Color.WHITE);github.setBackground(bg(Color.rgb(61,52,70),22));LinearLayout.LayoutParams gp=new LinearLayout.LayoutParams(0,dp(44),1);gp.setMargins(dp(10),0,0,0);buttons.addView(github,gp);card.addView(buttons);
            String repoName=item[1];install.setOnClickListener(v->{Toast.makeText(this,"正在安装 "+item[0]+"…",Toast.LENGTH_SHORT).show();pluginManager.installFromGitHub(repoName,(ok,msg)->runOnUiThread(()->{if(ok)refreshSourceTabs();else showPluginError(msg);Toast.makeText(this,msg,Toast.LENGTH_LONG).show();}));});github.setOnClickListener(v->{try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://github.com/"+repoName)));}catch(Exception ignored){}});
        }
        filter.addTextChangedListener(new TextWatcher(){public void beforeTextChanged(CharSequence x,int a,int c,int d){}public void afterTextChanged(Editable e){}public void onTextChanged(CharSequence x,int a,int before,int count){String q=x.toString().toLowerCase(Locale.ROOT);for(int i=0;i<data.size();i++){String[] item=data.get(i);cards.get(i).setVisibility((item[0]+item[1]+item[2]).toLowerCase(Locale.ROOT).contains(q)?View.VISIBLE:View.GONE);}}});ScrollView scroll=new ScrollView(this);scroll.addView(list);AlertDialog market=new AlertDialog.Builder(this).setTitle("插件市场 · "+data.size()).setView(scroll).setNeutralButton("刷新目录",null).setNegativeButton("关闭",null).create();market.setOnShowListener(d->market.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->{market.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);pluginManager.refreshMarket((ok,msg)->runOnUiThread(()->{if(ok){market.dismiss();showPluginMarket();}else{market.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(true);showPluginError(msg);}}));}));market.show();
    }
    private void showMarketCheck(String name,JSONObject audit){
        StringBuilder report=new StringBuilder(PluginManager.checkSummary(audit));
        if(audit!=null){report.append("\n\n这份记录使用测试环境的匿名账号状态，仅检查歌曲样本。当前手机的账号和服务器需在安装后单独检查。\n");for(String key:new String[]{"detail","searchDetail","streamDetail","auditError"}){String detail=audit.optString(key);if(!detail.isEmpty())report.append("\n").append(detail);}if(audit.has("commit"))report.append("\n\n检查版本：").append(audit.optString("commit").substring(0,Math.min(12,audit.optString("commit").length())));}
        new AlertDialog.Builder(this).setTitle(name+" · 安卓检查结果").setMessage(report.toString()).setPositiveButton("知道了",null).show();
    }
    private void showPluginDetail(PluginManager.PluginInfo p){
        String state=p.enabled?"已启用":"已停用";
        ArrayList<String> actions=new ArrayList<>();ArrayList<Integer> codes=new ArrayList<>();if(p.supports("home")){actions.add("打开插件主页");codes.add(0);}if(!p.navigationPages.isEmpty()){actions.add("插件导航");codes.add(1);}if(p.supports("playlists")){actions.add("插件歌单");codes.add(2);}if(p.supports("account")||p.supports("signIn")){actions.add("插件账号");codes.add(3);}actions.add(p.enabled?"停用插件":"启用插件");codes.add(4);actions.add("网络权限与设置");codes.add(5);if(p.supports("remoteDevices")){actions.add("播放设备");codes.add(8);}actions.add("检查插件可用性");codes.add(9);actions.add("修复/更新插件");codes.add(7);actions.add("删除插件");codes.add(6);
        new AlertDialog.Builder(this).setTitle(p.name+" · "+p.version+" · "+state).setItems(actions.toArray(new String[0]),(d,index)->{int w=codes.get(index);if(w==0)openSource(p,"home",new JSONObject(),p.name);else if(w==1)showPluginNavigation(p);else if(w==2)showPluginPlaylists(p);else if(w==3)showPluginAccount(p);else if(w==4){pluginManager.setEnabled(p,!p.enabled);refreshSourceTabs();}else if(w==5)showPluginSettings(p);else if(w==8)showRemoteDevices(p);else if(w==9)new PluginCheckDialog(this,pluginManager,p,()->showPluginAccount(p),()->showPluginSettings(p),track->playPluginTrack(p,track),this::fullPlayerState).show();else if(w==7){if(p.repository.isEmpty()||p.repository.equals("local")){pickPluginZip();return;}Toast.makeText(this,"正在下载完整插件包",Toast.LENGTH_SHORT).show();pluginManager.installFromGitHub(p.repository,(ok,message)->runOnUiThread(()->{if(ok){refreshSourceTabs();showPlugins();}else showPluginError(message);}));}else{pluginManager.remove(p);refreshSourceTabs();}}).setNegativeButton("关闭",null).show();
    }

    private void showPluginSettings(PluginManager.PluginInfo source){new SourceSettings(this,pluginManager,source).show();}
    private void showPluginSettings(PluginManager.PluginInfo source,Runnable retry){new SourceSettings(this,pluginManager,source,()->{if(sourceInfo(source.id)!=null)retry.run();}).show();}
    private void showPluginNavigation(PluginManager.PluginInfo source){
        if(source.navigationPages.isEmpty()){showPluginError("此插件没有自定义导航");return;}String[] labels=source.navigationPages.keySet().toArray(new String[0]);new AlertDialog.Builder(this).setTitle(source.name+" · 导航").setItems(labels,(dialog,index)->{String target=source.navigationPages.get(labels[index]);if(target==null||target.isEmpty())target="home";boolean builtin=Arrays.asList("home","liked","savedAlbums","playlists","shows","stations","recent").contains(target);openSource(source,builtin?target:"browse",builtin?SourceBrowser.arg("offset",0):SourceBrowser.arg("page",target),labels[index]);}).setNegativeButton("关闭",null).show();
    }
    private void showPluginBuiltin(PluginManager.PluginInfo source,String target){openSource(source,target,SourceBrowser.arg("offset",0),target);}
    private void showPluginChoice(PluginManager.PluginInfo p,String title,ArrayList<String> rows,ArrayList<String> ids,String function){
        if(rows.isEmpty()){showPluginError("暂无内容");return;}ListView lv=new ListView(this);lv.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,rows));AlertDialog d=new AlertDialog.Builder(this).setTitle(p.name+" · "+title).setView(lv).setNegativeButton("关闭",null).create();lv.setOnItemClickListener((parent,v,pos,id)->{d.dismiss();try{JSONObject args=new JSONObject().put("id",ids.get(pos));if("show".equals(function))args.put("offset",0);pluginManager.export(p.id,function,args,(ok,value)->runOnUiThread(()->{if("stationNext".equals(function))showPluginTrackResult(p,title,ok,value);else showPluginEpisodeResult(p,title,ok,value);}));}catch(Exception e){showPluginError("插件参数错误");}});d.show();
    }
    private void showPluginEpisodeResult(PluginManager.PluginInfo p,String title,boolean ok,String raw){if(!ok){showPluginError(raw);return;}try{JSONObject root=new JSONObject(raw);JSONArray a=root.optJSONArray("episodes");if(a==null)a=root.optJSONArray("tracks");if(a==null){showPluginPage(p,true,raw);return;}showPluginTrackResult(p,title,true,new JSONObject().put("tracks",a).toString());}catch(Exception e){showPluginError("播客内容解析失败");}}
    private void showPluginTrackResult(PluginManager.PluginInfo p,String title,boolean ok,String raw){if(!ok){showPluginError(raw);return;}try{JSONArray a;try{a=new JSONArray(raw);}catch(Exception e){JSONObject root=new JSONObject(raw);a=root.optJSONArray("tracks");if(a==null)a=root.optJSONArray("episodes");}if(a==null||a.length()==0){showPluginError("暂无歌曲");return;}ArrayList<String> rows=new ArrayList<>();ArrayList<String> ids=new ArrayList<>();ArrayList<String> pics=new ArrayList<>();ArrayList<JSONObject> records=new ArrayList<>();for(int i=0;i<a.length();i++){JSONObject t=a.optJSONObject(i);if(t==null)continue;String name=t.optString("name",t.optString("title","歌曲"));String artist=t.optString("artist","");JSONArray artists=t.optJSONArray("artists");if(artist.isEmpty()&&artists!=null&&artists.length()>0){JSONObject ar=artists.optJSONObject(0);if(ar!=null)artist=ar.optString("name","");}rows.add(name+(artist.isEmpty()?"":"  ·  "+artist));ids.add(t.optString("id",""));String pic=t.optString("imageUrl","");if(pic.isEmpty()){JSONObject album=t.optJSONObject("album");if(album!=null)pic=album.optString("imageUrl","");}pics.add(pic);records.add(t);}ListView lv=new ListView(this);lv.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,rows));AlertDialog d=new AlertDialog.Builder(this).setTitle(p.name+" · "+title).setView(lv).setNegativeButton("关闭",null).create();lv.setOnItemClickListener((parent,v,pos,id)->{d.dismiss();try{Uri u=new Uri.Builder().scheme("plugin").authority(p.id).appendQueryParameter("id",ids.get(pos)).build();trackMetadata.put(u.toString(),records.get(pos));saveTrackMetadata();pluginTrackRefs.put(u.toString(),p.id+"\n"+ids.get(pos));addRemote(u,rows.get(pos),pics.get(pos));playIndex(tracks.indexOf(u));}catch(Exception e){showPluginError("播放参数错误");}});d.show();}catch(Exception e){showPluginError("插件歌曲解析失败");}}
    void saveLoginQrDocument(Bitmap bitmap){saveLoginQrDocument(bitmap,null);}
    void saveLoginQrDocument(Bitmap bitmap,Runnable saved){if(pendingLoginQr!=null)pendingLoginQr.recycle();pendingLoginQr=bitmap.copy(Bitmap.Config.ARGB_8888,false);pendingLoginQrSaved=saved;Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("image/png").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"MyGo-login.png");startActivityForResult(intent,SAVE_LOGIN_QR);}
    private boolean networkError(String message,Runnable retry){
        if(message==null||!message.startsWith("@mygo:network:"))return false;int newline=message.indexOf('\n');if(newline<0)return false;String id=message.substring("@mygo:network:".length(),newline);PluginManager.PluginInfo source=sourceInfo(id);if(source==null)return false;
        new AlertDialog.Builder(this).setTitle(source.name+" · 需要网络授权").setMessage(message.substring(newline+1)).setPositiveButton("允许并继续",(d,w)->pluginManager.authorizeNetwork(id,(ok,raw)->{if(isFinishing()||isDestroyed())return;if(ok){if(retry!=null)retry.run();else if(sourceBrowser!=null&&sourceBrowser.active()&&sourceBrowser.sourceId().equals(id))sourceBrowser.reload();else selectSource(source);}else if(!"已取消网络授权".equals(raw))showPluginError(raw);})).setNeutralButton("权限设置",(d,w)->{if(retry==null)showPluginSettings(source);else showPluginSettings(source,retry);}).setNegativeButton("关闭",null).show();return true;
    }
    private void showPluginError(String message){if(isFinishing()||isDestroyed()||"已取消网络授权".equals(message))return;if(networkError(message,null))return;String value=message==null||message.isEmpty()?"插件接口调用失败":message;boolean login=value.startsWith("@mygo:signIn:"),setup=value.startsWith("@mygo:setup:");if(login||setup){int newline=value.indexOf('\n');String prefix=login?"@mygo:signIn:":"@mygo:setup:";String id=newline<0?"":value.substring(prefix.length(),newline);PluginManager.PluginInfo selected=null;for(PluginManager.PluginInfo p:pluginManager.list())if(p.id.equals(id)){selected=p;break;}if(selected!=null){final PluginManager.PluginInfo source=selected;new AlertDialog.Builder(this).setTitle(login?source.name+" · 需要登录":source.name+" · 需要配置").setMessage(value.substring(newline+1)).setPositiveButton(login?"登录":"打开设置",(dialog,which)->{if(login)startPluginSignIn(source);else showPluginSettings(source);}).setNegativeButton("关闭",null).show();return;}}new AlertDialog.Builder(this).setTitle("插件提示").setMessage(value).setPositiveButton("关闭",null).show();}
    private void startPluginSignIn(PluginManager.PluginInfo plugin){startPluginSignIn(plugin,null);}
    private void startPluginSignIn(PluginManager.PluginInfo plugin,Runnable retry){Toast.makeText(this,"正在准备插件登录",Toast.LENGTH_SHORT).show();pluginManager.export(plugin.id,"signIn",new JSONObject(),(ok,raw)->runOnUiThread(()->{if(isFinishing()||isDestroyed())return;if(ok){Toast.makeText(this,"登录成功",Toast.LENGTH_LONG).show();if(retry!=null)retry.run();else showPluginAccount(plugin);}else if(!"插件已关闭".equals(raw)&&!"已取消登录".equals(raw))showPluginError(raw);}));}

    private PluginManager.PluginInfo sourceInfo(String id){for(PluginManager.PluginInfo source:pluginManager.list())if(source.enabled&&source.id.equals(id))return source;return null;}
    private void showSourcePlaybackError(String source,String raw,Runnable retry){showSourceError(source,raw,"播放失败",retry);}
    private void showSourceError(String source,String raw,String operation,Runnable retry){if("已取消网络授权".equals(raw)||isFinishing()||isDestroyed())return;if(networkError(raw,retry))return;PluginManager.PluginInfo plugin=sourceInfo(source);if(plugin==null){showPluginError(raw);return;}String message=raw==null?"插件播放失败":raw;String prefix="@mygo:signIn:"+source+"\n",setup="@mygo:setup:"+source+"\n";if(message.startsWith(setup)){new AlertDialog.Builder(this).setTitle(plugin.name+" · 需要配置").setMessage(message.substring(setup.length())).setPositiveButton("打开设置",(dialog,which)->showPluginSettings(plugin,retry)).setNegativeButton("关闭",null).show();return;}if(message.startsWith("@mygo:setup:")){showPluginError(message);return;}if(message.startsWith(prefix))message=message.substring(prefix.length());final String detail=message;AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle(plugin.name+" · "+operation).setMessage(detail).setNegativeButton("关闭",null).setNeutralButton("重试",(dialog,which)->retry.run());if(plugin.supports("signIn"))builder.setPositiveButton("登录后重试",(dialog,which)->startPluginSignIn(plugin,retry));builder.show();}
    private void showPluginAccount(PluginManager.PluginInfo p){
        if(!p.supports("account")&&!p.supports("signIn")){Toast.makeText(this,"这个音乐源不需要账号登录",Toast.LENGTH_LONG).show();return;}
        if(!p.supports("account")){showPluginAccountDialog(p,true,"null");return;}pluginManager.export(p.id,"account",new JSONObject(),(ok,value)->runOnUiThread(()->showPluginAccountDialog(p,ok,value)));
    }
    private void showPluginAccountDialog(PluginManager.PluginInfo p,boolean ok,String value){if(isFinishing()||isDestroyed()||"已取消网络授权".equals(value))return;if(!ok&&networkError(value,()->showPluginAccount(p)))return;
        boolean signed=false;String accountPage="";String body="插件账号接口不可用";
        if(ok){body="当前未登录";try{if(value!=null&&!value.trim().isEmpty()&&!"null".equals(value)){JSONObject a=new JSONObject(value);String id=a.optString("id","");String name=a.optString("name","");if(!id.isEmpty()||!name.isEmpty()){signed=true;accountPage=a.optString("page","");body="已登录"+(name.isEmpty()?"":"："+name)+(id.isEmpty()?"":"\n账号 ID："+id);}}}catch(Exception ignored){body=value;}}
        if(!signed&&!p.supports("signIn"))body+="\n此插件没有提供扫码登录，可在账号设置中配置它支持的参数。";if(!signed&&p.qqWebLogin)body+="\n默认打开QQ音乐官网。平台要求摄像头扫码时，相册识别不能完成授权。";final boolean loggedIn=signed; final String myPage=accountPage;AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle(p.name+" · 账号").setMessage(body).setPositiveButton(loggedIn&&p.supports("signOut")?"退出登录":!loggedIn&&p.supports("signIn")?"登录":"账号设置",null).setNegativeButton("关闭",null);if(loggedIn&&!myPage.isEmpty()&&p.supports("browse"))builder.setNeutralButton("我的主页",(dialog,which)->openSource(p,"browse",SourceBrowser.arg("page",myPage),"我的主页"));final AlertDialog d=builder.create();
        d.setOnShowListener(x->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{d.dismiss();if(loggedIn&&p.supports("signOut")){pluginManager.export(p.id,"signOut",new JSONObject(),(done,result)->runOnUiThread(()->Toast.makeText(this,done?"已退出插件账号":result,Toast.LENGTH_SHORT).show()));}else if(!loggedIn&&p.supports("signIn"))startPluginSignIn(p);else showPluginSettings(p);}));d.show();
    }
    private void addCurrentToSourcePlaylist(){if(current<0||current>=tracks.size())return;Uri track=tracks.get(current);if(!"plugin".equals(track.getScheme())){showPluginError("此歌曲不属于插件音乐源");return;}String source=track.getAuthority();pluginManager.export(source,"playlists",new JSONObject(),(ok,raw)->runOnUiThread(()->{if(!ok){showPluginError(raw);return;}try{JSONArray a=new JSONArray(raw);ArrayList<String> names=new ArrayList<>(),ids=new ArrayList<>();for(int i=0;i<a.length();i++){JSONObject item=a.getJSONObject(i);if(item.optBoolean("mine")&&!item.optBoolean("fixed")){names.add(item.optString("name"));ids.add(item.optString("id"));}}if(ids.isEmpty()){showPluginError("请先在这个音乐源创建自己的歌单");return;}new AlertDialog.Builder(this).setTitle("加入来源歌单").setItems(names.toArray(new String[0]),(d,w)->{try{pluginManager.export(source,"addToPlaylist",new JSONObject().put("id",ids.get(w)).put("trackIds",new JSONArray().put(track.getQueryParameter("id"))),(done,result)->runOnUiThread(()->{if(done)Toast.makeText(this,"已加入来源歌单",Toast.LENGTH_SHORT).show();else showPluginError(result);}));}catch(Exception e){showPluginError(e.getMessage());}}).setNegativeButton("取消",null).show();}catch(Exception e){showPluginError("歌单结果解析失败");}}));}
    private void playPluginTrack(PluginManager.PluginInfo source,JSONObject track){String id=track.optString("id");if(id.isEmpty()){showPluginError("歌曲缺少标识");return;}Uri uri=new Uri.Builder().scheme("plugin").authority(source.id).appendQueryParameter("id",id).build();String name=track.optString("name",track.optString("title","歌曲"));JSONArray artists=track.optJSONArray("artists");if(artists!=null&&artists.length()>0&&artists.optJSONObject(0)!=null)name+="  ·  "+artists.optJSONObject(0).optString("name");String image=track.optString("imageUrl");if(image.isEmpty()&&track.optJSONObject("album")!=null)image=track.optJSONObject("album").optString("imageUrl");trackMetadata.put(uri.toString(),track);saveTrackMetadata();pluginTrackRefs.put(uri.toString(),source.id+"\n"+id);addRemote(uri,name,image);playIndex(tracks.indexOf(uri));}
    private SourcePlaylists sourcePlaylists(){return new SourcePlaylists(this,pluginManager,new SourcePlaylists.Listener(){public void error(String message){showPluginError(message);}public void play(PluginManager.PluginInfo source,String title,JSONObject track){playPluginTrack(source,track);}public String currentId(String source){if(current<0||current>=tracks.size())return "";Uri track=tracks.get(current);String id=track.getQueryParameter("id");return "plugin".equals(track.getScheme())&&source.equals(track.getAuthority())&&id!=null?id:"";}});}
    private void showPluginPlaylists(PluginManager.PluginInfo source){sourcePlaylists().show(source);}
    private void showPluginPage(PluginManager.PluginInfo p,boolean ok,String raw){
        if(!ok){showPluginError(raw);return;}try{JSONObject page=new JSONObject(raw);if(landscapeGrid!=null){ensureSourceBrowser();showSourceContent();landscapeSource=p.id;prefs.edit().putString("selected_source",p.id).apply();refreshSourceTabs();sourceBrowser.showExternal(p,page);return;}LinearLayout box=new LinearLayout(this);box.setOrientation(1);box.setPadding(dp(12),dp(8),dp(12),dp(8));String subtitle=page.optString("subtitle","");if(!subtitle.isEmpty())box.addView(text(subtitle,14,Color.LTGRAY));JSONArray sections=page.optJSONArray("sections");if(sections==null){if(page.has("tracks")){showPluginTrackResult(p,page.optString("title",p.name),true,raw);return;}throw new Exception("插件没有返回页面内容");}for(int i=0;i<sections.length();i++){JSONObject section=sections.getJSONObject(i);if(section.has("title"))box.addView(text(section.optString("title"),18,Color.WHITE));for(String kind:new String[]{"tracks","albums","playlists","artists","links"}){JSONArray items=section.optJSONArray(kind);if(items==null)continue;for(int j=0;j<items.length();j++){JSONObject item=items.optJSONObject(j);if(item==null)continue;Button button=landscapeButton(item.optString("name",item.optString("title","内容")));button.setGravity(Gravity.LEFT|Gravity.CENTER_VERTICAL);box.addView(button,new LinearLayout.LayoutParams(-1,dp(48)));button.setOnClickListener(v->{try{if(kind.equals("tracks")){showPluginTrackResult(p,"歌曲",true,new JSONObject().put("tracks",new JSONArray().put(item)).toString());return;}if(kind.equals("links")){pluginManager.page(p.id,"browse",item.optString("page"),(loaded,value)->runOnUiThread(()->showPluginPage(p,loaded,value)));return;}if(kind.equals("playlists")){sourcePlaylists().open(p,item);return;}String fn=kind.equals("albums")?"album":"artist";pluginManager.export(p.id,fn,new JSONObject().put("id",item.optString("id")),(loaded,value)->runOnUiThread(()->showPluginTrackResult(p,button.getText().toString(),loaded,value)));}catch(Exception e){showPluginError(e.getMessage());}});}}String more=section.optString("morePage","");if(!more.isEmpty()){Button button=landscapeButton("查看更多");box.addView(button);button.setOnClickListener(v->pluginManager.page(p.id,"browse",more,(loaded,value)->runOnUiThread(()->showPluginPage(p,loaded,value))));}}ScrollView scroll=new ScrollView(this);scroll.addView(box);new AlertDialog.Builder(this).setTitle(page.optString("title",p.name)).setView(scroll).setNegativeButton("关闭",null).show();}catch(Exception e){showPluginError("插件页面解析失败："+e.getMessage());}
    }
    private void showMore(){new AlertDialog.Builder(this).setTitle("内容浏览").setItems(new String[]{"推荐","评论","歌手","专辑","播客","最近播放","插件","账号与设置","备份与恢复","播放主题"},(d,w)->{if(w==0)showRecommendations();else if(w==1)showComments();else if(w==2)showArtists();else if(w==3)showAlbums();else if(w==4)showPodcast();else if(w==5)showRecent();else if(w==6)showPlugins();else if(w==7)showAccountSettings();else if(w==8)showBackup();else{showThemePlayer();themedPlayer.showThemes();}}).setNegativeButton("关闭",null).show();}
    private void loadTrackMetadata(){try{JSONObject values=new JSONObject(prefs.getString("track_metadata","{}"));for(Iterator<String> keys=values.keys();keys.hasNext();){String key=keys.next();JSONObject value=values.optJSONObject(key);if(value!=null)trackMetadata.put(key,value);}}catch(Exception ignored){}}
    private void saveTrackMetadata(){try{JSONObject values=new JSONObject();for(Map.Entry<String,JSONObject> entry:trackMetadata.entrySet())values.put(entry.getKey(),entry.getValue());prefs.edit().putString("track_metadata",values.toString()).apply();}catch(Exception ignored){}}
    private boolean episode(Uri uri){JSONObject value=trackMetadata.get(uri.toString());return value!=null&&!value.optString("showId").isEmpty();}
    private void loadCovers(){try{JSONObject o=new JSONObject(prefs.getString("covers","{}"));java.util.Iterator<String> it=o.keys();while(it.hasNext()){String k=it.next();covers.put(k,o.optString(k,""));}}catch(Exception ignored){}}
    private void saveCovers(){try{JSONObject o=new JSONObject();for(String k:covers.keySet())o.put(k,covers.get(k));prefs.edit().putString("covers",o.toString()).apply();}catch(Exception ignored){}}
    private void loadLocalLyrics(){try{JSONObject o=new JSONObject(prefs.getString("local_lyrics","{}"));java.util.Iterator<String> it=o.keys();while(it.hasNext()){String k=it.next();localLyrics.put(k,o.optString(k,""));}}catch(Exception ignored){}}
    private void saveLocalLyrics(){try{JSONObject o=new JSONObject();for(String k:localLyrics.keySet())o.put(k,localLyrics.get(k));prefs.edit().putString("local_lyrics",o.toString()).apply();}catch(Exception ignored){}}
    private void readLocalLyrics(Uri uri){
        final String target=pendingLyricUri!=null?pendingLyricUri:current>=0&&current<tracks.size()?tracks.get(current).toString():null;pendingLyricUri=null;
        if(uri==null||target==null)return;
        try(InputStream input=getContentResolver().openInputStream(uri)){
            if(input==null)throw new IOException();ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] buffer=new byte[4096];int count;
            while((count=input.read(buffer))>0){if(bytes.size()+count>LyricsTimeline.MAX_INPUT)throw new IOException("歌词文件超过 2 MB");bytes.write(buffer,0,count);}
            String raw=new String(bytes.toByteArray(),"UTF-8");LyricsTimeline parsed=LyricsTimeline.parse(raw);if(parsed.lines.isEmpty())throw new IOException("没有可用的歌词文字");
            localLyrics.put(target,raw);saveLocalLyrics();Toast.makeText(this,"本地歌词已导入",Toast.LENGTH_SHORT).show();
            if(current>=0&&current<tracks.size()&&target.equals(tracks.get(current).toString()))showLyricsText(names.get(current),raw);
        }catch(Exception error){Toast.makeText(this,"歌词文件读取失败："+error.getMessage(),Toast.LENGTH_LONG).show();}
    }
    private void updateLyricsArtwork(){if(lyricsStage==null)return;Bitmap bitmap=null;if(coverRequest.equals(lyricsStage.trackUri)&&coverArt!=null&&coverArt.getDrawable() instanceof android.graphics.drawable.BitmapDrawable)bitmap=((android.graphics.drawable.BitmapDrawable)coverArt.getDrawable()).getBitmap();lyricsStage.setArtwork(bitmap);}
    private void loadCover(Uri uri){
        if(coverArt==null)return;String request=uri.toString();coverRequest=request;coverArt.setTag(null);coverArt.setImageResource(com.mygo.music.R.drawable.ic_launcher);updateLyricsArtwork();String cu=covers.get(request);
        if(cu!=null&&cu.startsWith("http")){loadGridArtwork(coverArt,cu,artworkSource(uri));return;}
        artworkExecutor.execute(()->{try{Bitmap bitmap=null;if(cu!=null&&!cu.isEmpty())try(InputStream input=new URL(cu).openStream()){bitmap=BitmapFactory.decodeStream(input);}else{MediaMetadataRetriever retriever=new MediaMetadataRetriever();try{retriever.setDataSource(this,uri);byte[] data=retriever.getEmbeddedPicture();if(data!=null)bitmap=BitmapFactory.decodeByteArray(data,0,data.length);}finally{retriever.release();}}Bitmap result=bitmap;if(result!=null)runOnUiThread(()->{if(!isDestroyed()&&coverRequest.equals(request)){coverArt.setImageBitmap(result);updateLyricsArtwork();}});}catch(Exception ignored){}});
    }

    private void addRemote(Uri u,String name,String pic){runOnUiThread(()->{if(tracks.contains(u))return;tracks.add(u);names.add(name);if(pic!=null&&!pic.isEmpty())covers.put(u.toString(),pic);saveLibrary();saveCovers();adapter.notifyDataSetChanged();refreshLandscapeGrid();if(headingView!=null)headingView.setText("本地歌曲  ·  "+names.size());});}
    private void loadComments(){try{JSONObject all=new JSONObject(prefs.getString("comments","{}"));java.util.Iterator<String> it=all.keys();while(it.hasNext()){String k=it.next();JSONArray a=all.getJSONArray(k);ArrayList<String> v=new ArrayList<>();for(int i=0;i<a.length();i++)v.add(a.getString(i));comments.put(k,v);}}catch(Exception ignored){}}
    private void saveComments(){try{JSONObject all=new JSONObject();for(String k:comments.keySet()){JSONArray a=new JSONArray();for(String v:comments.get(k))a.put(v);all.put(k,a);}prefs.edit().putString("comments",all.toString()).apply();}catch(Exception ignored){}}
    private void showRecommendations(){if(names.isEmpty()){Toast.makeText(this,"添加一些歌曲后才能生成推荐",Toast.LENGTH_SHORT).show();return;}ArrayList<String> ns=new ArrayList<>(names);Collections.shuffle(ns);ListView lv=new ListView(this);lv.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,ns));AlertDialog d=new AlertDialog.Builder(this).setTitle("推荐给你").setView(lv).setNegativeButton("关闭",null).create();lv.setOnItemClickListener((p,v,pos,id)->{String n=ns.get(pos);playIndex(names.indexOf(n));d.dismiss();});d.show();}
    // Legacy direct URLs can legitimately retain a plugin origin; empty-origin refs are invalid.
    private String pluginTrackReference(String uri){String ref=pluginTrackRefs.get(uri);if(ref==null)return null;int split=ref.indexOf('\n');if(split<=0||split==ref.length()-1){pluginTrackRefs.remove(uri);return null;}return ref;}
    private void showComments(){
        if(current<0||current>=tracks.size()){Toast.makeText(this,"请先播放一首歌曲",Toast.LENGTH_SHORT).show();return;}
        String key=tracks.get(current).toString(); String pluginRef=pluginTrackReference(key);
        if(pluginRef!=null){String[] parts=pluginRef.split("\\n",2);showPluginComments(parts[0],parts.length>1?parts[1]:"",names.get(current));return;}
        ArrayList<String> list=comments.get(key);if(list==null){list=new ArrayList<>();comments.put(key,list);}final ArrayList<String> rows=list;ListView lv=new ListView(this);lv.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,rows));AlertDialog d=new AlertDialog.Builder(this).setTitle(names.get(current)+" · 评论").setView(lv).setPositiveButton("写评论",null).setNegativeButton("关闭",null).create();d.setOnShowListener(x->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v->{final EditText input=new EditText(this);input.setHint("写下评论");new AlertDialog.Builder(this).setTitle("发表评论").setView(input).setNegativeButton("取消",null).setPositiveButton("发布",(a,b)->{String t=input.getText().toString().trim();if(!t.isEmpty()){rows.add(t);saveComments();lv.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,rows));}}).show();}));d.show();
    }
    private void showSourceTrackActions(PluginManager.PluginInfo source,JSONObject track){
        ArrayList<String> labels=new ArrayList<>(),actions=new ArrayList<>();labels.add("下一首播放");actions.add("next");labels.add("添加到队尾");actions.add("append");
        JSONObject album=track.optJSONObject("album");JSONArray artists=track.optJSONArray("artists");if(album!=null&&!album.optString("id").isEmpty()&&source.supports("album")){labels.add("查看专辑");actions.add("album");}if(artists!=null&&artists.length()>0&&source.supports("artist")){labels.add("查看歌手");actions.add("artist");}if(!track.optString("showId").isEmpty()&&source.supports("show")){labels.add("查看播客");actions.add("show");}if(source.supports("comments")){labels.add("查看评论");actions.add("comments");}if(source.supports("addToPlaylist")){labels.add("加入来源歌单");actions.add("playlist");}labels.add("分享歌曲");actions.add("share");
        new AlertDialog.Builder(this).setTitle(SourceBrowser.trackName(track)).setItems(labels.toArray(new String[0]),(dialog,index)->{String action=actions.get(index);try{
            if(action.equals("next")||action.equals("append")){Uri uri=new Uri.Builder().scheme("plugin").authority(source.id).appendQueryParameter("id",track.getString("id")).build();trackMetadata.put(uri.toString(),track);saveTrackMetadata();addRemote(uri,SourceBrowser.trackName(track),SourceBrowser.artwork(track));pluginTrackRefs.put(uri.toString(),source.id+"\n"+track.getString("id"));if(playbackService==null)throw new IOException("播放器尚未连接，请稍后重试");playbackService.enqueue(new JSONObject().put("uri",uri.toString()).put("title",SourceBrowser.trackName(track)).put("track",track),action.equals("next"));Toast.makeText(this,"已加入播放队列",Toast.LENGTH_SHORT).show();}
            else if(action.equals("album"))openSource(source,"album",SourceBrowser.arg("id",album.getString("id")),album.optString("name","专辑"));
            else if(action.equals("artist")){ArrayList<String> names=new ArrayList<>();for(int i=0;i<artists.length();i++)names.add(artists.getJSONObject(i).optString("name","歌手"));new AlertDialog.Builder(this).setTitle("选择歌手").setItems(names.toArray(new String[0]),(which,at)->{JSONObject artist=artists.optJSONObject(at);if(artist!=null)openSource(source,"artist",SourceBrowser.arg("id",artist.optString("id")),artist.optString("name","歌手"));}).show();}
            else if(action.equals("show"))openSource(source,"show",SourceBrowser.arg("id",track.getString("showId")),"播客");
            else if(action.equals("comments"))showPluginComments(source.id,track.getString("id"),track.optString("name","歌曲"));
            else if(action.equals("playlist"))sourcePlaylists().addTrack(source,track.getString("id"));
            else{String url=track.optString("url");String value=SourceBrowser.trackName(track)+(url.startsWith("https://")||url.startsWith("http://")?"\n"+url:"");startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,value),"分享歌曲"));}
        }catch(Exception error){showPluginError(error.getMessage());}}).setNegativeButton("关闭",null).show();
    }
    private void showPluginComments(String pluginId,String trackId,String title){
        PluginManager.PluginInfo source=sourceInfo(pluginId);if(source==null){showPluginError("评论来源插件未启用");return;}
        new SourceComments(this,pluginManager,source,trackId,title,new SourceComments.Host(){public void error(String error,Runnable retry){showSourceError(source.id,error,"评论操作失败",retry);}public void image(ImageView view,String address){loadGridArtwork(view,address,source.id);}}).show();
    }
    private void loadRecent(){String raw=prefs.getString("recent","");if(!raw.isEmpty())recentUris.addAll(Arrays.asList(raw.split("\n")));}
    private void saveRecent(){StringJoiner j=new StringJoiner("\n");for(String x:recentUris)j.add(x);prefs.edit().putString("recent",j.toString()).apply();}
    private void showRecent(){ArrayList<String> ns=new ArrayList<>();ArrayList<Integer> ix=new ArrayList<>();for(String u:recentUris){int i=-1;for(int k=0;k<tracks.size();k++)if(tracks.get(k).toString().equals(u)){i=k;break;}if(i>=0){ns.add(names.get(i));ix.add(i);}}if(ns.isEmpty()){Toast.makeText(this,"暂无最近播放",Toast.LENGTH_SHORT).show();return;}ListView lv=new ListView(this);lv.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,ns));AlertDialog d=new AlertDialog.Builder(this).setTitle("最近播放").setView(lv).setNegativeButton("关闭",null).create();lv.setOnItemClickListener((p,v,pos,id)->{d.dismiss();playIndex(ix.get(pos));});d.show();}
    private void showSourceAccounts(){ArrayList<PluginManager.PluginInfo> sources=new ArrayList<>();ArrayList<String> labels=new ArrayList<>();for(PluginManager.PluginInfo source:pluginManager.list())if(source.enabled&&(source.supports("account")||source.supports("signIn"))){sources.add(source);labels.add(source.name);}if(sources.isEmpty()){showPluginError("请先安装并启用支持账号的音乐源插件");return;}new AlertDialog.Builder(this).setTitle("音乐源账号").setItems(labels.toArray(new String[0]),(dialog,index)->showPluginAccount(sources.get(index))).setNegativeButton("关闭",null).show();}
    private void showAccountSettings(){String name=prefs.getString("account_name",""); String info=name.isEmpty()?"当前未设置本地账号":"当前账号："+name; new AlertDialog.Builder(this).setTitle("账号与设置").setMessage(info+"\n\n这里的昵称仅保存在本机。网易云、QQ、酷狗等账号请从音乐源账号登录。\n当前版本："+appVersion()+"\n音频处理：FFmpeg 9.0.2、LAME 3.100。插件解析：Python 3.12.16、yt-dlp、QuickJS。完整源码、许可证及构建说明随安装包提供。").setPositiveButton("音乐源账号",(d,w)->showSourceAccounts()).setNeutralButton(name.isEmpty()?"设置昵称":"修改昵称",(d,w)->{final EditText input=new EditText(this); input.setSingleLine(true); input.setText(name); input.setHint("输入昵称"); new AlertDialog.Builder(this).setTitle("本地账号").setView(input).setNegativeButton("取消",null).setPositiveButton("保存",(x,y)->{String n=input.getText().toString().trim(); if(!n.isEmpty())prefs.edit().putString("account_name",n).apply();}).show();}).setNegativeButton("关闭",null).show();}
    private void showPodcast(){final EditText input=new EditText(this); input.setSingleLine(true); input.setHint("输入播客 RSS 地址"); new AlertDialog.Builder(this).setTitle("添加播客").setView(input).setNegativeButton("取消",null).setPositiveButton("读取",(d,w)->loadPodcast(input.getText().toString().trim())).show();}
    private void loadPodcast(String address){if(address.isEmpty())return; Toast.makeText(this,"正在读取播客…",Toast.LENGTH_SHORT).show(); Executors.newSingleThreadExecutor().execute(()->{try{HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();c.setConnectTimeout(10000);c.setReadTimeout(10000);XmlPullParser p=XmlPullParserFactory.newInstance().newPullParser();p.setInput(c.getInputStream(),"UTF-8");String title="",itemTitle="",audio="";int event;int count=0;while((event=p.next())!=XmlPullParser.END_DOCUMENT&&count<30){if(event==XmlPullParser.START_TAG){String n=p.getName();if("item".equalsIgnoreCase(n)){itemTitle="";audio="";}else if("title".equalsIgnoreCase(n)){String v=p.nextText();if(itemTitle.isEmpty())itemTitle=v;else if(title.isEmpty())title=v;}else if("enclosure".equalsIgnoreCase(n)){audio=p.getAttributeValue(null,"url");} }else if(event==XmlPullParser.END_TAG&&"item".equalsIgnoreCase(p.getName())&&!audio.isEmpty()){addNamed(Uri.parse(audio),itemTitle.isEmpty()?"播客节目":itemTitle);count++;}}final int n=count;runOnUiThread(()->Toast.makeText(this,n==0?"没有读取到节目":"已添加 "+n+" 期节目",Toast.LENGTH_SHORT).show());}catch(Exception e){runOnUiThread(()->Toast.makeText(this,"播客读取失败，请检查 RSS 地址",Toast.LENGTH_SHORT).show());}});}
    private void showAlbums(){LinkedHashMap<String,ArrayList<Integer>> groups=new LinkedHashMap<>(); for(int i=0;i<tracks.size();i++){String album="未命名专辑";JSONObject metadata=trackMetadata.get(tracks.get(i).toString());JSONObject sourceAlbum=metadata==null?null:metadata.optJSONObject("album");if(sourceAlbum!=null&&!sourceAlbum.optString("name").isEmpty())album=sourceAlbum.optString("name");else if(!"plugin".equals(tracks.get(i).getScheme()))try{MediaMetadataRetriever r=new MediaMetadataRetriever(); r.setDataSource(this,tracks.get(i)); String x=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM); if(x!=null&&!x.trim().isEmpty())album=x; r.release();}catch(Exception ignored){} if(!groups.containsKey(album))groups.put(album,new ArrayList<>()); groups.get(album).add(i);} if(groups.isEmpty()){Toast.makeText(this,"还没有专辑信息",Toast.LENGTH_SHORT).show();return;} String[] albums=groups.keySet().toArray(new String[0]); new AlertDialog.Builder(this).setTitle("专辑").setItems(albums,(d,w)->{ArrayList<Integer> ix=groups.get(albums[w]); ArrayList<String> ns=new ArrayList<>(); for(int i:ix)ns.add(names.get(i)); ListView lv=new ListView(this); lv.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,ns)); AlertDialog page=new AlertDialog.Builder(this).setTitle(albums[w]).setView(lv).setNegativeButton("关闭",null).create(); lv.setOnItemClickListener((p,v,pos,id)->{page.dismiss();playIndex(ix.get(pos));}); page.show();}).setNegativeButton("关闭",null).show();}
    private void showArtists(){LinkedHashMap<String,ArrayList<Integer>> groups=new LinkedHashMap<>(); for(int i=0;i<names.size();i++){String n=names.get(i); int p=n.indexOf("  ·  "); String artist=p>0?n.substring(p+4).trim():"未知歌手"; if(!groups.containsKey(artist))groups.put(artist,new ArrayList<>()); groups.get(artist).add(i);} if(groups.isEmpty()){Toast.makeText(this,"还没有歌手信息",Toast.LENGTH_SHORT).show();return;} String[] artists=groups.keySet().toArray(new String[0]); new AlertDialog.Builder(this).setTitle("歌手").setItems(artists,(d,w)->{ArrayList<Integer> ix=groups.get(artists[w]); ArrayList<String> ns=new ArrayList<>(); for(int i:ix)ns.add(names.get(i)); ListView lv=new ListView(this); lv.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,ns)); AlertDialog page=new AlertDialog.Builder(this).setTitle(artists[w]).setView(lv).setNegativeButton("关闭",null).create(); lv.setOnItemClickListener((p,v,pos,id)->{page.dismiss();playIndex(ix.get(pos));}); page.show();}).setNegativeButton("关闭",null).show();}
    private void showQueue(){
        if(playbackQueueDialog!=null&&playbackQueueDialog.isShowing())return;
        if(playbackService!=null&&playbackService.snapshot().queueSize>0){
            showActiveQueue();
            return;
        }
        showLibraryQueue();
    }

    private void showActiveQueue(){
        FrameLayout content=new FrameLayout(this);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("播放队列").setView(content)
            .setNeutralButton("清空队列",null).setNegativeButton("关闭",null).create();
        ThemeQueueView view=new ThemeQueueView(this,playerHost(),dialog::dismiss);
        view.setBackgroundColor(Color.rgb(35,31,40));
        int height=Math.min(dp(380),Math.max(dp(144),getResources().getDisplayMetrics().heightPixels/2));
        content.addView(view,new FrameLayout.LayoutParams(-1,height));
        playbackQueueDialog=dialog;
        playbackQueueView=view;
        dialog.setOnDismissListener(d->{
            if(playbackQueueDialog==dialog){
                playbackQueueDialog=null;
                playbackQueueView=null;
            }
        });
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v->confirmClearQueue(dialog));
    }

    private void confirmClearQueue(AlertDialog queueDialog){
        PlaybackService shownService=playbackService;
        if(shownService==null)return;
        PlaybackService.Snapshot shown=shownService.snapshot();
        if(shown.queueSize==0)return;
        new AlertDialog.Builder(this).setTitle("清空播放队列")
            .setMessage("将停止当前播放并移除队列中的所有歌曲。歌单和离线缓存会保留。")
            .setNegativeButton("取消",null)
            .setPositiveButton("清空",(d,w)->{
                if(playbackService!=shownService||playbackQueueDialog!=queueDialog
                    ||shownService.snapshot().queueRevision!=shown.queueRevision){
                    Toast.makeText(this,"队列已更新，请重新确认",Toast.LENGTH_SHORT).show();
                    return;
                }
                shownService.clearQueue();
            }).show();
    }

    private void refreshOpenQueue(PlaybackService.Snapshot state){
        if(playbackQueueView==null)return;
        playbackQueueView.refresh(false);
        Button clear=playbackQueueDialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if(clear!=null)clear.setEnabled(state.queueSize>0);
    }

    private void showLibraryQueue(){
        if(tracks.isEmpty()){
            Toast.makeText(this,"播放队列为空",Toast.LENGTH_SHORT).show();
            return;
        }
        ArrayList<Uri> songs=new ArrayList<>(tracks);
        ArrayList<String> labels=new ArrayList<>(names);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("选择歌曲")
            .setItems(labels.toArray(new String[0]),(d,at)->{
                int selected=tracks.indexOf(songs.get(at));
                if(selected<0||(playbackService!=null&&playbackService.snapshot().queueSize>0)){
                    Toast.makeText(this,"队列已更新，请重新选择",Toast.LENGTH_SHORT).show();
                    if(playbackQueueDialog==d)playbackQueueDialog=null;
                    d.dismiss();
                    showQueue();
                    return;
                }
                playIndex(selected);
            }).setNegativeButton("关闭",null).create();
        playbackQueueDialog=dialog;
        dialog.setOnDismissListener(d->{if(playbackQueueDialog==dialog)playbackQueueDialog=null;});
        dialog.show();
    }
    private void showPlaylists(){if(playlists.isEmpty()){createPlaylist();return;}String[] ns=playlists.keySet().toArray(new String[0]);new AlertDialog.Builder(this).setTitle("我的歌单").setItems(ns,(d,w)->showPlaylistSongs(ns[w])).setPositiveButton("新建歌单",(d,w)->createPlaylist()).setNegativeButton("关闭",null).show();}
    private void createPlaylist(){final EditText input=new EditText(this); input.setSingleLine(true); input.setHint("歌单名称"); new AlertDialog.Builder(this).setTitle("新建歌单").setView(input).setNegativeButton("取消",null).setPositiveButton("创建",(d,w)->{String n=input.getText().toString().trim(); if(!n.isEmpty()&&!playlists.containsKey(n)){playlists.put(n,new HashSet<>());savePlaylists();Toast.makeText(this,"歌单已创建",Toast.LENGTH_SHORT).show();}}).show();}
    private AlertDialog showPlaylistSongs(String name){
        HashSet<String> set=playlists.get(name);if(set==null)return null;ArrayList<String> labels=new ArrayList<>();ArrayList<Uri> songs=new ArrayList<>();JSONArray queue=new JSONArray();
        for(int i=0;i<tracks.size();i++)if(set.contains(tracks.get(i).toString())){String uri=tracks.get(i).toString();labels.add(names.get(i));songs.add(tracks.get(i));try{queue.put(new JSONObject().put("uri",uri).put("title",names.get(i)).put("track",trackMetadata.get(uri)));}catch(Exception ignored){}}
        ListView list=new ListView(this);list.setAdapter(new ArrayAdapter<String>(this,android.R.layout.simple_list_item_1,labels));
        AlertDialog.Builder builder=new AlertDialog.Builder(this).setTitle(name+" · "+songs.size()+" 首").setNegativeButton("关闭",null);if(songs.isEmpty())builder.setMessage("歌单还是空的，可添加当前歌曲");else builder.setView(list);
        if(current>=0&&current<tracks.size())builder.setPositiveButton("加入当前歌曲",(d,w)->{set.add(tracks.get(current).toString());savePlaylists();showPlaylistSongs(name);});
        AlertDialog dialog=builder.create();list.setOnItemClickListener((parent,row,at,id)->{dialog.dismiss();final long request=++playRequest;Uri target=songs.get(at);String quality=AudioQuality.normalize(prefs.getString("play_quality",AudioQuality.DEFAULT));Runnable start=()->{if(request!=playRequest||isDestroyed())return;try{PlaybackService.startQueue(this,queue,at,0,volume.getProgress(),shuffle,repeat,AudioQuality.normalize(prefs.getString("play_quality",AudioQuality.DEFAULT)));}catch(Exception error){showPluginError(error.getMessage());}};if("plugin".equals(target.getScheme())&&audioCache.find(target.toString(),quality)==null)pluginManager.authorizeSource(target.getAuthority(),(ok,raw)->{if(request!=playRequest)return;if(ok)start.run();else showPluginError(raw);});else start.run();});
        list.setOnItemLongClickListener((parent,row,at,id)->{new AlertDialog.Builder(this).setTitle("从歌单移除此曲").setMessage(labels.get(at)).setNegativeButton("取消",null).setPositiveButton("移除",(d,w)->{set.remove(songs.get(at).toString());savePlaylists();dialog.dismiss();showPlaylistSongs(name);}).show();return true;});dialog.show();return dialog;
    }
    private void addNamed(Uri u,String name){runOnUiThread(()->{if(tracks.contains(u))return;tracks.add(u);names.add(name);saveLibrary();adapter.notifyDataSetChanged();refreshLandscapeGrid(); if(headingView!=null)headingView.setText("本地歌曲  ·  "+names.size());});}
    private String metadataName(Uri u){String fallback=u.getLastPathSegment();try{android.database.Cursor c=getContentResolver().query(u,null,null,null,null);if(c!=null&&c.moveToFirst()){int x=c.getColumnIndex(OpenableColumns.DISPLAY_NAME);if(x>=0&&c.getString(x)!=null)fallback=c.getString(x);c.close();}}catch(Exception ignored){}try{MediaMetadataRetriever r=new MediaMetadataRetriever();r.setDataSource(this,u);String title=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE);String artist=r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST);r.release();if(title!=null&&!title.trim().isEmpty())return title+(artist==null||artist.trim().isEmpty()?"":"  ·  "+artist);}catch(Exception ignored){}return fallback==null?"未命名歌曲":fallback;}
    private void add(Uri u){if(tracks.contains(u))return;tracks.add(u);names.add(metadataName(u));saveLibrary(); if(adapter!=null)adapter.notifyDataSetChanged();refreshLandscapeGrid(); if(headingView!=null)headingView.setText("本地歌曲  ·  "+names.size());}
    private void showLyricsText(String title,String raw){
        if(current<0||current>=tracks.size())return;
        ensureLyricsStage();String uri=tracks.get(current).toString();lyricsStage.setTrack(uri,title);updateLyricsArtwork();
        applyStageLyrics(uri,raw,++lyricsRequest,false);
    }
    private void ensureLyricsStage(){
        if(lyricsStage!=null&&lyricsStage.isShowing())return;
        LyricsStageDialog page=new LyricsStageDialog(this,new LyricsStageDialog.Host(){
            public long position(){return positionMs();}public long duration(){PlaybackService.Snapshot state=playbackSnapshot;return state!=null&&state.ready&&!state.live?state.duration:0;}public long generation(){return playbackSnapshot==null?-1:playbackSnapshot.generation;}public int buffered(){return playbackService==null?0:playbackService.snapshot().buffered;}
            public boolean playing(){return playbackService!=null&&playbackService.snapshot().playing;}
            public boolean pauseAction(){return playbackSnapshot!=null&&playbackSnapshot.pauseAction();}
            public String transportStatus(){return playbackSnapshot==null?"":playbackSnapshot.transportStatus();}
            public void seek(long position){seekPlayback((int)Math.min(Integer.MAX_VALUE,Math.max(0,position)));}
            public void toggle(){MainActivity.this.toggle();}public void next(){MainActivity.this.next();}public void previous(){MainActivity.this.previous();}
            public void refresh(){loadStageLyrics(true);}public void importLyrics(){pickLyrics();}public void quality(){showPlaybackQuality();}public void sleep(){showSleepTimer();}public String sleepStatus(){return playbackService==null?"":PlaybackService.sleepLabel(playbackService.snapshot());}
        });
        lyricsStage=page;page.setOnDismissListener(d->{if(lyricsStage==page){lyricsRequest++;lyricsStage=null;}});page.show();
    }
    private void pickLyrics(){
        if(current<0||current>=tracks.size())return;
        pendingLyricUri=tracks.get(current).toString();Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT);intent.setType("*/*");intent.addCategory(Intent.CATEGORY_OPENABLE);intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);startActivityForResult(intent,PICK_LRC);
    }
    private boolean lyricsRequestCurrent(String uri,int request){return !isDestroyed()&&lyricsStage!=null&&lyricsStage.isShowing()&&lyricsStage.trackUri.equals(uri)&&lyricsRequest==request&&current>=0&&current<tracks.size()&&tracks.get(current).toString().equals(uri);}
    private void applyStageLyrics(String uri,String raw,int request,boolean save){
        lyricsExecutor.execute(()->{try{LyricsTimeline timeline=LyricsTimeline.parse(raw);runOnUiThread(()->{if(!lyricsRequestCurrent(uri,request))return;if(timeline.lines.isEmpty()){if(save&&restoreSavedLyrics(uri,request))return;lyricsStage.setTimeline(timeline);lyricsStage.setMessage("暂无歌词，可在设置中导入歌词文件");return;}if(save){localLyrics.put(uri,raw);saveLocalLyrics();}lyricsStage.setTimeline(timeline);if(nowPlayingDialog!=null&&nowPlayingDialog.trackUri().equals(uri))nowPlayingDialog.setTimeline(timeline);if(themedPlayer!=null&&themedPlayer.trackUri().equals(uri))themedPlayer.setTimeline(timeline);});}catch(Exception error){runOnUiThread(()->{if(lyricsRequestCurrent(uri,request)){if(save&&restoreSavedLyrics(uri,request))return;lyricsStage.setMessage("歌词格式无效，可在设置中重新获取或导入");Toast.makeText(this,"歌词读取失败："+error.getMessage(),Toast.LENGTH_LONG).show();}});}});
    }
    private interface CachedLyricsCallback {void loaded(LyricsTimeline timeline);}
    private boolean loadCachedLyrics(String uri,String quality,CachedLyricsCallback callback){
        AudioCache.Entry entry=audioCache.lyricsEntry(uri,quality);
        if(entry==null)return false;
        lyricsExecutor.execute(()->{
            LyricsTimeline timeline;
            try{timeline=LyricsTimeline.parse(audioCache.readLyrics(entry));}
            catch(IOException|JSONException error){timeline=LyricsTimeline.empty();}
            LyricsTimeline result=timeline;
            runOnUiThread(()->callback.loaded(result));
        });
        return true;
    }
    private boolean restoreSavedLyrics(String uri,int request){
        String saved=localLyrics.get(uri);
        if(saved!=null&&!saved.trim().isEmpty()){
            applyStageLyrics(uri,saved,request,false);
            Toast.makeText(this,"未能更新歌词，继续显示已保存的版本",Toast.LENGTH_SHORT).show();
            return true;
        }
        return loadCachedLyrics(uri,fullPlayerState().requestedQuality,timeline->{
            if(!lyricsRequestCurrent(uri,request))return;
            lyricsStage.setTimeline(timeline);
            if(timeline.lines.isEmpty())lyricsStage.setMessage("歌词获取失败，可在设置中重试或导入");
            else Toast.makeText(this,"未能更新歌词，继续显示已保存的版本",Toast.LENGTH_SHORT).show();
        });
    }
    private String readLyricsUrl(String address)throws Exception{HttpURLConnection c=(HttpURLConnection)new URL(address).openConnection();c.setConnectTimeout(12000);c.setReadTimeout(12000);c.setRequestProperty("User-Agent","MyGoMusic/3.8");int code=c.getResponseCode();if(code<200||code>=300){c.disconnect();return "";}BufferedReader br=new BufferedReader(new InputStreamReader(c.getInputStream(),"UTF-8"));StringBuilder out=new StringBuilder();String line;while((line=br.readLine())!=null){if(out.length()+line.length()>LyricsTimeline.MAX_INPUT){br.close();c.disconnect();throw new IOException("歌词文件超过 2 MB");}out.append(line).append('\n');}br.close();c.disconnect();return out.toString();}
    private String fetchLrclib(String title,String artist)throws Exception{String direct="https://lrclib.net/api/get?artist_name="+URLEncoder.encode(artist==null?"":artist,"UTF-8")+"&track_name="+URLEncoder.encode(title,"UTF-8");String raw=readLyricsUrl(direct);if(!raw.isEmpty())try{JSONObject o=new JSONObject(raw);String x=o.optString("syncedLyrics","");if(x.isEmpty())x=o.optString("plainLyrics","");if(!x.isEmpty())return x;}catch(Exception ignored){}String q=title+(artist==null||artist.isEmpty()?"":" "+artist);raw=readLyricsUrl("https://lrclib.net/api/search?q="+URLEncoder.encode(q,"UTF-8"));if(!raw.isEmpty())try{JSONArray a=new JSONArray(raw);for(int i=0;i<a.length();i++){JSONObject o=a.optJSONObject(i);if(o==null)continue;String x=o.optString("syncedLyrics","");if(x.isEmpty())x=o.optString("plainLyrics","");if(!x.isEmpty())return x;}}catch(Exception ignored){}return "";}
    private void showLyrics(){
        if(current<0||current>=names.size()){Toast.makeText(this,"请先播放一首歌曲",Toast.LENGTH_SHORT).show();return;}
        ensureLyricsStage();loadStageLyrics(false);
    }
    private void loadStageLyrics(boolean refresh){
        if(lyricsStage==null||current<0||current>=tracks.size())return;
        final String uri=tracks.get(current).toString(),rawTitle=names.get(current);
        final int request=++lyricsRequest;lyricsStage.setTrack(uri,rawTitle);updateLyricsArtwork();
        PlaybackService.Snapshot state=fullPlayerState();
        boolean offline=state.offlineOnly&&uri.equals(state.uri);
        String saved=localLyrics.get(uri);
        if(!refresh||offline){
            if(saved!=null&&!saved.trim().isEmpty()){
                applyStageLyrics(uri,saved,request,false);
                if(refresh)Toast.makeText(this,"离线播放使用已保存的歌词",Toast.LENGTH_SHORT).show();
                return;
            }
            if(loadCachedLyrics(uri,state.requestedQuality,timeline->{
                if(!lyricsRequestCurrent(uri,request))return;
                if(timeline.lines.isEmpty())loadSourceStageLyrics(uri,rawTitle,request);
                else lyricsStage.setTimeline(timeline);
            }))return;
        }
        loadSourceStageLyrics(uri,rawTitle,request);
    }
    private void loadSourceStageLyrics(String uri,String rawTitle,int request){
        PlaybackService.Snapshot state=fullPlayerState();
        if(state.offlineOnly&&uri.equals(state.uri)){
            lyricsStage.setMessage("尚未保存此曲歌词，请联网获取一次，或在设置中导入歌词文件");
            return;
        }
        int cut=rawTitle.indexOf("  ·  ");
        final String title=cut>0?rawTitle.substring(0,cut).trim():rawTitle.trim(),artist=cut>0?rawTitle.substring(cut+4).trim():"";
        String ref=pluginTrackReference(uri);
        if(ref!=null){String[] parts=ref.split("\\n",2);pluginManager.lyrics(parts[0],parts.length>1?parts[1]:"",(ok,value)->runOnUiThread(()->{
            if(!lyricsRequestCurrent(uri,request))return;
            if(ok){applyStageLyrics(uri,value,request,true);return;}
            if(restoreSavedLyrics(uri,request))return;
            lyricsStage.setMessage("歌词获取失败，可在设置中重试或导入");
            showSourceError(parts[0],value,"歌词获取失败",()->{if(lyricsStage!=null&&lyricsStage.trackUri.equals(uri))loadStageLyrics(true);});
        }));return;}
        lyricsExecutor.execute(()->{try{
            String result="";if(uri.contains("type=url&id=")){String id=uri.substring(uri.indexOf("id=")+3);int amp=id.indexOf('&');if(amp>=0)id=id.substring(0,amp);result=readLyricsUrl("https://api.qijieya.cn/meting/?server=netease&type=lrc&id="+URLEncoder.encode(id,"UTF-8"));}
            if(result.trim().isEmpty())result=fetchLrclib(title,artist);final String raw=result;
            runOnUiThread(()->{if(lyricsRequestCurrent(uri,request))applyStageLyrics(uri,raw,request,true);});
        }catch(Exception error){runOnUiThread(()->{if(lyricsRequestCurrent(uri,request)){if(restoreSavedLyrics(uri,request))return;lyricsStage.setMessage("歌词获取失败，可在设置中重试或导入");Toast.makeText(this,"歌词获取失败，请检查网络",Toast.LENGTH_SHORT).show();}});}});
    }
    private void onlineSearch(){
        final EditText input=new EditText(this); input.setSingleLine(true); input.setHint("输入歌名或歌手"); input.setTextColor(Color.WHITE); input.setHintTextColor(Color.GRAY);
        new AlertDialog.Builder(this).setTitle("在线搜索").setView(input).setNegativeButton("取消",null).setPositiveButton("搜索",(d,w)->searchOnline(input.getText().toString().trim())).show();
    }
    private void searchOnline(String q){
        if(q.isEmpty())return; Toast.makeText(this,"正在搜索…",Toast.LENGTH_SHORT).show();
        Executors.newSingleThreadExecutor().execute(()->{try{
            String url="https://api.qijieya.cn/meting/?server=netease&type=search&id="+URLEncoder.encode(q,"UTF-8")+"&limit=20";
            HttpURLConnection c=(HttpURLConnection)new URL(url).openConnection(); c.setConnectTimeout(15000); c.setReadTimeout(15000); c.setRequestProperty("User-Agent","Mozilla/5.0");
            BufferedReader br=new BufferedReader(new InputStreamReader(c.getInputStream())); StringBuilder out=new StringBuilder(); String line; while((line=br.readLine())!=null)out.append(line); br.close();
            JSONArray songs=new JSONArray(out.toString()); int count=songs.length();
            for(int i=0;i<count;i++){JSONObject song=songs.getJSONObject(i); String name=song.optString("name"); String artist=song.optString("artist"); String stream=song.optString("url"); if(stream.isEmpty())continue; String label=name+(artist.isEmpty()?"":"  ·  "+artist); addRemote(Uri.parse(stream),label,song.optString("pic"));}
            runOnUiThread(()->Toast.makeText(this,count==0?"没有找到歌曲":"已添加 "+count+" 首在线歌曲",Toast.LENGTH_SHORT).show());
            pluginManager.search(q,pluginTracks->runOnUiThread(()->{for(PluginManager.PluginTrack t:pluginTracks){String label=t.name+(t.artist.isEmpty()?"":"  ·  "+t.artist);Uri u=Uri.parse(t.url);pluginTrackRefs.put(u.toString(),t.pluginId+"\n"+t.id);addRemote(u,label,t.pic);}if(!pluginTracks.isEmpty())Toast.makeText(this,"插件补充了 "+pluginTracks.size()+" 首歌曲",Toast.LENGTH_SHORT).show();}));
        }catch(Exception e){runOnUiThread(()->Toast.makeText(this,"在线搜索失败，请检查网络",Toast.LENGTH_SHORT).show());}});
    }
    private void playIndex(int i){playIndex(i,0);}
    private long playRequest;
    private void playIndex(int index,int initialPosition){final long request=++playRequest;if(index<0||index>=tracks.size())return;Uri target=tracks.get(index);pendingTrack=index;playButton.setText("准备中");String quality=AudioQuality.normalize(prefs.getString("play_quality",AudioQuality.DEFAULT));Runnable start=()->{if(request!=playRequest||isDestroyed())return;int selected=tracks.indexOf(target);if(selected<0)return;try{JSONArray queue=new JSONArray();for(int i=0;i<tracks.size();i++)queue.put(new JSONObject().put("uri",tracks.get(i).toString()).put("title",names.get(i)).put("track",trackMetadata.get(tracks.get(i).toString())));PlaybackService.startQueue(this,queue,selected,initialPosition,volume.getProgress(),shuffle,repeat,AudioQuality.normalize(prefs.getString("play_quality",AudioQuality.DEFAULT)));}catch(Exception error){showPluginError(error.getMessage());}};if("plugin".equals(target.getScheme())&&audioCache.find(target.toString(),quality)==null)pluginManager.authorizeSource(target.getAuthority(),(ok,raw)->{if(request!=playRequest)return;if(ok)start.run();else showPluginError(raw);});else start.run();}
    private void onSourceTrackStarted(Uri track){if(!"plugin".equals(track.getScheme()))return;try{pluginManager.export(track.getAuthority(),"isLiked",new JSONObject().put("ids",new JSONArray().put(track.getQueryParameter("id"))),(ok,raw)->runOnUiThread(()->{if(!ok)return;try{boolean on=new JSONObject(raw).optBoolean(track.getQueryParameter("id"));if(on)liked.add(track.toString());else liked.remove(track.toString());saveLiked();updateLike();}catch(Exception ignored){}}));}catch(Exception ignored){}}
    private void toggle(){if(playbackService!=null&&playbackSnapshot!=null&&!playbackSnapshot.uri.isEmpty()&&current>=0){playbackService.toggle();return;}if(!tracks.isEmpty()){int selected=pendingTrack>=0&&pendingTrack<tracks.size()?pendingTrack:resumeIndex>=0?resumeIndex:0;String uri=tracks.get(selected).toString();if(resumeIndex>=0&&uri.equals(prefs.getString("last_uri",""))&&prefs.getBoolean("last_offline",false)){ArrayList<AudioCache.Entry> entries=audioCache.list();String key="";for(AudioCache.Entry entry:entries)if(entry.track.equals(uri)&&entry.quality.equals(prefs.getString("last_cache_quality",""))){key=entry.key;break;}startOfflineQueue(entries,key,resumePosition);return;}playIndex(selected,resumeIndex>=0?resumePosition:0);}}
    private void next(){if(playbackService!=null&&!playbackService.snapshot().uri.isEmpty()){playbackService.next();return;}if(tracks.isEmpty())return;int i=shuffle?random.nextInt(tracks.size()):(current+1)%tracks.size();playIndex(i);}
    private void previous(){if(playbackService!=null&&!playbackService.snapshot().uri.isEmpty()){playbackService.previous();return;}if(tracks.isEmpty())return;int i=current<=0?tracks.size()-1:current-1;playIndex(i);}
    private PlaybackService.Snapshot miniPlaybackState(){
        return playbackService==null?null:playbackService.snapshot();
    }
    private void updateProgress(){
        handler.postDelayed(()->{
            if(miniProgress!=null)miniProgress.render(miniPlaybackState());
            updateProgress();
        },500);
    }
    private void resetPlayerSelection(){
        ++playRequest;
        current=-1;
        pendingTrack=-1;
        resumeIndex=-1;
        resumePosition=0;
        coverRequest="";
        if(nowPlaying!=null)nowPlaying.setText("尚未选择歌曲");
        if(coverArt!=null){
            coverArt.setTag(null);
            coverArt.setImageResource(R.drawable.ic_launcher);
        }
        if(miniProgress!=null)miniProgress.render(null);
        updateLike();
    }

    private void onPlaybackChanged(PlaybackService.Snapshot state){if(isDestroyed())return;playbackSnapshot=state;player=state.player;playerReady=state.ready&&state.player!=null;playingUri=state.stream.isEmpty()?null:Uri.parse(state.stream);playingHeaders=new HashMap<>(state.headers);shuffle=state.shuffle;repeat=state.repeat;if(volume!=null)volume.setProgress(state.volume);if(!state.uri.isEmpty()){Uri track=Uri.parse(state.uri);int selected=tracks.indexOf(track);if(selected<0){addRemote(track,state.title,"");selected=tracks.indexOf(track);}current=selected;pendingTrack=selected;if(nowPlaying!=null)nowPlaying.setText(state.title);if(state.ready){resumeIndex=-1;resumePosition=0;if(lastStartedGeneration!=state.generation){lastStartedGeneration=state.generation;if(state.track!=null){trackMetadata.put(track.toString(),state.track);String image=SourceBrowser.artwork(state.track);if(!image.isEmpty())covers.put(track.toString(),image);if(!state.source.isEmpty())pluginTrackRefs.put(track.toString(),state.source+"\n"+Uri.parse(state.uri).getQueryParameter("id"));saveTrackMetadata();saveCovers();}loadCover(track);updateLike();if(!state.stream.startsWith("file:"))onSourceTrackStarted(track);recentUris.clear();loadRecent();}}}else if(state.queueSize==0&&(current>=0||resumeIndex>=0)&&prefs.getString("last_uri","").isEmpty()){
        resetPlayerSelection();
        }
        openRequestedPlayer();
        refreshQualityDialog();
        refreshOpenQueue(state);
        if(nowPlayingDialog!=null)nowPlayingDialog.sessionChanged();if(themedPlayer!=null)themedPlayer.sessionChanged();if(lyricsStage!=null&&!state.uri.equals(lyricsStage.trackUri)){if(state.uri.isEmpty()){lyricsRequest++;lyricsStage.setTrack("","尚未选择歌曲");lyricsStage.setMessage("请先播放一首歌曲");}else loadStageLyrics(false);}if(miniProgress!=null)miniProgress.render(state);if(playButton!=null)playButton.setText(state.pauseAction()?"暂停":state.loading||resumeIndex>=0?"继续":"播放");updateModeLabels();if(!state.qualityIssue.isEmpty()&&state.qualityIssueId!=lastQualityIssue){lastQualityIssue=state.qualityIssueId;PlaybackService failedQualityService=playbackService;showSourceError(state.source,state.qualityIssue,"音质切换失败，继续原音质",()->{if(playbackService!=failedQualityService||failedQualityService==null||!failedQualityService.retryQuality(state))Toast.makeText(this,"播放状态已变化，请操作当前音质",Toast.LENGTH_SHORT).show();});}if(!state.error.isEmpty()&&state.errorId!=lastPlaybackError){lastPlaybackError=state.errorId;PlaybackService failedService=playbackService;if(state.offlineOnly)showPluginError(state.error);else if(!state.source.isEmpty())showSourcePlaybackError(state.source,state.error,()->{if(playbackService!=failedService||failedService==null||!failedService.retryFailed(state))Toast.makeText(this,"播放状态已变化，请操作当前歌曲",Toast.LENGTH_SHORT).show();});else showPluginError(state.error);}}
    private void updateModeLabels(){if(shuffleButton!=null)shuffleButton.setText(shuffle?"随机开":"随机");if(repeatButton!=null)repeatButton.setText(repeat?"循环开":"循环");}
    @Override public void onBackPressed(){if(sourceBrowser!=null&&sourceBrowser.active()){if(!sourceBrowser.back())showLocalLibrary();return;}super.onBackPressed();}
    @Override public void onConfigurationChanged(android.content.res.Configuration configuration){super.onConfigurationChanged(configuration);if(isFinishing()||isDestroyed()||libraryRoot==null)return;boolean portrait=configuration.orientation==android.content.res.Configuration.ORIENTATION_PORTRAIT;int direction=portrait?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL;if(libraryRoot.getOrientation()!=direction){View oldNavigation=libraryRoot.getChildAt(0);ViewGroup oldParent=(ViewGroup)librarySide.getParent();if(oldParent!=null)oldParent.removeView(librarySide);libraryRoot.removeView(oldNavigation);libraryRoot.setOrientation(direction);librarySide.setOrientation(portrait?LinearLayout.HORIZONTAL:LinearLayout.VERTICAL);for(int i=0;i<librarySide.getChildCount();i++){View child=librarySide.getChildAt(i);if(child instanceof Button)child.setLayoutParams(new LinearLayout.LayoutParams(portrait?dp(116):-1,dp(portrait?48:42)));else child.setVisibility(portrait?View.GONE:View.VISIBLE);}if(portrait){HorizontalScrollView navigation=new HorizontalScrollView(this);navigation.setHorizontalScrollBarEnabled(false);navigation.addView(librarySide);libraryRoot.addView(navigation,0,new LinearLayout.LayoutParams(-1,dp(56)));libraryMain.setLayoutParams(new LinearLayout.LayoutParams(-1,0,1));}else{ScrollView navigation=new ScrollView(this);navigation.addView(librarySide);libraryRoot.addView(navigation,0,new LinearLayout.LayoutParams(dp(156),-1));libraryMain.setLayoutParams(new LinearLayout.LayoutParams(0,-1,1));}libraryMain.setPadding(portrait?0:dp(14),0,0,0);miniPrevious.setVisibility(portrait?View.GONE:View.VISIBLE);miniNext.setVisibility(portrait?View.GONE:View.VISIBLE);}if(themedPlayer!=null){themedPlayer.body.requestLayout();themedPlayer.refresh();}}
    @Override protected void onPostResume(){super.onPostResume();playerUiResumed=true;openRequestedPlayer();}
    @Override protected void onPause(){playerUiResumed=false;super.onPause();}
    @Override protected void onStart(){super.onStart();playbackBound=bindService(new Intent(this,PlaybackService.class),playbackConnection,BIND_AUTO_CREATE);}
    @Override protected void onStop(){saveSession();if(playbackService!=null)playbackService.removeListener(playbackListener);if(playbackBound){unbindService(playbackConnection);playbackBound=false;}playbackService=null;playbackSnapshot=null;player=null;playerReady=false;if(miniProgress!=null)miniProgress.cancelPreview();super.onStop();}
    @Override protected void onDestroy(){if(playbackQueueDialog!=null)playbackQueueDialog.dismiss();if(audioExperience!=null)audioExperience.dialog.dismiss();if(sourceBrowser!=null)sourceBrowser.close();if(sourceSuggestions!=null)sourceSuggestions.close();if(lyricsStage!=null)lyricsStage.dismiss();if(nowPlayingDialog!=null)nowPlayingDialog.dismiss();if(themedPlayer!=null)themedPlayer.dismiss();lyricsRequest++;playerLyricsRequest++;if(playerLyricsFetch!=null)playerLyricsFetch.cancel(true);playerLyricsNetwork.shutdownNow();lyricsExecutor.shutdownNow();backgroundExecutor.shutdownNow();handler.removeCallbacksAndMessages(null);if(pluginManager!=null)pluginManager.close();artworkExecutor.shutdownNow();artworkCache.evictAll();super.onDestroy();}
}
