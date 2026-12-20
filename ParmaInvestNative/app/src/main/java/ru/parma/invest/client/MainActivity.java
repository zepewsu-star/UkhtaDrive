package ru.parma.invest.client;

import android.app.Activity;
import android.app.AlertDialog;
import android.hardware.biometrics.BiometricPrompt;
import android.os.CancellationSignal;
import javax.crypto.Cipher;
import android.security.keystore.KeyPermanentlyInvalidatedException;
import android.os.Bundle;
import android.graphics.Color;
import java.util.Locale;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.CookieHandler;
import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Authenticated forecast client. */
public class MainActivity extends Activity {
    private static final String BASE = "https://invest.snt-parma.ru/panel/";
    private static final int BG = Color.rgb(11,17,25);
    private static final int PANEL = Color.rgb(22,33,48);
    private static final int GOLD = Color.rgb(104,224,195);
    private static final int WHITE = Color.rgb(239,243,247);
    private static final int MUTED = Color.rgb(168,182,194);
    private static final int GREEN = Color.rgb(104,224,195);
    private final CookieManager cookies = new CookieManager(null,CookiePolicy.ACCEPT_ORIGINAL_SERVER);
    private LinearLayout root, content, tabs;
    private TextView notice;
    private EditText password;
    private Button loginButton;
    private JSONObject summary, analyst, system, market;
    private int radarLoadingId=-1;
    private String activeTab="home";
    private boolean loading=false;
    private boolean dashboardVisible=false;
    private boolean unlockOnResume=false;
    private boolean biometricDialogOpen=false;
    private String passwordForBiometricSetup=null;
    private boolean pushBusy=false;
    private static final String RC_PUSH_ENABLED="parma_rc_push_enabled";
    private static final String RC_PUSH_DEVICE="parma_rc_push_device_id";
    private static final String RECEIPT_PREFS="parma_rc_fcm";
    private boolean receiptSending=false;
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener receiptListener=
        (prefs,key)->{ if("receipt_nonce".equals(key)) runOnUiThread(this::sendPendingReceipt); };

    private JSONObject receiptRequest(String action,String nonce) throws Exception {
        JSONObject boot=new JSONObject(request("GET","fcm_device.php",null));
        String csrf=boot.getString("csrf");
        String body="csrf="+URLEncoder.encode(csrf,"UTF-8")+"&action="+action+"&device_id="+rcPushDeviceId();
        if(!nonce.isEmpty()) body+="&challenge="+URLEncoder.encode(nonce,"UTF-8");
        return new JSONObject(request("POST","fcm_device.php",body));
    }
    private void sendPendingReceipt() {
        android.content.SharedPreferences prefs=getSharedPreferences(RECEIPT_PREFS,MODE_PRIVATE);
        String nonce=prefs.getString("receipt_nonce","");
        if(receiptSending || !dashboardVisible || !rcPushEnabled() || !nonce.matches("[0-9a-f]{64}")) return;
        if(System.currentTimeMillis()-prefs.getLong("received_ms",0)>600000L) return;
        receiptSending=true;
        new Thread(()->{
            boolean accepted=false;
            try { accepted=receiptRequest("receipt_ack",nonce).optBoolean("ok"); }
            catch(Exception ignored) { /* Retry after login or resume. */ }
            final boolean done=accepted;
            runOnUiThread(()->{
                receiptSending=false;
                if(nonce.equals(prefs.getString("receipt_nonce",""))) {
                    if(done) prefs.edit().remove("receipt_nonce").remove("received_ms").apply();
                } else sendPendingReceipt();
            });
        }).start();
    }

