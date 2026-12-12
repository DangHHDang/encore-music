package com.tune10;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.view.KeyEvent;

/** Headset and media keys, forwarded to the player. */
public final class MediaButtonReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context c, Intent intent) {
        KeyEvent e = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
        if (e == null || e.getAction() != KeyEvent.ACTION_DOWN || e.getRepeatCount() > 0) return;
        String action;
        switch (e.getKeyCode()) {
            case KeyEvent.KEYCODE_HEADSETHOOK:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                action = PlayerService.ACTION_TOGGLE;
                break;
            // Separate play and pause keys (lock screen controls): a pause must never start the music.
            case KeyEvent.KEYCODE_MEDIA_PLAY:
                action = PlayerService.ACTION_PLAY;
                break;
            case KeyEvent.KEYCODE_MEDIA_PAUSE:
                action = PlayerService.ACTION_PAUSE;
                break;
            case KeyEvent.KEYCODE_MEDIA_NEXT:
                action = PlayerService.ACTION_NEXT;
                break;
            case KeyEvent.KEYCODE_MEDIA_PREVIOUS:
                action = PlayerService.ACTION_PREV;
                break;
            default:
                return;
        }
        c.startService(new Intent(c, PlayerService.class).setAction(action));
    }
}
