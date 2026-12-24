package io.github.vxhxnx.banjina;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * Côté système : repère le moment où l'écran s'assombrit et demande à l'appli de regarder.
 * La caméra reste dans le processus de l'appli : une erreur là-bas ne touche pas le système.
 */
public class Hook implements IXposedHookLoadPackage {
    private static final int POLICY_DIM = 2; // DisplayPowerRequest.POLICY_DIM

    private volatile int policy = -1;
    private Handler handler;
    private ServiceConnection current;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if (!"android".equals(lp.packageName)) return;
        try {
            Class<?> display = XposedHelpers.findClass(
                    "com.android.server.display.DisplayManagerService$LocalService", lp.classLoader);
            int hooked = XposedBridge.hookAllMethods(display, "requestPowerState", new XC_MethodHook() {
                @Override
                protected void beforeHookedMethod(MethodHookParam param) {
                    try {
                        if ((Integer) param.args[0] != 0) return; // écran principal seulement
                        int now = XposedHelpers.getIntField(param.args[1], "policy");
                        int before = policy;
                        policy = now;
                        // On est sous le verrou de l'alimentation : on ne fait que poster.
                        if (now == POLICY_DIM && before != POLICY_DIM) handler().post(Hook.this::ask);
                    } catch (Throwable t) {
                        XposedBridge.log("Banjina: " + t);
                    }
                }
            }).size();
            XposedBridge.log("Banjina: hooks=" + hooked);
        } catch (Throwable t) {
            XposedBridge.log("Banjina: " + t);
        }
    }

    private synchronized Handler handler() {
        if (handler == null) {
            HandlerThread thread = new HandlerThread("banjina");
            thread.start();
            handler = new Handler(thread.getLooper());
        }
        return handler;
    }

    private Context context() {
        Class<?> at = XposedHelpers.findClass("android.app.ActivityThread", null);
        Object thread = XposedHelpers.callStaticMethod(at, "currentActivityThread");
        return (Context) XposedHelpers.callMethod(thread, "getSystemContext");
    }

    private void ask() {
        try {
            if (current != null) return; // une vérification est déjà en cours
            final Context context = context();
            final Messenger reply = new Messenger(new Handler(handler.getLooper(), msg -> {
                if (msg.what == LookService.RESULT) {
                    if (msg.arg1 == LookService.FACE && policy == POLICY_DIM) keepAwake(context);
                    release(context);
                }
                return true;
            }));
            current = new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder binder) {
                    handler.post(() -> {
                        try {
                            Message msg = Message.obtain(null, LookService.LOOK);
                            msg.replyTo = reply;
                            new Messenger(binder).send(msg);
                        } catch (Throwable t) {
                            XposedBridge.log("Banjina: " + t);
                            release(context);
                        }
                    });
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    handler.post(() -> release(context));
                }
            };
            Intent intent = new Intent().setClassName("io.github.vxhxnx.banjina",
                    "io.github.vxhxnx.banjina.LookService");
            // BIND_INCLUDE_CAPABILITIES : le système prête à l'appli le droit d'utiliser la caméra.
            int flags = Context.BIND_AUTO_CREATE | Context.BIND_INCLUDE_CAPABILITIES
                    | Context.BIND_IMPORTANT;
            Object user = XposedHelpers.getStaticObjectField(UserHandle.class, "CURRENT");
            boolean bound = (Boolean) XposedHelpers.callMethod(context, "bindServiceAsUser",
                    new Class<?>[]{Intent.class, ServiceConnection.class, int.class, UserHandle.class},
                    intent, current, flags, user);
            if (!bound) release(context);
            else handler.postDelayed(timeout, 6000);
        } catch (Throwable t) {
            XposedBridge.log("Banjina: " + t);
            current = null;
        }
    }

    private final Runnable timeout = () -> release(context());

    private void release(Context context) {
        handler.removeCallbacks(timeout);
        if (current == null) return;
        try {
            context.unbindService(current);
        } catch (Throwable t) {
            XposedBridge.log("Banjina: " + t);
        }
        current = null;
    }

    /** Relance le délai de mise en veille, comme un toucher de l'écran. */
    private void keepAwake(Context context) {
        PowerManager power = context.getSystemService(PowerManager.class);
        XposedHelpers.callMethod(power, "userActivity",
                new Class<?>[]{long.class, int.class, int.class}, SystemClock.uptimeMillis(), 0, 0);
    }
}
