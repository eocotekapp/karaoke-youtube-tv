package vn.karaoke.youtube;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * v1.0.40: RELAUNCH AFTER UPDATE. The system sends MY_PACKAGE_REPLACED
 * to the NEW version right after an update install replaces the old one.
 * This receiver restarts PlayerService (which re-opens the RemoteServer
 * + Pinggy tunnel) and re-opens the main activity, so the app comes
 * back by itself after a (now automatic) update — no tap on the launcher.
 * The queue survives in SharedPreferences; nothing is cleared here.
 * Playback is NOT auto-resumed — the app just comes back to the state
 * it was in (service running, panel live); the user presses play.
 *
 * HONEST LIMIT: on API 30 a background activity start from a receiver
 * may be silently dropped by the system (background activity-start
 * restriction), and startForegroundService from the background can
 * throw. Both calls are wrapped in try/catch and logged ("Cap nhat: ...").
 * The primary relaunch path is the AutoInstallService tapping "Mở" on
 * the installer's finished screen; this receiver is the backup for when
 * the installer is dismissed without tapping Open. Unproven on the real
 * box until the first auto-update lands.
 */
public class UpdateRelaunchReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context ctx, Intent intent) {
        String action = intent == null ? null : intent.getAction();
        if (!Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) return;
        StartupLog.log("Cap nhat: da cai xong, mo lai app");
        try {
            Intent si = new Intent(ctx.getApplicationContext(), PlayerService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(si);
            else ctx.startService(si);
            StartupLog.log("Cap nhat: da goi PlayerService");
        } catch (Throwable t) {
            StartupLog.log("Cap nhat: goi PlayerService LOI: " + t);
        }
        try {
            Intent ai = new Intent(ctx.getApplicationContext(), KaraokeActivity.class);
            ai.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            ctx.startActivity(ai);
            StartupLog.log("Cap nhat: da mo man hinh chinh");
        } catch (Throwable t) {
            StartupLog.log("Cap nhat: mo man hinh chinh LOI: " + t);
        }
    }
}
