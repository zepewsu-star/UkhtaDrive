package ru.parma.invest.client;

import android.content.Context;
import android.content.SharedPreferences;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;
import java.util.Map;

/**
 * RC gate: only neutral diagnostic messages are accepted.
 * No trading actions, advice, links or arbitrary incoming commands are executed.
 */
public final class ParmaMessagingService extends FirebaseMessagingService {
    private static final String PREFS = "parma_rc_fcm";
    static void saveToken(Context ctx, String token) {
        if (token == null || token.trim().isEmpty()) return;
        SharedPreferences p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        p.edit().putString("device_token", token).apply();
    }

    static boolean hasToken(Context ctx) {
        return !ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("device_token", "").isEmpty();
    }

    @Override public void onNewToken(String token) {
        super.onNewToken(token);
        saveToken(this, token);
    }

    @Override public void onMessageReceived(RemoteMessage remoteMessage) {
        Map<String,String> data = remoteMessage.getData();
        if ("rc_receipt_test".equals(data.get("kind"))) {
            String nonce=data.get("challenge");
            if (nonce==null || !nonce.matches("[0-9a-f]{64}")) return;
            getSharedPreferences(PREFS,MODE_PRIVATE).edit()
                .putLong("received_ms",System.currentTimeMillis()).putString("receipt_nonce",nonce).apply();
            ParmaNotifications.post(this,"PARMA INVEST — диагностика","Тестовое сообщение доставлено на телефон.");
            return;
        }
        boolean diagnosticData = "rc_diagnostic".equals(data.get("kind"));
        // Firebase Console sends a notification payload for a test message.
        // Only show a generic receipt: no external message content is trusted as advice.
        if (!diagnosticData && remoteMessage.getNotification() == null) return;
        String text = diagnosticData ? data.get("body") : "Тестовый PUSH получен из Firebase Console.";
        if (text == null || text.trim().isEmpty()) text = "Тест связи с сервером PARMA INVEST.";
        if (text.length() > 180) text = text.substring(0, 180);
        ParmaNotifications.post(this, "PARMA INVEST — диагностика", text);
    }
}
