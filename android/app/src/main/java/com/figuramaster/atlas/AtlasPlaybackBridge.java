package com.figuramaster.atlas;

import android.content.ComponentName;
import android.content.Context;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.webkit.WebView;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.session.MediaController;
import androidx.media3.session.SessionToken;
import androidx.webkit.JavaScriptReplyProxy;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import com.google.common.util.concurrent.ListenableFuture;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@UnstableApi
final class AtlasPlaybackBridge {
    private static final String HOST="figuramaster1966-coder.github.io";
    private final Context context;
    private final WebView web;
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final boolean supported;
    private ListenableFuture<MediaController> future;
    private MediaController controller;
    private JavaScriptReplyProxy reply;
    private List<MediaItem> catalog = new ArrayList<>();
    private boolean active=false, closed=false;
    private String mode="repeat";
    private JSONObject pending;
    private final Runnable ticker = new Runnable(){public void run(){if(active&&!closed){sendState();handler.postDelayed(this,500);}}};

    AtlasPlaybackBridge(Context context, WebView web) {
        this.context=context; this.web=web;
        mode=PlaybackService.validMode(context.getSharedPreferences(PlaybackService.PREFS,Context.MODE_PRIVATE).getString(PlaybackService.MODE,"repeat"));
        supported=WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER);
        if(!supported)return;
        WebViewCompat.addWebMessageListener(web,"FMNative", Collections.singleton("https://"+HOST),
                (view,message,origin,mainFrame,proxy)->{
                    if(closed || !mainFrame || !"https".equals(origin.getScheme()) || !HOST.equals(origin.getHost()) || !isAtlas(view.getUrl()))return;
                    try {
                        String raw=message.getData(); if(raw==null || raw.length()>200000)return;
                        JSONObject msg=new JSONObject(raw); reply=proxy; receive(msg);
                    } catch(Exception e){error("Не удалось выполнить команду плеера.");}
                });
        SessionToken token=new SessionToken(context,new ComponentName(context,PlaybackService.class));
        future=new MediaController.Builder(context,token).buildAsync();
        future.addListener(()->{
            if(closed)return;
            try {controller=future.get();
                if(pending!=null){JSONObject msg=pending;pending=null;receive(msg);}
                sendState();
            }catch(Exception e){error("Не удалось подключить Media3. Перезапустите приложение.");}
        },handler::post);
    }
    private boolean isAtlas(String url) {
        if(url==null)return false;
        Uri u=Uri.parse(url); String p=u.getPath();
        return "https".equalsIgnoreCase(u.getScheme()) && HOST.equalsIgnoreCase(u.getHost())
                && (u.getPort()==-1 || u.getPort()==443) && ("/music/".equals(p)||"/music/index.html".equals(p)||"/music".equals(p));
    }
    void pageStarted(){reply=null;pending=null;catalog=new ArrayList<>();}
    void pageFinished(String url){if(supported&&!closed&&isAtlas(url))web.evaluateJavascript(SCRIPT,null);}
    void resume(){active=true;handler.removeCallbacks(ticker);handler.post(ticker);}
    void pause(){active=false;handler.removeCallbacks(ticker);}
    void close(){closed=true;pause();reply=null;if(future!=null)MediaController.releaseFuture(future);controller=null;}
    private void receive(JSONObject msg) throws Exception {
        String action=msg.optString("action");
        if("catalog".equals(action)){
            JSONArray list=msg.getJSONArray("items"); if(list.length()<1||list.length()>1000)throw new IllegalArgumentException();
            List<MediaItem> items=new ArrayList<>();Set<String> ids=new HashSet<>();
            for(int i=0;i<list.length();i++){
                JSONObject row=list.getJSONObject(i);String file=row.getString("file"),title=row.getString("title");
                if(!PlaybackService.validFile(file)||title.isEmpty()||title.length()>400||!ids.add(file))throw new IllegalArgumentException();
                items.add(new MediaItem.Builder().setMediaId(file).setUri(PlaybackService.AUDIO_BASE+file)
                        .setMediaMetadata(new MediaMetadata.Builder().setTitle(title).setArtist("Фигура")
                                .setAlbumTitle("FIGURAMASTER — Атлас релизов").build()).build());
            }
            catalog=items;
            if(controller==null){pending=msg;return;}
            if(controller.getMediaItemCount()==0)setMode(msg.optString("mode"));
            else mode=PlaybackService.validMode(context.getSharedPreferences(PlaybackService.PREFS,Context.MODE_PRIVATE).getString(PlaybackService.MODE,"repeat"));
            sendState();return;
        }
        if(controller==null){pending=msg;return;}
        MediaController p=controller;
        switch(action){
            case "select":
                String file=msg.optString("file");int index=-1;
                for(int i=0;i<catalog.size();i++)if(catalog.get(i).mediaId.equals(file)){index=i;break;}
                if(index<0)throw new IllegalArgumentException();
                setMode(msg.optString("mode",mode));
                boolean same=p.getMediaItemCount()==catalog.size();
                if(same)for(int i=0;i<catalog.size();i++)if(!p.getMediaItemAt(i).mediaId.equals(catalog.get(i).mediaId)){same=false;break;}
                if(same)p.seekToDefaultPosition(index);else p.setMediaItems(catalog,index,0);
                p.prepare();p.play();break;
            case "mode":setMode(msg.optString("mode"));break;
            case "toggle":
                if(p.getPlayWhenReady())p.pause();else {if(p.getPlaybackState()==Player.STATE_ENDED)p.seekToDefaultPosition();if(p.getPlaybackState()==Player.STATE_IDLE)p.prepare();p.play();}break;
            case "next":if(p.hasNextMediaItem()){p.seekToNextMediaItem();p.play();}break;
            case "previous":if(p.hasPreviousMediaItem())p.seekToPreviousMediaItem();else if(p.getMediaItemCount()>0)p.seekTo(0);if(p.getMediaItemCount()>0)p.play();break;
            case "seek":long d=p.getDuration();if(d>0)p.seekTo(Math.max(0,Math.min(d,msg.optLong("position"))));break;
            case "state":break;
            default:return;
        }
        sendState();
    }
    private void setMode(String requested){
        mode=PlaybackService.validMode(requested);Bundle args=new Bundle();args.putString(PlaybackService.MODE,mode);
        controller.sendCustomCommand(PlaybackService.SET_MODE,args);
    }
    private void sendState(){
        if(closed||controller==null||reply==null||!isAtlas(web.getUrl()))return;
        try{
            MediaController p=controller;MediaItem item=p.getCurrentMediaItem();long d=p.getDuration();
            JSONObject s=new JSONObject().put("type","state").put("file",item==null?"":item.mediaId)
                .put("title",item==null?"":String.valueOf(item.mediaMetadata.title)).put("position",Math.max(0,p.getCurrentPosition()))
                .put("duration",d==C.TIME_UNSET||d<0?0:d).put("playing",p.isPlaying())
                .put("active",p.getPlayWhenReady()&&p.getPlaybackState()!=Player.STATE_ENDED).put("ended",p.getPlaybackState()==Player.STATE_ENDED)
                .put("buffering",p.getPlaybackState()==Player.STATE_BUFFERING).put("error",p.getPlayerError()!=null).put("mode",mode);
            reply.postMessage(s.toString());
        }catch(Exception e){reply=null;}
    }
    private void error(String message){if(reply!=null)try{reply.postMessage(new JSONObject().put("type","error").put("message",message).toString());}catch(Exception ignored){}}
    private static final String SCRIPT = """
(() => {
  'use strict';
  if (window.__fmNativeInstalled || !window.FMNative || typeof tracks === 'undefined' || typeof audioFiles === 'undefined') return;
  const old = document.getElementById('atlasAudio');
  const title = document.getElementById('audioTitle');
  const status = document.getElementById('audioStatus');
  const repeat = document.getElementById('repeatMode');
  const shuffle = document.getElementById('shuffleMode');
  if (!old || !title || !status || !repeat || !shuffle) return;
  const catalog = tracks.filter(t => audioFiles[t.name]).map(t => ({file:audioFiles[t.name],title:t.name}));
  if (!catalog.length) return;
  window.__fmNativeInstalled = true;
  let mode = ['repeat','shuffle','off'].includes(playbackMode) ? playbackMode : 'repeat';
  let state = {file:'',position:0,duration:0,playing:false,active:false,mode};
  let ready = false;
  let pending = null;
  const send = (action, extra={}) => FMNative.postMessage(JSON.stringify({action,...extra}));
  old.pause(); old.removeAttribute('src'); old.load(); old.hidden = true; old.style.display = 'none';
  if ('mediaSession' in navigator) {
    for (const a of ['play','pause','previoustrack','nexttrack','stop','seekto','seekbackward','seekforward']) {
      try {navigator.mediaSession.setActionHandler(a,null);} catch (_) {}
    }
    try {navigator.mediaSession.metadata=null; navigator.mediaSession.playbackState='none';} catch (_) {}
  }
  const css = document.createElement('style');
  css.textContent = `.fm-native-controls{display:flex;align-items:center;gap:7px;background:#303632;color:#f4f4ef;border-radius:24px;min-height:42px;padding:5px 10px;flex:2;width:min(100%,420px);min-width:215px;box-sizing:border-box}.fm-native-controls button{border:0;background:transparent;color:inherit;cursor:pointer;font-size:16px;padding:5px;min-width:28px}.fm-native-controls button:disabled{opacity:.4}.fm-native-controls input{flex:1;min-width:45px;width:0;padding:0;background:transparent;accent-color:#d6ae70;border:0;cursor:pointer}.fm-native-controls span{font-size:11px;white-space:nowrap;font-variant-numeric:tabular-nums}@media(max-width:550px){.fm-native-controls{width:100%;flex:auto;min-width:0}}`;
  document.head.appendChild(css);
  const panel = document.createElement('div'); panel.className='fm-native-controls';
  panel.innerHTML='<button type="button" data-cmd="previous" aria-label="Предыдущая">⏮</button><button type="button" data-cmd="toggle" aria-label="Воспроизвести">▶</button><button type="button" data-cmd="next" aria-label="Следующая">⏭</button><span data-time>0:00 / 0:00</span><input type="range" min="0" max="1" value="0" step="1000" aria-label="Позиция воспроизведения" disabled>';
  old.insertAdjacentElement('afterend',panel);
  const toggle=panel.querySelector('[data-cmd="toggle"]'), range=panel.querySelector('input'), time=panel.querySelector('[data-time]');
  const fmt=ms=>{let s=Math.floor(Math.max(0,ms||0)/1000);return Math.floor(s/60)+':'+String(s%60).padStart(2,'0');};
  const label=()=>mode==='repeat'?'По кругу':mode==='shuffle'?'Случайно':'Без автоперехода';
  function paintMode(){ playbackMode=mode; updateModeButtons(); try{localStorage.setItem(mediaModeStorageKey,mode);}catch(_){} }
  let dragging=false;
  function draw(s){
    state=s; ready=true;
    if (['repeat','shuffle','off'].includes(s.mode)) mode=s.mode;
    paintMode();
    const item=catalog.find(t=>t.file===s.file);
    title.textContent=item?.title || s.title || 'Выберите песню выше';
    toggle.textContent=s.active?'⏸':'▶'; toggle.setAttribute('aria-label',s.active?'Пауза':'Воспроизвести');
    range.disabled=!(s.duration>0); range.max=Math.max(1,s.duration||0);
    if(!dragging){range.value=Math.min(s.position||0,s.duration||0);time.textContent=fmt(s.position)+' / '+fmt(s.duration);}
    status.textContent=s.error ? 'Ошибка воспроизведения. Выберите песню повторно.' : s.file ? (s.ended?'Песня завершилась: ':s.buffering&&s.active?'Загрузка: ':s.active?'Сейчас играет: ':'Пауза: ')+title.textContent+' · '+label() : 'Выберите песню — доступно MP3: '+catalog.length+'.';
    if(pending){const p=pending;pending=null;send(p.action,p.extra);}
  }
  FMNative.onmessage=e=>{try{const msg=JSON.parse(e.data);if(msg.type==='state')draw(msg);else if(msg.type==='error')status.textContent=msg.message||'Ошибка подключения проигрывателя.';}catch(_){} };
  function command(action,extra={}){if(!ready){pending={action,extra};status.textContent='Подключение музыкального проигрывателя…';return;} send(action,extra);}
  document.addEventListener('click',e=>{
    const b=e.target.closest('button[data-track]');
    if(b){ e.preventDefault(); e.stopImmediatePropagation(); try{const name=decodeURIComponent(b.dataset.track), item=catalog.find(x=>x.title===name); if(item)command('select',{file:item.file,mode});}catch(_){} return; }
    const m=e.target.closest('#repeatMode,#shuffleMode');
    if(m){e.preventDefault();e.stopImmediatePropagation();const want=m===repeat?'repeat':'shuffle';mode=mode===want?'off':want;paintMode();command('mode',{mode});}
  },true);
  panel.addEventListener('click',e=>{const b=e.target.closest('[data-cmd]');if(!b)return; if(b.dataset.cmd==='toggle'&&!state.file)command('select',{file:catalog[0].file,mode});else command(b.dataset.cmd);});
  range.addEventListener('pointerdown',()=>dragging=true);
  range.addEventListener('input',()=>{dragging=true;time.textContent=fmt(Number(range.value))+' / '+fmt(state.duration);});
  range.addEventListener('change',()=>{dragging=false;command('seek',{position:Number(range.value)});});
  range.addEventListener('pointercancel',()=>dragging=false);
  document.addEventListener('visibilitychange',()=>{if(!document.hidden)send('state');});
  paintMode(); send('catalog',{items:catalog,mode});
})();

""";
}
