package com.figuramaster.atlas;

import android.app.PendingIntent;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.net.Uri;
import android.util.Log;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.MediaMetadata;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.session.MediaSession;
import androidx.media3.session.MediaSessionService;
import androidx.media3.session.SessionCommand;
import androidx.media3.session.SessionResult;
import com.google.common.util.concurrent.Futures;
import com.google.common.util.concurrent.ListenableFuture;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

@UnstableApi
public final class PlaybackService extends MediaSessionService {
    static final String AUDIO_BASE = "https://figuramaster1966-coder.github.io/music/audio/";
    static final String PREFS = "fm_native_playback";
    static final String MODE = "mode";
    static final SessionCommand SET_MODE = new SessionCommand("fm.SET_MODE", Bundle.EMPTY);
    private MediaSession mediaSession;
    private ExoPlayer player;
    private final ExecutorService statsExecutor = Executors.newSingleThreadExecutor();

    static boolean validFile(String s) { return s != null && s.matches("[A-Za-z0-9_-]{1,180}\\.mp3"); }
    static String validMode(String s) { return "shuffle".equals(s) || "off".equals(s) ? s : "repeat"; }
    private void applyMode(String requested) {
        String mode = validMode(requested);
        player.setRepeatMode(Player.REPEAT_MODE_ALL);
        player.setShuffleModeEnabled("shuffle".equals(mode));
        player.setPauseAtEndOfMediaItems("off".equals(mode));
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(MODE, mode).apply();
    }
    @Override public void onCreate() {
        super.onCreate();
        AudioAttributes attributes = new AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build();
        player = new ExoPlayer.Builder(this).setAudioAttributes(attributes, true)
                .setHandleAudioBecomingNoisy(true).setWakeMode(C.WAKE_MODE_LOCAL).build();
        applyMode(getSharedPreferences(PREFS, MODE_PRIVATE).getString(MODE, "repeat"));
        player.addListener(new ListenCounter());
        Intent openAtlas = new Intent(this, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent sessionActivity = PendingIntent.getActivity(this, 0, openAtlas,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        mediaSession = new MediaSession.Builder(this, player).setSessionActivity(sessionActivity)
                .setCallback(new MediaSession.Callback() {
                    @Override public MediaSession.ConnectionResult onConnect(MediaSession session,
                            MediaSession.ControllerInfo controller) {
                        if (getPackageName().equals(controller.getPackageName())) {
                            return new MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                                    .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS
                                            .buildUpon().add(SET_MODE).build()).build();
                        }
                        if (!controller.isTrusted()) return MediaSession.ConnectionResult.reject();
                        return new MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                                .setAvailablePlayerCommands(player.getAvailableCommands().buildUpon()
                                        .remove(Player.COMMAND_CHANGE_MEDIA_ITEMS).build()).build();
                    }
                    @Override public ListenableFuture<SessionResult> onCustomCommand(MediaSession session,
                            MediaSession.ControllerInfo controller, SessionCommand command, Bundle args) {
                        if (getPackageName().equals(controller.getPackageName()) && SET_MODE.equals(command)) {
                            applyMode(args.getString(MODE, "repeat"));
                            return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_SUCCESS));
                        }
                        return Futures.immediateFuture(new SessionResult(SessionResult.RESULT_ERROR_NOT_SUPPORTED));
                    }
                    @Override public ListenableFuture<List<MediaItem>> onAddMediaItems(MediaSession session,
                            MediaSession.ControllerInfo controller, List<MediaItem> requested) {
                        if (!getPackageName().equals(controller.getPackageName()))
                            return Futures.immediateFailedFuture(new SecurityException("Atlas only"));
                        List<MediaItem> resolved = new ArrayList<>();
                        for (MediaItem item : requested) {
                            if (!validFile(item.mediaId)) return Futures.immediateFailedFuture(new IllegalArgumentException("Invalid MP3"));
                            resolved.add(item.buildUpon().setUri(Uri.parse(AUDIO_BASE + item.mediaId)).build());
                        }
                        return Futures.immediateFuture(resolved);
                    }
                }).build();
    }
    @Override public MediaSession onGetSession(MediaSession.ControllerInfo controllerInfo) { return mediaSession; }

    // The website counts only completed listens (at least 95% actual playing time).
    // Native playback has no HTML audio events, so count on the service instead.
    private final class ListenCounter implements Player.Listener {
        private String file = "";
        private long duration = 0, listened = 0, started = -1;
        private boolean counted = false;
        private void stopClock() {
            if (started >= 0) { listened += Math.max(0, SystemClock.elapsedRealtime() - started); started = -1; }
        }
        private void reset(String next) { stopClock(); file=next; duration=0; listened=0; counted=false; }
        private void finish(long endPosition) {
            stopClock();
            if (!counted && validFile(file) && duration >= 10000 && endPosition >= duration-1500
                    && listened >= duration*0.95/Math.max(0.5, player.getPlaybackParameters().speed)) {
                counted=true; recordListen(file);
            }
        }
        @Override public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) {
            stopClock();
            if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) finish(oldPosition.positionMs);
            String next = newPosition.mediaItem == null ? "" : newPosition.mediaItem.mediaId;
            if (!file.equals(next) || reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION
                    || (counted && newPosition.positionMs < 1500)) reset(next);
        }
        @Override public void onMediaItemTransition(MediaItem mediaItem, int reason) {
            String next = mediaItem == null ? "" : mediaItem.mediaId;
            if (!file.equals(next)) reset(next);
        }
        @Override public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM)
                finish(player.getCurrentPosition());
        }
        @Override public void onPlaybackStateChanged(int state) {
            if (state == Player.STATE_ENDED) finish(player.getCurrentPosition());
        }
        @Override public void onEvents(Player p, Player.Events events) {
            MediaItem item=p.getCurrentMediaItem(); String next=item==null?"":item.mediaId;
            if (!file.equals(next)) reset(next);
            long d=p.getDuration(); if(d>0 && d!=C.TIME_UNSET) duration=d;
            if (p.isPlaying() && !counted) { if(started<0) started=SystemClock.elapsedRealtime(); }
            else stopClock();
        }
    }
    private void recordListen(String file) {
        final String eventId = UUID.randomUUID().toString();
        statsExecutor.execute(() -> {
            HttpURLConnection connection = null;
            try {
                byte[] bytes=new JSONObject().put("track",file).put("eventId",eventId).toString().getBytes(StandardCharsets.UTF_8);
                connection=(HttpURLConnection)new URL("https://figuramaster-stats.figuramaster1966.workers.dev/api/play").openConnection();
                connection.setRequestMethod("POST"); connection.setConnectTimeout(10000); connection.setReadTimeout(10000);
                connection.setRequestProperty("Content-Type","application/json"); connection.setDoOutput(true);
                connection.setInstanceFollowRedirects(false); connection.setFixedLengthStreamingMode(bytes.length);
                try(java.io.OutputStream out=connection.getOutputStream()){out.write(bytes);}
                int result=connection.getResponseCode();
                if(result<200 || result>=300) Log.w("FIGURAMASTER", "Listen API HTTP " + result);
            } catch(Exception e) { Log.w("FIGURAMASTER","Listen API unavailable",e); }
            finally {if(connection!=null)connection.disconnect();}
        });
    }
    @Override public void onDestroy() {
        if (mediaSession != null) { mediaSession.release(); mediaSession=null; }
        if(player!=null){player.release();player=null;}
        statsExecutor.shutdown();
        super.onDestroy();
    }
}
