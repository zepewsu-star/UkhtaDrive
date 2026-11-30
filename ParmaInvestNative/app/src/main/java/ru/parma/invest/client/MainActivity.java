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

/** Native read-only client for the existing password-protected PARMA INVEST API. */
public class MainActivity extends Activity {
    private static final String BASE = "https://invest.snt-parma.ru/panel/";
    private static final int BG = Color.rgb(18,25,34);
    private static final int PANEL = Color.rgb(29,39,50);
    private static final int GOLD = Color.rgb(215,177,111);
    private static final int WHITE = Color.rgb(239,243,247);
    private static final int MUTED = Color.rgb(168,182,194);
    private static final int GREEN = Color.rgb(139,204,164);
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
        JSONObject boot=new JSONObject(request("GET","fcm_device_rc.php",null));
        String csrf=boot.getString("csrf");
        String body="csrf="+URLEncoder.encode(csrf,"UTF-8")+"&action="+action+"&device_id="+rcPushDeviceId();
        if(!nonce.isEmpty()) body+="&challenge="+URLEncoder.encode(nonce,"UTF-8");
        return new JSONObject(request("POST","fcm_device_rc.php",body));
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
                JSONObject bootstrap=new JSONObject(request("GET","fcm_device_rc.php",null));
                if(!bootstrap.optBoolean("ok"))throw new Exception("Не авторизован на сервере.");
                String csrf=bootstrap.optString("csrf","");
                if(csrf.length()<20)throw new Exception("Нет CSRF-токена.");
                String data="csrf="+URLEncoder.encode(csrf,"UTF-8")
                    +"&action="+(enable?"register":"unregister")
                    +"&device_id="+URLEncoder.encode(rcPushDeviceId(),"UTF-8");
                if(enable)data+="&device_token="+URLEncoder.encode(token,"UTF-8");
                JSONObject receipt=new JSONObject(request("POST","fcm_device_rc.php",data));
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
                        (enable?"Телефон зарегистрирован на Hostia. Автоматические технические PUSH включены.":
                            "Телефон отключён от автоматических PUSH.") :
                        "Не удалось связать телефон с сервером. "+failure)
                    .setPositiveButton("ОК",null).show();
            });
        }).start();
    }


    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        CookieHandler.setDefault(cookies);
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
            dashboardVisible=false;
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
                    | android.view.WindowInsets.Type.displayCutout());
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
        loading=false; dashboardVisible=false; frame();
        LinearLayout header=vertical();
        header.setPadding(dp(7),dp(64),dp(7),dp(18));
        add(header,text("PI  /  PRIVATE FINANCIAL DESK",12,GOLD,true),22);
        add(header,text("PARMA INVEST",29,WHITE,true),8);
        add(header,text("Инвестиционный помощник",16,MUTED,false),8);
        root.addView(header,margins(35));
        add(root,text("Вход в аналитическую систему",18,WHITE,true),10);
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
        notice=text(error==null?"Только HTTPS · реальные торговые сигналы отключены":error,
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
                JSONObject first=new JSONObject(request("GET","api.php?action=summary",null));
                if(first.has("error")) throw new Exception(first.optString("error"));
                if(!first.has("stats")) throw new Exception("Панель не подтвердила вход.");
                JSONObject ana=new JSONObject(request("GET","api.php?action=analyst",null));
                JSONObject sys=new JSONObject(request("GET","api.php?action=system",null));
                JSONObject mkt=new JSONObject(request("GET","api.php?action=market",null));
                if(ana.has("error") || sys.has("error") || mkt.has("error"))
                    throw new Exception("Доступ к аналитике не подтверждён.");
                runOnUiThread(()->{
                    summary=first;analyst=ana;system=sys;market=mkt;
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
            if(status>=400) throw new Exception("HTTP "+status);
            return data;
        } finally { c.disconnect(); }
    }
    private void dashboard() {
        dashboardVisible=true;
        frame();
        LinearLayout top=new LinearLayout(this);top.setGravity(Gravity.CENTER_VERTICAL);
        TextView logo=text("PARMA  INVEST",22,WHITE,true);
        top.addView(logo,new LinearLayout.LayoutParams(0,-2,1));
        Button sync=button("↻",false);sync.setMinWidth(dp(52));
        sync.setOnClickListener(v->refresh());
        top.addView(sync,new LinearLayout.LayoutParams(dp(64),dp(48)));
        add(root,top,8);
        add(root,text("ИССЛЕДОВАТЕЛЬСКАЯ СИСТЕМА · МОСКВА",11,GOLD,true),12);
        notice=text("Данные сервера · не рекомендация к сделке",12,MUTED,false);
        add(root,notice,10);
        ScrollView sc=new ScrollView(this);sc.setFillViewport(true);
        content=vertical();content.setPadding(0,dp(6),0,dp(18));
        sc.addView(content);
        root.addView(sc,new LinearLayout.LayoutParams(-1,0,1));
        tabs=new LinearLayout(this); tabs.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(tabs,new LinearLayout.LayoutParams(-1,dp(60)));
        setTab(activeTab);
    }
    private void setTab(String key) {
        activeTab=key;tabs.removeAllViews();
        String[] labels={"Обзор","Сигналы","Аналитика","Капитал","Система"};
        String[] keys={"home","radar","analyst","capital","system"};
        for(int i=0;i<keys.length;i++) {
            final String next=keys[i];
            Button b=button(labels[i],key.equals(next));
            b.setTextSize(11);b.setOnClickListener(v->setTab(next));
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,dp(50),1);
            if(i>0) lp.leftMargin=dp(6);
            tabs.addView(b,lp);
        }
        content.removeAllViews();
        radarLoadingId=-1;
        if("home".equals(key)) showHome();
        else if("radar".equals(key)) showRadar();
        else if("analyst".equals(key)) showAnalyst();
        else if("capital".equals(key)) showCapital();
        else showSystem();
    }
    private void title(String a,String b) {
        add(content,text(a,24,WHITE,true),5);
        add(content,text(b,13,MUTED,false),18);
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
    private String str(JSONObject o,String k) {
        if(o==null||o.isNull(k)) return "—";
        String value=o.optString(k,"—");return value.length()==0?"—":value;
    }
    private String money(String value) { return "—".equals(value)?value:value+" ₽"; }

    // RC60: authenticated journal; no local portfolio persistence or automated trading.
    private int capitalGeneration=0;
    private static final String[] CAPITAL_TYPES={"deposit","withdrawal","buy","sell","coupon","dividend","interest","principal","redemption","fee","tax"};
    private static final String[] CAPITAL_LABELS={"Пополнение","Вывод","Покупка","Продажа","Купон","Дивиденд","Проценты","Частичное погашение","Погашение","Комиссия","Налог"};
    private String capitalRub(JSONObject j,String key) {
        if(j==null || j.isNull(key))return "—";
        return java.math.BigDecimal.valueOf(j.optLong(key),2).toPlainString().replace('.',',')+" ₽";
    }
    private long capitalKop(EditText field) {
        String s=field.getText().toString().trim().replace(',','.');
        if(!s.matches("[0-9]{1,12}(\\.[0-9]{1,2})?"))throw new IllegalArgumentException("Введите сумму в рублях, не более двух знаков после запятой.");
        return new java.math.BigDecimal(s).movePointRight(2).longValueExact();
    }
    private EditText capitalField(LinearLayout box,String label,String initial,int input) {
        add(box,text(label,13,MUTED,false),3);
        EditText e=new EditText(this);e.setTextColor(WHITE);e.setSingleLine(true);e.setInputType(input);e.setText(initial);
        add(box,e,9);return e;
    }
    private void showCapital() {
        title("Капитал","Единый журнал на Hostia. Только фактические операции; рыночная оценка не подтверждена.");
        add(content,text("Загрузка авторизованного журнала…",14,MUTED,false),10);
        final int generation=++capitalGeneration;
        new Thread(()->{
            JSONObject response=null;
            try {response=new JSONObject(request("GET","capital_sync_rc60.php",null));}catch(Exception ignored){}
            final JSONObject r=response;
            runOnUiThread(()->{
                if(!dashboardVisible||!"capital".equals(activeTab)||generation!=capitalGeneration||isFinishing())return;
                content.removeAllViews();
                title("Капитал","Журнал операций. Это учёт, не торговая рекомендация.");
                if(r==null||!r.optBoolean("ok")||r.optString("csrf").length()<20){
                    card("Журнал недоступен","","Проверь установку RC60 и авторизацию. Данные не изменены.");
                    Button refresh=button("Повторить",true);refresh.setOnClickListener(v->setTab("capital"));add(content,refresh,10);return;
                }
                JSONObject a=r.optJSONObject("analysis");
                if(a==null){card("Нет подтверждённых данных","","");return;}
                card("Остаток по журналу",capitalRub(a,"cash_kop"),"Свободно сверх резерва: "+capitalRub(a,"free_cash_kop")+" · Резерв: "+capitalRub(a,"reserve_kop"));
                JSONObject income=a.optJSONObject("net_income_kop");
                card("Полученные доходы",capitalRub(income,"coupon"),"Купоны · Дивиденды: "+capitalRub(income,"dividend"));
                JSONObject positions=a.optJSONObject("positions");
                if(positions!=null)for(java.util.Iterator<String> it=positions.keys();it.hasNext();){String symbol=it.next();JSONObject x=positions.optJSONObject(symbol);if(x!=null)card(symbol,x.optInt("quantity")+" шт.","Текущая стоимость не подтверждена");}
                add(content,text("Введите полную историю от нулевого остатка в хронологическом порядке. Пока журнал неполный, остаток не равен реальному портфелю. Сведения хранятся на сервере, не в приложении.",13,MUTED,false),10);
                Button addEvent=button("Записать операцию",true);addEvent.setOnClickListener(v->capitalEventDialog(r));add(content,addEvent,8);
                Button reserve=button("Изменить резерв",false);reserve.setOnClickListener(v->capitalReserveDialog(r));add(content,reserve,8);
                JSONArray events=r.optJSONArray("recent_events");
                if(events!=null)for(int i=events.length()-1;i>=0;i--){JSONObject e=events.optJSONObject(i);if(e==null)continue;String kind=e.optString("type");for(int k=0;k<CAPITAL_TYPES.length;k++)if(CAPITAL_TYPES[k].equals(kind)){kind=CAPITAL_LABELS[k];break;}card(kind+" · "+e.optString("symbol",""),capitalRub(e,"amount_kop"),e.optString("date"));}
                JSONObject last=r.optJSONObject("last_event");
                if(last!=null){Button undo=button("Отменить последнюю ошибочную запись",false);undo.setOnClickListener(v->new AlertDialog.Builder(this).setTitle("Отмена записи").setMessage("Удалить только последнюю запись журнала? Реальная сделка у брокера не отменяется.").setNegativeButton("Нет",null).setPositiveButton("Удалить",(dialog,w)->{try{JSONObject p=new JSONObject();p.put("action","undo_last");p.put("revision",r.getLong("revision"));p.put("event_id",last.getString("event_id"));capitalSubmit(r,p);}catch(Exception ex){capitalError("Некорректная запись.");}}).show());add(content,undo,8);}
            });
        }).start();
    }
    private void capitalError(String message) {
        if(dashboardVisible&&!isFinishing())new AlertDialog.Builder(this).setTitle("Капитал").setMessage(message).setPositiveButton("ОК",null).show();
    }
    private void capitalSubmit(JSONObject current,JSONObject payload) {
        if(!dashboardVisible||!"capital".equals(activeTab))return;
        content.removeAllViews();title("Капитал","Запись на сервере…");
        final int generation=++capitalGeneration;
        new Thread(()->{
            String msg;
            try{
                String body="csrf="+URLEncoder.encode(current.getString("csrf"),"UTF-8")+"&payload="+URLEncoder.encode(payload.toString(),"UTF-8");
                JSONObject result=new JSONObject(request("POST","capital_sync_rc60.php",body));
                if(result.optBoolean("ok"))msg="Запись подтверждена сервером.";
                else {String error=result.optString("error","unknown");msg="Запись отклонена: "+error+". Проверь данные; журнал будет перечитан.";}
            }catch(Exception e){msg="Результат не подтверждён. Не повторяй запись вслепую: сначала проверь обновлённый журнал.";}
            final String resultMessage=msg;
            runOnUiThread(()->{if(!dashboardVisible||!"capital".equals(activeTab)||generation!=capitalGeneration||isFinishing())return;setTab("capital");capitalError(resultMessage);});
        }).start();
    }
    private void capitalEventDialog(JSONObject current) {
        LinearLayout form=vertical();form.setPadding(dp(18),dp(10),dp(18),dp(12));
        android.widget.Spinner type=new android.widget.Spinner(this);
        android.widget.ArrayAdapter<String> adapter=new android.widget.ArrayAdapter<>(this,android.R.layout.simple_spinner_item,CAPITAL_LABELS);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);type.setAdapter(adapter);add(form,type,12);
        EditText date=capitalField(form,"Дата (ГГГГ-ММ-ДД)",current.optString("as_of"),InputType.TYPE_CLASS_DATETIME|InputType.TYPE_DATETIME_VARIATION_DATE);
        EditText symbol=capitalField(form,"Тикер / ISIN (для ценных бумаг)","",InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS);
        EditText quantity=capitalField(form,"Количество бумаг (для покупки, продажи, погашения)","",InputType.TYPE_CLASS_NUMBER);
        EditText amount=capitalField(form,"Сумма всей операции, ₽","",InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText fee=capitalField(form,"Комиссия, ₽","0",InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);
        EditText tax=capitalField(form,"Удержанный налог, ₽","0",InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);
        add(form,text("Для уже чистой выплаты не указывай удержания повторно.",13,MUTED,false),6);
        form.setBackgroundColor(PANEL);ScrollView sc=new ScrollView(this);sc.addView(form);
        AlertDialog d=new AlertDialog.Builder(this).setTitle("Фактическая операция").setView(sc).setNegativeButton("Отмена",null).setPositiveButton("Записать",null).create();
        d.setOnShowListener(v->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(w->{
            try{
                int index=type.getSelectedItemPosition();String kind=CAPITAL_TYPES[index];
                JSONObject e=new JSONObject();e.put("event_id","E"+java.util.UUID.randomUUID().toString().replace("-",""));e.put("type",kind);e.put("date",date.getText().toString().trim());
                e.put("amount_kop",capitalKop(amount));e.put("fee_kop",capitalKop(fee));e.put("tax_kop",capitalKop(tax));
                if(java.util.Arrays.asList("buy","sell","coupon","dividend","principal","redemption").contains(kind))e.put("symbol",symbol.getText().toString().trim().toUpperCase(Locale.ROOT));
                if(java.util.Arrays.asList("buy","sell","redemption").contains(kind))e.put("quantity",Integer.parseInt(quantity.getText().toString().trim()));
                JSONObject p=new JSONObject();p.put("action","append");p.put("revision",current.getLong("revision"));p.put("event",e);d.dismiss();capitalSubmit(current,p);
            }catch(Exception ex){capitalError("Проверь дату, количество и денежные поля.");}
        }));d.show();
    }
    private void capitalReserveDialog(JSONObject current) {
        LinearLayout form=vertical();form.setPadding(dp(18),dp(10),dp(18),dp(12));form.setBackgroundColor(PANEL);
        EditText value=capitalField(form,"Резерв, ₽","",InputType.TYPE_CLASS_NUMBER|InputType.TYPE_NUMBER_FLAG_DECIMAL);
        AlertDialog d=new AlertDialog.Builder(this).setTitle("Резерв свободных денег").setView(form).setNegativeButton("Отмена",null).setPositiveButton("Сохранить",null).create();
        d.setOnShowListener(v->d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(w->{try{JSONObject p=new JSONObject();p.put("action","reserve");p.put("revision",current.getLong("revision"));p.put("reserve_kop",capitalKop(value));d.dismiss();capitalSubmit(current,p);}catch(Exception ex){capitalError("Проверь сумму резерва.");}}));d.show();
    }

    private void showHome() {
        title("Рынок под наблюдением","Последние сохранённые котировки. Без торговых советов.");
        JSONObject stats=summary==null?null:summary.optJSONObject("stats");
        if(stats!=null) card("Объём наблюдений",str(stats,"daily")+" свечей",
                str(stats,"stages")+" стадий памяти · "+str(stats,"instruments")+" инструментов");
        JSONArray watch=summary==null?null:summary.optJSONArray("watch");
        if(watch!=null) for(int i=0;i<watch.length();i++) {
            JSONObject w=watch.optJSONObject(i);if(w==null)continue;
            card(str(w,"secid")+" · "+str(w,"shortname"),money(str(w,"last_price")),
                "За 30 дней: "+str(w,"return_30d_pct")+"% · Под наблюдением");
        }
        add(content,text("Никаких команд «Бери сейчас», пока стратегия не доказала качество на независимых данных.",13,GREEN,false),12);
    }
    // Research-only radar: does not create trades or alter server data.
    private static String fmt(double val) {
        if (!Double.isFinite(val)) return "—";
        return String.format(Locale.forLanguageTag("ru-RU"),
            Math.abs(val)<10.0?"%.4f":"%.2f",val);
    }
    private static String percent(double val) {
        if(!Double.isFinite(val)) return "—";
        return String.format(Locale.forLanguageTag("ru-RU"),"%.1f%%",val);
    }
    private static double numeric(JSONObject obj,String key) {
        if(obj==null || obj.isNull(key))return Double.NaN;
        try {
            double value=Double.parseDouble(obj.optString(key,""));
            return Double.isFinite(value)?value:Double.NaN;
        } catch(Exception e) {return Double.NaN;}
    }
    private static boolean fresh(String ymd) {
        try {
            LocalDate marketDate=LocalDate.parse(ymd.substring(0,10));
            LocalDate now=LocalDate.now(ZoneId.of("Europe/Moscow"));
            long age=ChronoUnit.DAYS.between(marketDate,now);
            return age>=0 && age<=10;
        } catch(Exception e) {return false;}
    }
    private void showRadar() {
        title("Радар · исследования",
            "Наблюдения рынка, не команды на покупку или продажу.");
        JSONObject results=system==null?null:system.optJSONObject("universe_research");
        if(results!=null) {
            String wins=str(results,"total_wins");
            String signals=str(results,"total_signals");
            card("Историческая проверка","Прибыльных "+wins+" из "+signals,
                "Стратегия не допущена к реальным сделкам. Размер и качество выборки ограничены.");
        }
        JSONArray all=market==null?null:market.optJSONArray("rows");
        if(all==null) {
            card("Нет данных рынка","", "Проверь соединение и обнови экран.");
            return;
        }
        int quality=0;
        for(int i=0;i<all.length();i++) {
            JSONObject r=all.optJSONObject(i);
            if(r!=null && "ok".equalsIgnoreCase(str(r,"quality"))) quality++;
        }
        card("Исследовательский обзор",all.length()+" инструментов",
            "Данные из существующего API рынка (не весь каталог). Качество OK: "+quality+
            ". Балл модели не равен вероятности прибыли.");
        add(content,text("КАНДИДАТЫ ПОД НАБЛЮДЕНИЕМ",12,GOLD,true),12);
        int shown=0;
        for(int i=0;i<all.length() && shown<14;i++) {
            JSONObject row=all.optJSONObject(i);
            if(row==null || !"ok".equalsIgnoreCase(str(row,"quality"))
               || !Double.isFinite(numeric(row,"last_price"))) continue;
            addRadarCard(row);
            shown++;
        }
        if(shown==0) {
            card("Подтверждённых кандидатов сейчас нет","",
                "Остальные инструменты не соответствуют требованиям качества данных.");
        }
        add(content,text("Нажми «Уровни» у инструмента. Приложение прочитает "+
            "90 последних дневных свечей и рассчитает предварительную зону наблюдения. "+
            "Алгоритм не оценивает целевую доходность на 6–12 месяцев.",12,MUTED,false),10);
    }
    private void addRadarCard(JSONObject row) {
        LinearLayout box=vertical();
        box.setPadding(dp(15),dp(14),dp(15),dp(14));
        box.setBackground(surface(PANEL,12));
        String symbol=str(row,"secid"), name=str(row,"shortname");
        add(box,text(symbol+" · "+name,16,WHITE,true),6);
        double p=numeric(row,"last_price");
        add(box,text(fmt(p)+" ₽",21,GOLD,true),5);
        add(box,text("30 дней: "+str(row,"return_30d_pct")+"% · RSI: "+
            str(row,"rsi14")+" · Балл: "+str(row,"score")+
            " (не вероятность прибыли)",12,MUTED,false),5);
        String date=str(row,"last_trade_date");
        boolean dateOk=fresh(date);
        add(box,text("Сессия: "+date+(dateOk?"":" · проверить свежесть данных"),
            12,dateOk?GREEN:GOLD,false),11);
        Button details=button("Исследовать уровни",false);
        details.setOnClickListener(v->openRadarDetail(row));
        add(box,details,0);
        add(content,box,10);
    }
    private void openRadarDetail(JSONObject instrument) {
        final int id=instrument.optInt("id",-1);
        if(id<=0) {notice.setText("Нет идентификатора инструмента.");return;}
        radarLoadingId=id;
        content.removeAllViews();
        title(str(instrument,"secid")+" · исследование",
            "Зона наблюдения из реальных закрытий, не торговая рекомендация.");
        Button back=button("← Все инструменты",false);
        back.setOnClickListener(v->showRadarAndReset());
        add(content,back,12);
        card("Получаем историю","", "Читаем до 90 последних дневных свечей с сервера…");
        new Thread(()->{
            try {
                JSONObject series=new JSONObject(request("GET","api.php?action=series&id="+id,null));
                if(series.has("error"))throw new Exception(series.optString("error"));
                JSONArray rows=series.optJSONArray("candles");
                if(rows==null)throw new Exception("Сервер не вернул историю.");
                double[] closes=new double[rows.length()];
                for(int i=0;i<rows.length();i++) {
                    JSONObject candle=rows.optJSONObject(i);
                    closes[i]=numeric(candle,"close_price");
                    if(!Double.isFinite(closes[i])||closes[i]<=0.0)
                        throw new Exception("Некорректные цены в истории.");
                }
                RadarStudy.Result study=RadarStudy.analyze(closes);
                String lastDate=rows.length()==0?"":rows.optJSONObject(rows.length()-1).optString("trade_date","");
                runOnUiThread(()->{
                    if(!"radar".equals(activeTab) || radarLoadingId!=id) return;
                    showRadarResult(instrument,study,lastDate);
                });
            } catch(Exception e) {
                runOnUiThread(()->{
                    if(!"radar".equals(activeTab) || radarLoadingId!=id) return;
                    content.removeAllViews();
                    title("Нет результата",str(instrument,"secid")+" · "+e.getMessage());
                    Button b=button("← Вернуться к радару",false);
                    b.setOnClickListener(v->showRadarAndReset());add(content,b,12);
                });
            }
        }).start();
    }
    private void showRadarAndReset() {
        radarLoadingId=-1;
        content.removeAllViews();
        showRadar();
    }
    private void showRadarResult(JSONObject instrument,RadarStudy.Result a,String latestDate) {
        content.removeAllViews();
        title(str(instrument,"secid")+" · "+str(instrument,"shortname"),
            "Исследование цены · только исторические дневные закрытия.");
        Button back=button("← Вернуться к радару",false);
        back.setOnClickListener(v->showRadarAndReset());add(content,back,12);
        if(a==null) {
            card("Недостаточно истории","", "Требуется минимум 60 дневных сессий.");
            return;
        }
        card("Последняя цена закрытия",fmt(a.last)+" ₽",
            "Последняя свеча: "+latestDate+
            (fresh(latestDate)?"":" · ДАННЫЕ УСТАРЕЛИ; уровни неактуальны"));
        if(!fresh(latestDate)||!"ok".equalsIgnoreCase(str(instrument,"quality"))) {
            card("Исследование приостановлено","",
                "Недостаточное качество либо свежесть данных. Торгового сигнала нет.");
            return;
        }
        boolean near=a.last>=a.min20 && a.last<=a.min20*1.03 && a.mean20>=a.mean60;
        card("Условие наблюдения",near?"Цена в зоне наблюдения":"Вне зоны наблюдения",
            "Зона: "+fmt(a.min20)+"–"+fmt(a.min20*1.03)+
            " ₽ (минимум закрытий 20 сессий +3%). "+
            "Нужна отдельная проверка тренда, ликвидности и риска.");
        card("Ценовые ориентиры",
            "Поддержка: "+fmt(a.min20)+" ₽",
            "Верхняя граница последних 20 закрытий: "+fmt(a.max20)+
            " ₽. Это не гарантированные точки покупки и продажи.");
        card("Исторический риск",percent(a.maxDrawdown60),
            "Максимальная просадка по закрытиям за последние 60 сессий. "+
            "Будущая просадка может быть выше.");
        card("Горизонт 6–12 месяцев","Прогноз не подтверждён",
            "Целевая доходность, цена продажи и вероятность успеха "+
            "не рассчитываются без независимых испытаний стратегии.");
        add(content,text("ВНИМАНИЕ: сценарий демонстрационный, без учёта комиссий, "+
            "спреда, ликвидности и налогов. Ни покупку, ни продажу не инициирует.",
            12,GOLD,false),10);
    }
    private void showAnalyst() {
        title("Перспективные кандидаты","Исследовательский список, а не сигналы на покупку.");
        JSONArray rows=analyst==null?null:analyst.optJSONArray("candidates");
        if(rows==null||rows.length()==0) card("Кандидатов пока нет","","Сервер не подтвердил условия отбора.");
        else {
            int n=Math.min(rows.length(),12);
            for(int i=0;i<n;i++) {
                JSONObject r=rows.optJSONObject(i);if(r==null)continue;
                card(str(r,"secid")+" · "+str(r,"shortname"),money(str(r,"last_price")),
                    "30 дней: "+str(r,"return_30d_pct")+"% · Исследование");
            }
        }
        add(content,text("Исторические тесты v0.8 ещё не подтвердили преимущество для реальных сделок.",13,GOLD,false),10);
    }
    private void showSystem() {
        title("Состояние системы","История, проверка памяти и процессы Cron.");
        JSONObject st=system==null?null:system.optJSONObject("storage");
        if(st!=null)card("Сохранено свечей",str(st,"daily"),"База инвестиционного анализа");
        JSONObject audit=system==null?null:system.optJSONObject("memory_audit");
        if(audit!=null)card("Контроль целостности",str(audit,"overall"),"Проверка сохранённых стадий");
        JSONObject hist=system==null?null:system.optJSONObject("universe_history");
        if(hist!=null) {
            JSONObject symbols=hist.optJSONObject("symbols");
            if(symbols!=null) {
                int completed=0,total=0;
                java.util.Iterator<String> names=symbols.keys();
                while(names.hasNext()) {
                    JSONObject x=symbols.optJSONObject(names.next());
                    total++;if(x!=null&&x.optBoolean("finished"))completed++;
                }
                card("История за 3 года",completed+" из "+total,
                    "Загрузка продолжается автоматически, без участия Android");
            }
        }
        JSONObject research=system==null?null:system.optJSONObject("universe_research");
        if(research!=null) card("Историческая проверка",str(research,"total_signals")+" условных сигналов",
            "Прибыльных: "+str(research,"total_wins")+" · Статус: "+str(research,"gate"));
        JSONArray jobs=system==null?null:system.optJSONArray("jobs");
        if(jobs!=null&&jobs.length()>0) {
            add(content,text("ПОСЛЕДНИЕ ПРОЦЕССЫ",12,GOLD,true),10);
            for(int i=0;i<Math.min(5,jobs.length());i++) {
                JSONObject j=jobs.optJSONObject(i);if(j==null)continue;
                card(str(j,"job_name"),str(j,"status"),str(j,"started_at"));
            }
        }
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
        add(content,text("Приложение не управляет Cron, не загружает котировки и не совершает сделки.",12,MUTED,false),10);
        card("Технические PUSH с Hostia",
            rcPushEnabled()?"Включены":"Выключены",
            "Только состояние Управляющего и ошибки Cron. Не торговые сигналы.");
        Button autoPush=button(rcPushEnabled()?
            "Отключить автоматические PUSH":"Включить автоматические PUSH",!rcPushEnabled());
        autoPush.setOnClickListener(v->{
            boolean enable=!rcPushEnabled();
            if(enable)new AlertDialog.Builder(this)
                .setTitle("Автоматические уведомления")
                .setMessage("Разрешить Hostia отправлять на этот телефон только технические уведомления? Торговые рекомендации не отправляются.")
                .setPositiveButton("Включить",(d,w)->rcRegisterPush(true,true))
                .setNegativeButton("Отмена",null).show();
            else new AlertDialog.Builder(this)
                .setTitle("Отключить технические PUSH?")
                .setMessage("Телефон будет удалён из списка получателей на сервере.")
                .setPositiveButton("Отключить",(d,w)->rcRegisterPush(false,true))
                .setNegativeButton("Отмена",null).show();
        });
        add(content,autoPush,12);
        if(rcPushEnabled()) {
            Button testReceipt=button("Проверить доставку PUSH",false);
            testReceipt.setOnClickListener(v->{
                testReceipt.setEnabled(false);
                new Thread(()->{
                    String message;
                    try {
                        String status=receiptRequest("receipt_test","").optString("status");
                        message="sent".equals(status)?"Тест отправлен. Оставь приложение открытым до получения PUSH.":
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
        Button localNotification = button("Проверить уведомление Android", false);
        localNotification.setOnClickListener(v -> ParmaNotifications.requestLocalTest(this));
        add(content, localNotification, 8);
        String fcmState = !ParmaPushApplication.isConfigured(this) ? "FCM не настроен" :
            (ParmaMessagingService.hasToken(this) ? "FCM-токен получен" : "Ожидаем FCM-токен");
        add(content, text(fcmState + " · Тест не является инвестиционным сигналом.", 12, MUTED, false), 10);
        if (ParmaPushApplication.isConfigured(this)) {
            Button copyFcm=button("Получить и скопировать токен FCM", false);
            copyFcm.setOnClickListener(v -> {
                copyFcm.setEnabled(false);
                copyFcm.setText("Запрашиваю токен у Google…");
                try {
                    com.google.firebase.messaging.FirebaseMessaging.getInstance().getToken()
                        .addOnCompleteListener(task -> {
                            copyFcm.setEnabled(true);
                            copyFcm.setText("Получить и скопировать токен FCM");
                            if (!task.isSuccessful() || task.getResult() == null
                                 || task.getResult().trim().isEmpty()) {
                                new AlertDialog.Builder(this).setTitle("FCM недоступен")
                                    .setMessage("Google не вернул токен. Проверь интернет и Google Play Services.")
                                    .setPositiveButton("ОК", null).show();
                                return;
                            }
                            String token = task.getResult();
                            ParmaMessagingService.saveToken(this, token);
                            android.content.ClipboardManager clipboard =
                                (android.content.ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                            if (clipboard != null) {
                                android.content.ClipData clip=android.content.ClipData.newPlainText("FCM token", token);
                                if (android.os.Build.VERSION.SDK_INT >= 33) {
                                    android.os.PersistableBundle extras=new android.os.PersistableBundle();
                                    extras.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true);
                                    clip.getDescription().setExtras(extras);
                                }
                                clipboard.setPrimaryClip(clip);
                            }
                            new AlertDialog.Builder(this)
                                .setTitle("FCM-токен получен")
                                .setMessage("Токен скопирован. Его нужно вставить в поле Test on device в Firebase Console. Не публикуй токен открыто.")
                                .setPositiveButton("ОК", null).show();
                        });
                } catch (Exception ex) {
                    copyFcm.setEnabled(true);
                    copyFcm.setText("Получить и скопировать токен FCM");
                    new AlertDialog.Builder(this).setTitle("Ошибка FCM")
                        .setMessage("Сервис FCM пока недоступен: " + ex.getClass().getSimpleName())
                        .setPositiveButton("ОК", null).show();
                }
            });
            add(content,copyFcm,8);
            add(content,text("Токен нужен только для тестового сообщения в Firebase Console. Передавать его в чат не требуется.",12,MUTED,false),10);
        }
    }
    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        ParmaNotifications.onPermissionResult(this, requestCode, grantResults);
    }

    private void refresh() {
        if(loading)return;
        loading=true;notice.setText("Обновляем данные сервера…");
        new Thread(()->{
            try {
                JSONObject s=new JSONObject(request("GET","api.php?action=summary",null));
                JSONObject a=new JSONObject(request("GET","api.php?action=analyst",null));
                JSONObject y=new JSONObject(request("GET","api.php?action=system",null));
                JSONObject m=new JSONObject(request("GET","api.php?action=market",null));
                if(s.has("error")||a.has("error")||y.has("error")||m.has("error"))
                    throw new Exception("Сервер отказал в предоставлении данных.");
                runOnUiThread(()->{
                    summary=s;analyst=a;system=y;market=m;loading=false;
                    notice.setText("Обновлено · "+str(s,"server_time")+" МСК");setTab(activeTab);
                });
            } catch(Exception ex) {
                runOnUiThread(()->{loading=false;notice.setText("Нет связи: "+ex.getMessage());});
            }
        }).start();
    }
}
