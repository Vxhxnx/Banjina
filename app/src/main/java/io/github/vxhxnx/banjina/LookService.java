package io.github.vxhxnx.banjina;

import android.app.Service;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;

/** Répond au système : y a-t-il un visage devant l'écran ? */
public class LookService extends Service {
    static final int LOOK = 1, RESULT = 2;
    static final int FACE = 1, NO_FACE = 0, DARK = 2, ERROR = 3, OFF = 4, BLOCKED = 5;

    static SharedPreferences prefs(android.content.Context c) {
        return c.getSharedPreferences("banjina", MODE_PRIVATE);
    }

    private final Messenger messenger = new Messenger(new Handler(Looper.getMainLooper(), msg -> {
        if (msg.what != LOOK) return false;
        final Messenger reply = msg.replyTo;
        if (!prefs(this).getBoolean("enabled", true)) {
            send(reply, OFF);
            return true;
        }
        if (msg.arg1 == 1) { // accès à la caméra coupé : on ne l'ouvre pas
            record(reply, BLOCKED);
            return true;
        }
        new Looker(this).look(result -> record(reply, result));
        return true;
    }));

    private void record(Messenger reply, int result) {
        prefs(this).edit().putLong("time", System.currentTimeMillis()).putInt("result", result).apply();
        send(reply, result);
    }

    private static void send(Messenger reply, int result) {
        try {
            reply.send(Message.obtain(null, RESULT, result, 0));
        } catch (RemoteException ignored) {
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return messenger.getBinder();
    }
}
