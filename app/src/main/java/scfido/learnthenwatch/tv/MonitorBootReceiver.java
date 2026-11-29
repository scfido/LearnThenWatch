package scfido.learnthenwatch.tv;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Boot, upgrades and the end of a pause restore monitoring behind the current TV screen. */
public final class MonitorBootReceiver extends BroadcastReceiver {
    private static final String RESUME_VIEWING_CONTROL = "scfido.learnthenwatch.tv.RESUME_VIEWING_CONTROL";

    static boolean scheduleViewingResume(Context context) {
        long until = LearningRepository.viewingPausedUntil(context);
        Intent intent = new Intent(context, MonitorBootReceiver.class).setAction(RESUME_VIEWING_CONTROL);
        int flags = PendingIntent.FLAG_IMMUTABLE | (until == 0 ? PendingIntent.FLAG_NO_CREATE : 0);
        PendingIntent pending = PendingIntent.getBroadcast(context, 0, intent, flags);
        if (pending != null) {
            AlarmManager alarms = context.getSystemService(AlarmManager.class);
            if (until == 0) {
                alarms.cancel(pending);
                pending.cancel();
            } else {
                alarms.setExactAndAllowWhileIdle(AlarmManager.RTC, until, pending);
            }
        }
        return until != 0;
    }

    @Override public void onReceive(Context context, Intent intent) {
        if (Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(intent.getAction())
                || RESUME_VIEWING_CONTROL.equals(intent.getAction())) {
            PendingResult pending = goAsync();
            PlaybackAccessService service = PlaybackAccessService.instance;
            if (RESUME_VIEWING_CONTROL.equals(intent.getAction()) && service != null) service.requestSample();
            MonitorRecovery.request(context, pending::finish);
        }
    }
}
