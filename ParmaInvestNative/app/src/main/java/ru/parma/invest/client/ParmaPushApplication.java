package ru.parma.invest.client;

import android.app.Application;
import android.content.Context;
import com.google.firebase.FirebaseApp;
import com.google.firebase.FirebaseOptions;
import com.google.firebase.messaging.FirebaseMessaging;

/**
 * FCM configuration is intentionally absent until the owner provisions a Firebase project.
 * No credentials or device tokens are embedded in the public source repository.
 */
public final class ParmaPushApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        if (!isConfigured(this)) return;
        try {
            FirebaseOptions opts = new FirebaseOptions.Builder()
                .setApplicationId(getString(R.string.parma_fcm_app_id))
                .setApiKey(getString(R.string.parma_fcm_api_key))
                .setProjectId(getString(R.string.parma_fcm_project_id))
                .setGcmSenderId(getString(R.string.parma_fcm_sender_id))
                .build();
            if (FirebaseApp.getApps(this).isEmpty()) FirebaseApp.initializeApp(this, opts);
            FirebaseMessaging.getInstance().getToken().addOnSuccessListener(
                token -> ParmaMessagingService.saveToken(this, token)
            );
        } catch (RuntimeException ignored) {
            // Application remains usable when FCM is not configured or unavailable.
        }
    }

    static boolean isConfigured(Context c) {
        return !c.getString(R.string.parma_fcm_app_id).trim().isEmpty()
            && !c.getString(R.string.parma_fcm_api_key).trim().isEmpty()
            && !c.getString(R.string.parma_fcm_project_id).trim().isEmpty()
            && !c.getString(R.string.parma_fcm_sender_id).trim().isEmpty();
    }
}
