package com.doubao.rescue;

import android.content.Context;
import android.media.AudioManager;
import android.util.Log;

/**
 * HOME 被我们吞掉后，视频 App 收不到前台切换信号，常会继续在后台放声音。
 * 这里在「回到三方桌面」后短暂持有音频焦点：正常播放器收到焦点丢失都会暂停/静音；
 * 一旦用户真的打开别的播放器，它会抢焦点，我们收到 AUDIOFOCUS_LOSS 就主动放手。
 */
public class AudioHold {

    private static final String TAG = "DoubaoGuard";
    private static AudioManager am;
    private static AudioManager.OnAudioFocusChangeListener listener;
    private static boolean holding;

    public static void hold(Context ctx) {
        if (holding) return;
        try {
            final AudioManager a = (AudioManager) ctx.getApplicationContext()
                    .getSystemService(Context.AUDIO_SERVICE);
            if (a == null) return;
            AudioManager.OnAudioFocusChangeListener l =
                    new AudioManager.OnAudioFocusChangeListener() {
                        public void onAudioFocusChange(int f) {
                            if (f == AudioManager.AUDIOFOCUS_LOSS) {
                                Log.i(TAG, "audio focus lost -> release");
                                release();
                            }
                        }
                    };
            int r = a.requestAudioFocus(l, AudioManager.STREAM_MUSIC,
                    AudioManager.AUDIOFOCUS_GAIN);
            am = a;
            listener = l;
            holding = (r == AudioManager.AUDIOFOCUS_REQUEST_GRANTED);
            Log.i(TAG, "audio focus hold result=" + r);
        } catch (Throwable t) {
            Log.w(TAG, "audio focus hold failed", t);
        }
    }

    public static void release() {
        try {
            if (am != null && listener != null) {
                am.abandonAudioFocus(listener);
                Log.i(TAG, "audio focus released");
            }
        } catch (Throwable t) {
            Log.w(TAG, "audio focus release failed", t);
        }
        am = null;
        listener = null;
        holding = false;
    }
}
