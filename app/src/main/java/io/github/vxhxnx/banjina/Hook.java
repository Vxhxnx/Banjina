package io.github.vxhxnx.banjina;

import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.PowerManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.provider.Settings;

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

    static final int VERSION = 2; // même numéro que versionCode
    static final String PKG = "io.github.vxhxnx.banjina";
    static final String PING = PKG + ".PING";
    static final String PERMISSION = PKG + ".permission.SYSTEM";
    static final String HIDE_DOT = "banjina_hide_dot";
    private static final int POLICY_BRIGHT = 3;

    private volatile int policy = -1;
    /** Faux après un échec (caméra bloquée, appli désactivée) : l'assombrissement normal revient. */
    private volatile boolean holdBright = true;
    private boolean registered;
    private Handler handler;
    private ServiceConnection current;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lp) {
        if ("com.android.systemui".equals(lp.packageName)) {
            Indicator.hook(lp.classLoader);
            return;
        }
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
                        if (before == -1) handler().postDelayed(Hook.this::register, 10000);
                        // On est sous le verrou de l'alimentation : on ne fait que poster.
                        if (now != POLICY_DIM) return;
                        if (before != POLICY_DIM) handler().post(Hook.this::ask);
                        if (holdBright) { // l'écran reste lumineux pendant que la caméra regarde
                            Object copy = XposedHelpers.newInstance(param.args[1].getClass(), param.args[1]);
                            XposedHelpers.setIntField(copy, "policy", POLICY_BRIGHT);
                            param.args[1] = copy;
                        }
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

    /** Permet à l'appli de savoir si le module tourne, et de transmettre l'option du voyant. */
    private void register() {
        if (registered) return;
        try {
            BroadcastReceiver receiver = new BroadcastReceiver() {
                @Override
                public void onReceive(Context c, Intent intent) {
                    try {
                        if (intent.hasExtra("hide")) {
                            Settings.Global.putInt(c.getContentResolver(), HIDE_DOT,
                                    intent.getBooleanExtra("hide", false) ? 1 : 0);
                        }
                        setResultCode(VERSION);
                    } catch (Throwable t) {
                        XposedBridge.log("Banjina: " + t);
                    }
                }
            };
            XposedHelpers.callMethod(context(), "registerReceiver",
                    new Class<?>[]{BroadcastReceiver.class, IntentFilter.class, String.class,
                            Handler.class, int.class},
                    receiver, new IntentFilter(PING), PERMISSION, handler, 2 /* RECEIVER_EXPORTED */);
            registered = true;
        } catch (Throwable t) {
            XposedBridge.log("Banjina: " + t);
            handler.postDelayed(this::register, 10000);
        }
    }

    /** Vrai si l'interrupteur « accès à la caméra » du téléphone est coupé. */
    private boolean cameraBlocked(Context context) {
        try {
            Object privacy = context.getSystemService("sensor_privacy");
            return (Boolean) XposedHelpers.callMethod(privacy, "isSensorPrivacyEnabled",
                    new Class<?>[]{int.class, int.class}, 1 /* logiciel */, 2 /* caméra */);
        } catch (Throwable t) {
            XposedBridge.log("Banjina: " + t);
            return false;
        }
    }

    private void ask() {
        try {
            if (current != null) return; // une vérification est déjà en cours
            final Context context = context();
            final Messenger reply = new Messenger(new Handler(handler.getLooper(), msg -> {
                if (msg.what == LookService.RESULT) {
                    holdBright = msg.arg1 != LookService.OFF && msg.arg1 != LookService.ERROR
                            && msg.arg1 != LookService.BLOCKED;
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
                            msg.arg1 = cameraBlocked(context) ? 1 : 0;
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
            if (!bound) {
                holdBright = false;
                release(context);
            }
            else handler.postDelayed(timeout, 6000);
        } catch (Throwable t) {
            XposedBridge.log("Banjina: " + t);
            holdBright = false;
            current = null;
        }
    }

    private final Runnable timeout = () -> {
        holdBright = false; // pas de réponse
        release(context());
    };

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
