package ru.parma.invest.client;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;

/** Isolated OS notification smoke test and restricted RC diagnostic notification. */
final class ParmaNotifications {
    private static final String CHANNEL = "parma_invest_rc_diagnostic";
    private static final int PERMISSION_REQUEST = 63001;
    private ParmaNotifications() {}

    static void requestLocalTest(Activity activity) {
        if (Build.VERSION.SDK_INT >= 33 &&
            activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, PERMISSION_REQUEST);
            return;
        }
        post(activity, "PARMA INVEST — проверка", "Локальное уведомление работает. Доставка с сервера ещё не проверена.");
    }

    static boolean onPermissionResult(Activity activity, int code, int[] grants) {
        if (code != PERMISSION_REQUEST) return false;
        if (grants.length > 0 && grants[0] == PackageManager.PERMISSION_GRANTED) {
            post(activity, "PARMA INVEST — проверка", "Локальное уведомление работает. Доставка с сервера ещё не проверена.");
        }
        return true;
    }

    static boolean post(Context context, String title, String body) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false;
        NotificationManager manager = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (manager == null) return false;
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel = new NotificationChannel(CHANNEL, "Парма Инвест",
                NotificationManager.IMPORTANCE_DEFAULT);
            channel.setDescription("Проверка уведомлений; не является инвестиционной рекомендацией.");
            manager.createNotificationChannel(channel);
        }
        Notification.Builder builder = Build.VERSION.SDK_INT >= 26 ?
            new Notification.Builder(context, CHANNEL) : new Notification.Builder(context);
        android.content.Intent open=new android.content.Intent(context,MainActivity.class)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP);
        builder.setContentIntent(android.app.PendingIntent.getActivity(context,12,open,
            android.app.PendingIntent.FLAG_UPDATE_CURRENT | android.app.PendingIntent.FLAG_IMMUTABLE));
        builder.setSmallIcon(android.R.drawable.stat_notify_more)
            .setContentTitle(title)
            .setContentText(body)
            .setAutoCancel(true);
        manager.notify(10001, builder.build());
        return true;
    }
}