    private boolean rcPushEnabled() {
        return getPreferences(MODE_PRIVATE).getBoolean(RC_PUSH_ENABLED,false);
    }
    private String rcPushDeviceId() {
        android.content.SharedPreferences prefs=getPreferences(MODE_PRIVATE);
        String id=prefs.getString(RC_PUSH_DEVICE,"");
        if(id.matches("[0-9a-f]{32}")) return id;
        id=java.util.UUID.randomUUID().toString().replace("-","");
        prefs.edit().putString(RC_PUSH_DEVICE,id).apply();
        return id;
    }
    /** Opt-in by a deliberate tap; sync after login using the authenticated panel session. */
    private void rcRegisterPush(boolean enable,boolean interactive) {
        if(pushBusy)return;
        pushBusy=true;
        if(enable && !ParmaPushApplication.isConfigured(this)) {
            pushBusy=false;
            if(interactive) new AlertDialog.Builder(this).setMessage("Firebase не настроен.")
                .setPositiveButton("ОК",null).show();
            return;
        }
        if(enable) {
            com.google.firebase.messaging.FirebaseMessaging.getInstance().getToken()
                .addOnCompleteListener(task -> {
                    if(!task.isSuccessful()||task.getResult()==null||task.getResult().trim().isEmpty()) {
                        pushBusy=false;
                        if(interactive) new AlertDialog.Builder(this)
                            .setTitle("Нет FCM-токена")
                            .setMessage("Проверь Google Play Services и интернет.")
                            .setPositiveButton("ОК",null).show();
                        return;
                    }
                    ParmaMessagingService.saveToken(this,task.getResult());
                    rcSendRegistration(true,task.getResult(),interactive);
                });
        } else rcSendRegistration(false,"",interactive);
    }
    private void rcSendRegistration(boolean enable,String token,boolean interactive) {
        new Thread(()->{
            String error=null;
            try {
                JSONObject bootstrap=new JSONObject(request("GET","fcm_device.php",null));
                if(!bootstrap.optBoolean("ok"))throw new Exception("Не авторизован на сервере.");
                String csrf=bootstrap.optString("csrf","");
                if(csrf.length()<20)throw new Exception("Нет CSRF-токена.");
                String data="csrf="+URLEncoder.encode(csrf,"UTF-8")
                    +"&action="+(enable?"register":"unregister")
                    +"&device_id="+URLEncoder.encode(rcPushDeviceId(),"UTF-8");
                if(enable)data+="&device_token="+URLEncoder.encode(token,"UTF-8");
                JSONObject receipt=new JSONObject(request("POST","fcm_device.php",data));
                if(!receipt.optBoolean("ok")||
                    (enable&&!receipt.optBoolean("registered")))
                    throw new Exception("Сервер не подтвердил регистрацию.");
            } catch(Exception ex) {
                error=ex.getMessage();
            }
            final String failure=error;
            runOnUiThread(()->{
                pushBusy=false;
                if(failure==null) {
                    getPreferences(MODE_PRIVATE).edit()
                        .putBoolean(RC_PUSH_ENABLED,enable).apply();
                    if("system".equals(activeTab) && dashboardVisible)setTab("system");
                }
                if(interactive)new AlertDialog.Builder(this)
                    .setTitle(failure==null?"PARMA INVEST — готово":"PARMA INVEST — ошибка")
                    .setMessage(failure==null?
                        (enable?"Телефон зарегистрирован на Hostia. Уведомления о прогнозах включены.":
                            "Телефон отключён от автоматических PUSH.") :
                        "Не удалось связать телефон с сервером. "+failure)
                    .setPositiveButton("ОК",null).show();
            });
        }).start();
    }


    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        CookieHandler.setDefault(cookies);
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        // На Android 11+ используем полноэкранную область и сами учитываем системные панели.
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            getWindow().setDecorFitsSystemWindows(false);
        }
        showLogin(null);
        if (BiometricVault.isEnabled(this)) {
            getWindow().getDecorView().post(this::beginBiometricLogin);
        }
    }
    // После возврата из другого приложения снова закрываем финансовые данные.
    @Override protected void onStop() {
        if (dashboardVisible && BiometricVault.isEnabled(this) && !biometricDialogOpen) {
            unlockOnResume=true;
            dashboardVisible=false;generation++;
        }
        getSharedPreferences(RECEIPT_PREFS,MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(receiptListener);
        super.onStop();
    }
    @Override protected void onStart() {
        super.onStart();
        getSharedPreferences(RECEIPT_PREFS,MODE_PRIVATE).registerOnSharedPreferenceChangeListener(receiptListener);
        sendPendingReceipt();
        if (unlockOnResume) {
            unlockOnResume=false;
            showLogin(null);
            getWindow().getDecorView().post(this::beginBiometricLogin);
        }
    }
    private int dp(int n) { return (int)(n*getResources().getDisplayMetrics().density+.5f); }
    private GradientDrawable surface(int color,int radius) {
        GradientDrawable bg=new GradientDrawable();
        bg.setColor(color); bg.setCornerRadius(dp(radius)); return bg;
    }
    private TextView text(String value,int size,int color,boolean bold) {
        TextView t=new TextView(this);
        t.setText(value); t.setTextColor(color); t.setTextSize(size);
        if(bold) t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        t.setLineSpacing(dp(2),1f);
        return t;
    }
    private LinearLayout vertical() {
        LinearLayout l=new LinearLayout(this); l.setOrientation(LinearLayout.VERTICAL); return l;
    }
    private LinearLayout.LayoutParams margins(int bottom) {
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.bottomMargin=dp(bottom); return lp;
    }
    private void add(LinearLayout parent,View view,int bottom) { parent.addView(view,margins(bottom)); }
    private void frame() {
        root=vertical(); root.setBackgroundColor(BG);
        final int horizontal=dp(18), top=dp(18), bottom=dp(12);
        root.setPadding(horizontal,top,horizontal,bottom);
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            root.setOnApplyWindowInsetsListener((view,insets)->{
                android.graphics.Insets system=insets.getInsets(
                    android.view.WindowInsets.Type.systemBars()
                    | android.view.WindowInsets.Type.displayCutout() | android.view.WindowInsets.Type.ime());
                // Нижнее меню остаётся над системной навигацией Android (кнопки/жесты).
                view.setPadding(horizontal+system.left,top+system.top,
                    horizontal+system.right,bottom+system.bottom);
                return insets;
            });
        }
        setContentView(root);
    }
    private Button button(String label,boolean primary) {
        Button b=new Button(this);
        b.setText(label); b.setAllCaps(false); b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        b.setTextColor(primary?BG:WHITE);
        b.setBackground(surface(primary?GOLD:PANEL,12));
        b.setMinimumHeight(dp(52)); return b;
    }
    private void showLogin(String error) {
        generation++;loading=false; dashboardVisible=false; frame();
        LinearLayout header=vertical();
        header.setPadding(dp(7),dp(24),dp(7),dp(18));
        add(header,text("▂▅▇   ПАРМА ИНВЕСТ",12,GOLD,true),22);
        add(header,text("Мои прогнозы",29,WHITE,true),8);
        add(header,text("Цены, исследования и прогнозы",16,MUTED,false),8);
        root.addView(header,margins(35));
        add(root,text("Вход",18,WHITE,true),10);
        add(root,text(BiometricVault.isEnabled(this)
            ? "Войти можно по отпечатку или паролю панели invest.snt-parma.ru."
            : "Первый вход — по паролю панели. Затем можно включить отпечаток.",
            14,MUTED,false),22);
        password=new EditText(this);
        password.setSingleLine(true); password.setHint("Пароль панели");
        password.setTextColor(WHITE); password.setHintTextColor(MUTED);
        password.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD);
        password.setPadding(dp(14),dp(12),dp(14),dp(12));
        password.setBackground(surface(PANEL,10));
        add(root,password,12);
        loginButton=button("Войти",true);
        loginButton.setOnClickListener(v->login());
        add(root,loginButton,12);
        if (BiometricVault.isEnabled(this) && BiometricVault.isSupported(this)) {
            Button finger=button("Войти по отпечатку",false);
            finger.setOnClickListener(v->beginBiometricLogin());
            add(root,finger,12);
        }
        notice=text(error==null?"Пароль тот же, что на сайте":error,
            13,error==null?MUTED:GOLD,false);
        add(root,notice,10);
    }
    private void login() {
        if(loading || password==null) return;
        final String pass=password.getText().toString();
        if(pass.isEmpty()) { notice.setText("Введи пароль."); return; }
        loginWithPassword(pass,false);
    }
    private void loginWithPassword(final String pass,final boolean fromBiometric) {
        if(loading) return;
        loading=true;
        if(loginButton!=null) loginButton.setEnabled(false);
        if(notice!=null) notice.setText("Проверяем доступ к серверу…");
        new Thread(()->{
            try {
                String html=request("GET","index.php",null);
                Matcher m=Pattern.compile("name=[\\\"']csrf[\\\"'][^>]*value=[\\\"']([^\\\"']+)[\\\"']").matcher(html);
                if(!m.find()) throw new Exception("Не найден токен авторизации.");
                String post="password="+URLEncoder.encode(pass,"UTF-8")
                    +"&csrf="+URLEncoder.encode(m.group(1),"UTF-8");
                request("POST","index.php",post);
                csrf=m.group(1);
                JSONObject first=call("home");
                runOnUiThread(()->{
                    summary=first;
                    loading=false;
                    passwordForBiometricSetup=fromBiometric?null:pass;
                    dashboard();
                    if(rcPushEnabled()) { rcRegisterPush(true,false); sendPendingReceipt(); }
                    // Предложение появляется один раз; в «Системе» можно включить позже.
                    if(!fromBiometric && !BiometricVault.isEnabled(this)
                         && BiometricVault.isSupported(this)
                         && !getPreferences(MODE_PRIVATE).getBoolean("biometric_offered",false)) {
                        getPreferences(MODE_PRIVATE).edit().putBoolean("biometric_offered",true).apply();
                        new AlertDialog.Builder(this)
                            .setTitle("Вход по отпечатку")
                            .setMessage("Включить вход по отпечатку? Пароль будет зашифрован ключом Android Keystore; открыть его сможет только подтверждённый отпечаток.")
                            .setPositiveButton("Включить",(d,w)->enableBiometric())
                            .setNegativeButton("Позже",null)
                            .show();
                    }
                });
            } catch(Exception ex) {
                runOnUiThread(()->showLogin("Не удалось войти: "+ex.getMessage()
                    +". Можно попробовать пароль ещё раз."));
            }
        }).start();
    }
    private BiometricPrompt prompt(String title,boolean enrollment,BiometricPrompt.AuthenticationCallback callback) {
        return new BiometricPrompt.Builder(this)
            .setTitle(title)
            .setSubtitle(enrollment?"Подтверди сохранение защищённого входа":"Подтверди вход в PARMA INVEST")
            .setAllowedAuthenticators(android.hardware.biometrics.BiometricManager.Authenticators.BIOMETRIC_STRONG)
            .setNegativeButton("Ввести пароль",getMainExecutor(),(dialog,which)->{})
            .build();
    }
    private void beginBiometricLogin() {
        if(loading || biometricDialogOpen || !BiometricVault.isEnabled(this)) return;
        if(!BiometricVault.isSupported(this)) {
            if(notice!=null)notice.setText("Отпечаток недоступен. Войди по паролю.");
            return;
        }
        try {
            Cipher cipher=BiometricVault.newDecryptCipher(this);
            biometricDialogOpen=true;
            BiometricPrompt.AuthenticationCallback cb=new BiometricPrompt.AuthenticationCallback() {
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    biometricDialogOpen=false;
                    try {
                        BiometricPrompt.CryptoObject crypto=result.getCryptoObject();
                        if(crypto==null || crypto.getCipher()==null)throw new Exception("Не получен ключ.");
                        String pass=BiometricVault.decrypt(thisActivity(),crypto.getCipher());
                        loginWithPassword(pass,true);
                    } catch(Exception ex) {
                        BiometricVault.forget(thisActivity());
                        showLogin("Доступ по отпечатку необходимо настроить заново. Войди по паролю.");
                    }
                }
                @Override public void onAuthenticationError(int code,CharSequence message) {
                    biometricDialogOpen=false;
                    if(notice!=null)notice.setText("Отпечаток отменён или недоступен. Можно войти по паролю.");
                }
                @Override public void onAuthenticationFailed() {
                    if(notice!=null)notice.setText("Отпечаток не распознан, попробуй ещё раз.");
                }
            };
            prompt("PARMA INVEST · Отпечаток",false,cb).authenticate(
                new BiometricPrompt.CryptoObject(cipher),new CancellationSignal(),getMainExecutor(),cb); 
        } catch(KeyPermanentlyInvalidatedException ex) {
            BiometricVault.forget(this);
            showLogin("Отпечатки на телефоне изменились. Войди по паролю и включи отпечаток заново.");
        } catch(Exception ex) {
            BiometricVault.forget(this);
            showLogin("Не удалось открыть защищённый ключ. Войди по паролю и настрой отпечаток заново.");
        }
    }
    private MainActivity thisActivity(){return this;}
    private void enableBiometric() {
        if(biometricDialogOpen || passwordForBiometricSetup==null) {
            if(notice!=null)notice.setText("Для настройки отпечатка сначала войди по паролю.");
            return;
        }
        if(!BiometricVault.isSupported(this)) {
            if(notice!=null)notice.setText("В настройках телефона нужен зарегистрированный надёжный отпечаток.");
            return;
        }
        try {
            Cipher cipher=BiometricVault.newEncryptCipher(this);
            final String pass=passwordForBiometricSetup;
            biometricDialogOpen=true;
            BiometricPrompt.AuthenticationCallback cb=new BiometricPrompt.AuthenticationCallback() {
                @Override public void onAuthenticationSucceeded(BiometricPrompt.AuthenticationResult result) {
                    biometricDialogOpen=false;
                    try {
                        BiometricPrompt.CryptoObject crypto=result.getCryptoObject();
                        if(crypto==null||crypto.getCipher()==null)throw new Exception("Нет ключа.");
                        BiometricVault.storeEncrypted(thisActivity(),crypto.getCipher(),pass);
                        passwordForBiometricSetup=null;
                        setTab("system");
                        new AlertDialog.Builder(thisActivity()).setTitle("Готово")
                           .setMessage("Отпечаток включён. При следующем открытии PARMA INVEST появится системная проверка.")
                           .setPositiveButton("ОК",null).show();
                    } catch(Exception ex) {
                        if(notice!=null)notice.setText("Не удалось включить отпечаток. Повтори в разделе «Система».");
                    }
                }
                @Override public void onAuthenticationError(int code,CharSequence message) {
                    biometricDialogOpen=false;
                    if(notice!=null)notice.setText("Настройка отпечатка отменена.");
                }
            };
            prompt("Включить вход по отпечатку",true,cb).authenticate(
                new BiometricPrompt.CryptoObject(cipher),
                new CancellationSignal(),getMainExecutor(),cb);
        } catch(Exception ex) {
            if(notice!=null)notice.setText("Система не разрешила настройку отпечатка.");
        }
    }
    private void disableBiometric() {
        new AlertDialog.Builder(this)
            .setTitle("Отключить отпечаток?")
            .setMessage("Сохранённый зашифрованный пароль и ключ будут удалены с телефона.")
            .setPositiveButton("Отключить",(d,w)->{
                BiometricVault.forget(this);
                passwordForBiometricSetup=null;
                setTab("system");
            }).setNegativeButton("Отмена",null).show();
    }
    private String request(String method,String path,String body) throws Exception {
        URL url=new URL(BASE+path);
        HttpURLConnection c=(HttpURLConnection)url.openConnection();
        c.setConnectTimeout(13000); c.setReadTimeout(13000);
        c.setRequestProperty("Accept","application/json,text/html");
        c.setRequestProperty("User-Agent","ParmaInvestNative/0.9");
        c.setInstanceFollowRedirects(false); c.setRequestMethod(method);
        if("POST".equals(method)) {
            c.setDoOutput(true);
            c.setRequestProperty("Content-Type","application/x-www-form-urlencoded; charset=UTF-8");
            try(OutputStream o=c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
        }
        try {
            int status=c.getResponseCode();
            InputStream input=status>=400?c.getErrorStream():c.getInputStream();
            String data="";
            if(input!=null) {
                try(InputStream in=input;ByteArrayOutputStream buf=new ByteArrayOutputStream()) {
                    byte[] chunk=new byte[4096];int n;
                    while((n=in.read(chunk))>=0) {
                        if(n>0) buf.write(chunk,0,n);
                        if(buf.size()>1024*1024) throw new Exception("Слишком большой ответ сервера.");
                    }
                    data=buf.toString("UTF-8");
                }
            }
            if(status==401) throw new Exception("Требуется повторный вход.");
            if(status==404&&path.equals("mobile.php")) throw new Exception("Нужен файл panel/mobile.php на сервере.");
            if(status>=400) throw new Exception("HTTP "+status);
            return data;
        } finally { c.disconnect(); }
    }
    private void card(String name,String middle,String hint) {
        LinearLayout box=vertical();
        box.setPadding(dp(17),dp(15),dp(17),dp(15));
        box.setBackground(surface(PANEL,12));
        add(box,text(name,16,WHITE,true),9);
        if(middle.length()>0) add(box,text(middle,20,GOLD,true),7);
        add(box,text(hint,12,MUTED,false),0);
        add(content,box,10);
    }
    private void settings(){
        if(BiometricVault.isSupported(this)) {
            if(BiometricVault.isEnabled(this)) {
                card("Защита входа","Отпечаток включён","Проверка защищает сохранённый пароль панели.");
                if(passwordForBiometricSetup!=null) {
                    Button renew=button("Обновить сохранённый пароль",false);
                    renew.setOnClickListener(v->enableBiometric()); add(content,renew,8);
                }
                Button disable=button("Отключить вход по отпечатку",false);
                disable.setOnClickListener(v->disableBiometric()); add(content,disable,10);
            } else if(passwordForBiometricSetup!=null) {
                Button enroll=button("Включить вход по отпечатку",true);
                enroll.setOnClickListener(v->enableBiometric()); add(content,enroll,10);
            }
        } else {
            add(content,text("Для входа по отпечатку нужен Android 11+ и надёжный отпечаток в настройках телефона.",12,MUTED,false),12);
        }
        card("Уведомления о прогнозах",rcPushEnabled()?"Включены":"Выключены",summary.optString("phone",""));
        Button autoPush=button(rcPushEnabled()?
            "Отключить уведомления":"Включить уведомления",!rcPushEnabled());
        autoPush.setOnClickListener(v->{
            boolean enable=!rcPushEnabled();
            if(enable)new AlertDialog.Builder(this)
                .setTitle("Автоматические уведомления")
                .setMessage("Сообщать на этом телефоне, когда прогноз готов?")
                .setPositiveButton("Включить",(d,w)->enableNotices())
                .setNegativeButton("Отмена",null).show();
            else new AlertDialog.Builder(this)
                .setTitle("Отключить уведомления?")
                .setMessage("Телефон будет удалён из списка получателей на сервере.")
                .setPositiveButton("Отключить",(d,w)->rcRegisterPush(false,true))
                .setNegativeButton("Отмена",null).show();
        });
        add(content,autoPush,12);
        if(rcPushEnabled()) {
            Button testReceipt=button("Проверить доставку",false);
            testReceipt.setOnClickListener(v->{
                testReceipt.setEnabled(false);
                new Thread(()->{
                    String message;
                    try {
                        String status=receiptRequest("receipt_test","").optString("status");
                        message="sent".equals(status)?"Тест отправлен. Оставь приложение открытым до получения сообщения.":
                            "cooldown".equals(status)?"Повторная отправка доступна через 10 минут.":"Телефон не зарегистрирован.";
                    } catch(Exception error) { message="Не удалось отправить тест."; }
                    final String result=message;
                    runOnUiThread(()->{
                        testReceipt.setEnabled(true);
                        android.widget.Toast.makeText(this,result,android.widget.Toast.LENGTH_LONG).show();
                    });
                }).start();
            });
            add(content,testReceipt,8);
        }

        Button out=button("Выйти",false);
        out.setOnClickListener(v->{cookies.getCookieStore().removeAll();passwordForBiometricSetup=null;csrf="";summary=null;showLogin(null);});
        add(content,out,18);
        add(content,text("Парма Инвест  ·  0.12.0",12,MUTED,false),6);
    }
    private void enableNotices(){
        if(android.os.Build.VERSION.SDK_INT>=33&&checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},721);
        else rcRegisterPush(true,true);
    }
    @Override public void onRequestPermissionsResult(int code,String[] p,int[] grants){
        super.onRequestPermissionsResult(code,p,grants);
        if(code==721){
            if(grants.length>0&&grants[0]==0)rcRegisterPush(true,true);
            else notice.setText("Разреши уведомления в настройках телефона.");
        }else ParmaNotifications.onPermissionResult(this,code,grants);
    }
    private volatile String csrf="";
    private int generation;
    private ScrollView scroll;
    private String chosen="",kind="stock",until="",detailId="";
    private final String[] keys={"home","new","work","system"};
    private final String[] labels={"Прогнозы","Заказать","В работе","Ещё"};
    private String date(String d){return d.length()==10?d.substring(8)+"."+d.substring(5,7)+"."+d.substring(0,4):d;}
    private String price(double v,boolean bond){
        return String.format(new Locale("ru"),v<1?"%.6f":v<10?"%.4f":v<200?"%.3f":"%.2f",v)+(bond?" % ном.":" ₽");
    }
    private String level(JSONObject v){return new String[]{"низкая","средняя","высокая"}[Math.min(2,Math.max(0,v.optInt("level")))];}
    private JSONObject call(String action,String... args)throws Exception{
        StringBuilder b=new StringBuilder("csrf=").append(URLEncoder.encode(csrf,"UTF-8")).append("&action=").append(action);
        for(int i=0;i<args.length;i+=2)b.append('&').append(args[i]).append('=').append(URLEncoder.encode(args[i+1],"UTF-8"));
        JSONObject r=new JSONObject(request("POST","mobile.php",b.toString()));
        if(r.has("error"))throw new Exception(r.optString("error"));
        return r;
    }
    private interface Done{void receive(JSONObject r);}
    private void query(String action,Done callback,String... args){
        int seq=++generation;
        notice.setText(action.equals("order")?"Передаю задание…":"Загружаю…");
        new Thread(()->{
            try{
                JSONObject r=call(action,args);
                runOnUiThread(()->{
                    if(!dashboardVisible||seq!=generation)return;
                    notice.setText("");callback.receive(r);
                });
            }catch(Exception e){
                runOnUiThread(()->{
                    if(seq!=generation||!dashboardVisible)return;
                    if(e.getMessage()!=null&&e.getMessage().contains("повторный вход"))showLogin("Войди ещё раз");
                    else notice.setText("Не удалось получить ответ. "+e.getMessage());
                });
            }
        }).start();
    }
    private LinearLayout row(){
        LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;
    }
    private void share(LinearLayout l,View v){
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-2,1);lp.setMargins(dp(2),0,dp(2),0);l.addView(v,lp);
    }
    private void dashboard(){
        dashboardVisible=true;frame();
        LinearLayout brand=row();
        brand.addView(text("▂▅▇   ПАРМА ИНВЕСТ",15,GOLD,true),new LinearLayout.LayoutParams(0,-2,1));
        Button reload=button("↻",false);reload.setTextSize(21);reload.setContentDescription("Обновить");
        reload.setMinWidth(dp(46));reload.setMinimumWidth(dp(46));reload.setOnClickListener(v->{
            if(!detailId.isEmpty())detail(detailId);else setTab(activeTab);
        });brand.addView(reload,new LinearLayout.LayoutParams(dp(46),dp(44)));
        add(root,brand,4);notice=text("",13,GOLD,false);add(root,notice,3);
        scroll=new ScrollView(this);content=vertical();scroll.addView(content);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        tabs=row();add(root,tabs,0);
        for(String key:keys){
            int i=tabs.getChildCount();
            TextView t=text(labels[i],13,WHITE,true);t.setGravity(Gravity.CENTER);t.setMinHeight(dp(52));t.setOnClickListener(v->setTab(key));share(tabs,t);
        }
        activeTab="home";highlight();home(summary);
    }
    private void highlight(){
        for(int i=0;i<keys.length;i++){
            boolean active=keys[i].equals(activeTab);
            TextView t=(TextView)tabs.getChildAt(i);
            t.setTextColor(active?GOLD:MUTED);t.setBackground(surface(active?PANEL:BG,12));
        }
    }
    private void clear(){content.removeAllViews();scroll.scrollTo(0,0);}
    private void setTab(String key){
        generation++;activeTab=key;detailId="";highlight();clear();notice.setText("");
        if(key.equals("home"))query("home",r->{summary=r;home(r);});
        if(key.equals("work"))query("work",this::work);
        if(key.equals("new"))picker();
        if(key.equals("system"))settings();
    }
    @Override protected void onNewIntent(android.content.Intent intent){super.onNewIntent(intent);if(dashboardVisible)setTab("home");}
    @Override public void onBackPressed(){
        if(dashboardVisible&&(!detailId.isEmpty()||!activeTab.equals("home")))setTab("home");
        else super.onBackPressed();
    }
    private String state(JSONObject j){
        if(j.optBoolean("late"))return "Расчёт задерживается";
        if(j.optString("state").equals("done"))return "Готово";
        if(j.optString("state").equals("failed"))return "Нет оценки";
        return "Исследование в работе до "+j.optString("by")+" МСК";
    }
    private void home(JSONObject r){
        clear();detailId="";add(content,text("Мои прогнозы",26,WHITE,true),14);
        Button create=button("＋   Новый прогноз",true);create.setOnClickListener(v->setTab("new"));add(content,create,16);
        JSONArray jobs=r.optJSONArray("jobs");boolean waiting=false;
        if(jobs==null||jobs.length()==0)card("Первый прогноз","Выбери бумагу и дату","Здесь появятся три оценки цены и выбор Управляющего.");
        else for(int i=0;i<jobs.length();i++){
            JSONObject j=jobs.optJSONObject(i);JSONObject w=j.optJSONObject("winner");
            if(!j.has("finished"))waiting=true;
            card(j.optString("code")+"   ·   "+date(j.optString("until"))+"    ›",
                w==null?state(j):price(w.optDouble("price"),j.optBoolean("bond")),
                w==null?"Посмотреть задание":"Мой выбор   ·   Уверенность "+level(w));
            content.getChildAt(content.getChildCount()-1).setOnClickListener(v->detail(j.optString("id")));
        }
        if(waiting)later("");
    }
    private void later(String id){
        int stamp=generation;
        root.postDelayed(()->{if(stamp==generation&&dashboardVisible&&!isFinishing()&&!isDestroyed()&&hasWindowFocus()){
            if(id.isEmpty())setTab("home");else detail(id);
        }},60000);
    }
    private void work(JSONObject res){
        add(content,text("В работе",26,WHITE,true),12);
        JSONArray rows=res.optJSONArray("rows");
        if(rows==null||rows.length()==0){card("Здесь пока пусто","","Открой график и передай бумагу Управляющему.");return;}
        for(int group=0;group<3;group++){
            String k=new String[]{"stock","fund","bond"}[group];boolean header=false;
            for(int i=0;i<rows.length();i++){
                JSONArray r=rows.optJSONArray(i);if(!k.equals(r.optString(2)))continue;
                if(!header){add(content,text(new String[]{"Акции","Фонды","Облигации"}[group],16,GOLD,true),10);header=true;}
                JSONArray t=r.optJSONArray(3);
                card(r.optString(0)+" · "+r.optString(1)+"  ›",t.optString(0),"История   "+t.optString(1)+"\nОбучение   "+t.optString(2)+"\nПрименил   "+t.optString(3)+"\nДальше   "+t.optString(4));
                content.getChildAt(content.getChildCount()-1).setOnClickListener(v->{kind=k;chosen=r.optString(0);setTab("new");});
            }
        }
    }
    private java.util.Calendar calendar(String d){
        java.util.Calendar c=java.util.Calendar.getInstance();c.clear();c.set(Integer.parseInt(d.substring(0,4)),Integer.parseInt(d.substring(5,7))-1,Integer.parseInt(d.substring(8)),12,0);return c;
    }
    private void picker(){
        clear();
        if(until.compareTo(summary.optString("today"))<0)until=summary.optString("default");
        add(content,text("Новый прогноз",25,WHITE,true),16);
        LinearLayout chooser=row();
        for(String k:new String[]{"stock","fund","bond"}){
            Button b=button(k.equals("stock")?"Акции":k.equals("fund")?"Фонды":"Облигации",kind.equals(k));b.setTextSize(12);
            b.setOnClickListener(v->{generation++;kind=k;chosen="";picker();});share(chooser,b);
        }add(content,chooser,12);
        Button select=button(chosen.isEmpty()?"Найти по названию или коду":chosen+"   ·   сменить",false);
        select.setOnClickListener(v->search());add(content,select,16);
        add(content,text("До какой даты продлить график?",14,MUTED,false),6);
        Button when=button(date(until)+"   ▾",false);
        when.setOnClickListener(v->{
            java.util.Calendar c=calendar(until);
            android.app.DatePickerDialog d=new android.app.DatePickerDialog(this,(view,y,m,day)->{
                generation++;until=String.format(Locale.US,"%04d-%02d-%02d",y,m+1,day);picker();
            },c.get(1),c.get(2),c.get(5));
            java.util.Calendar from=calendar(summary.optString("today"));from.set(11,0);
            d.getDatePicker().setMinDate(from.getTimeInMillis());d.getDatePicker().setMaxDate(calendar(summary.optString("max")).getTimeInMillis());d.show();
        });add(content,when,12);
        if(chosen.isEmpty()){add(content,text("Выбери вид бумаги, затем найди её по названию или коду.",14,MUTED,false),12);return;}
        Button order=button("Заказать прогноз",true);
        order.setOnClickListener(v->query("order",this::ordered,"code",chosen,"until",until));add(content,order,16);
        query("preview",r->{plot(r);assignment(r);},"code",chosen,"until",until);
    }
    private void search(){
        LinearLayout box=vertical();box.setPadding(dp(18),dp(6),dp(18),0);
        EditText q=new EditText(this);q.setSingleLine(true);q.setHint("Название или код");q.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
        add(box,q,8);Button find=button("Найти",true);add(box,find,6);
        ScrollView viewport=new ScrollView(this);LinearLayout list=vertical();viewport.addView(list);
        box.addView(viewport,new LinearLayout.LayoutParams(-1,dp(260)));
        AlertDialog dlg=new AlertDialog.Builder(this).setTitle("Выбрать бумагу").setView(box).setNegativeButton("Закрыть",null).create();
        find.setOnClickListener(v->query("search",r->{
            if(!dlg.isShowing())return;list.removeAllViews();JSONArray hits=r.optJSONArray("rows");
            if(hits==null||hits.length()==0){add(list,text("Ничего не найдено. Проверь вид бумаги и название.",14,MUTED,false),8);return;}
            for(int i=0;i<hits.length();i++){
                JSONArray hit=hits.optJSONArray(i);Button b=button(hit.optString(0)+" · "+hit.optString(1),false);
                b.setOnClickListener(x->{dlg.dismiss();chosen=hit.optString(0);picker();});add(list,b,4);
            }
        },"kind",kind,"q",q.getText().toString().trim()));
        q.setOnEditorActionListener((v,a,e)->{find.performClick();return true;});
        dlg.show();find.performClick();
    }
    private void detail(String id){query("result",this::ordered,"id",id);}
    private void ordered(JSONObject r){
        JSONObject j=r.optJSONObject("job");
        if(j==null){notice.setText(r.optString("note","Не удалось подтвердить заказ"));return;}
        detailId=j.optString("id");activeTab="home";highlight();clear();
        Button back=button("‹   Все прогнозы",false);back.setOnClickListener(v->setTab("home"));add(content,back,12);
        add(content,text(r.optString("code")+"  ·  "+date(r.optString("until")),23,WHITE,true),6);
        if(!j.has("finished")){add(content,text("Заказ принят. Можно закрыть приложение.",14,GOLD,false),10);later(detailId);}
        else if("failed".equals(j.optString("state")))add(content,text("Не удалось получить оценку",15,GOLD,true),8);
        plot(r);
        JSONArray choices=r.optJSONArray("variants");
        if(choices!=null){
            for(int i=0;i<choices.length();i++){
                JSONObject v=choices.optJSONObject(i);
                card((i==0?"★  Мой выбор   ·   ":"")+v.optString("name"),price(v.optDouble("price"),r.optBoolean("bond")),"Уверенность   ·   "+level(v));
            }
            add(content,text(r.optString("why")+" Проверок на такой срок · "+r.optInt("checks")+". Цена может отличаться от прогноза.",13,MUTED,false),12);
        }
        assignment(r);
    }
    private void assignment(JSONObject r){
        boolean on=r.optBoolean("active");String code=r.optString("code");
        Button b=button(on?"Приостановить исследование":"Передать Управляющему",false);
        b.setOnClickListener(v->query("assign",a->{r.remove("active");try{r.put("active",a.optBoolean("active"));}catch(Exception ignored){}
            if(r.has("job"))ordered(r);else picker();},"code",code,"on",on?"0":"1"));add(content,b,12);
    }
    private void plot(JSONObject r){
        JSONArray past=r.optJSONArray("past");if(past==null||past.length()==0)return;
        JSONArray last=past.optJSONArray(past.length()-1);
        add(content,text(price(last.optDouble(1),r.optBoolean("bond"))+"   ·   "+date(last.optString(0)),16,WHITE,true),6);
        content.addView(new PriceChart(this,r),new LinearLayout.LayoutParams(-1,dp(234)));
        if(r.has("note"))add(content,text(r.optString("note"),14,GOLD,false),10);
    }
}
