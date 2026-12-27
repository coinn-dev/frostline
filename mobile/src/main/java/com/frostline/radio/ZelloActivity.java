package com.frostline.radio;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.GeneralSecurityException;
import java.util.Locale;

/** Where the bridge's Zello login is typed in. Screenshots are blocked here because it shows a password and a key. */
public class ZelloActivity extends Activity {
    private static final int PICK = 3;
    private static final Typeface KEY = Typeface.create("sans-serif-condensed", Typeface.BOLD);
    private int[] g;
    private int accent;
    private LinearLayout root;
    private EditText channel, link, user, pass, issuer, pem;
    private TextView save, result;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        g = Look.ground(Store.ground(this));
        accent = Look.key(Store.ground(this));
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(g[0]);
        sv.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(20), dp(16), dp(40));
        sv.addView(root);
        sv.setOnApplyWindowInsetsListener((v, in) -> {
            v.setPadding(0, in.getSystemWindowInsetTop(), 0, in.getSystemWindowInsetBottom());
            return in.consumeSystemWindowInsets();
        });
        setContentView(sv);
        getWindow().setStatusBarColor(g[0]);
        if (Look.isLight(Store.ground(this))) getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);

        boolean have = ZelloSetup.ready(this);
        text("IPHONE FRIENDS", 28, g[5], true, 0);
        text("Do this once, at home. It takes about 15 minutes. After that your watch joins your iPhone friends to the group.", 14, g[6], false, 6);

        head("1  Make a channel");
        text("In the Zello app, open Channels, add a channel, and create your own. Pick a name nobody would guess, then copy it here.", 14, g[6], false, 6);
        channel = field("Channel name", Store.sp(this).getString("zChannel", ""), "Exactly as it appears in Zello", 0);
        link = field("Channel link, optional", Store.sp(this).getString("zLink", ""), "From Share in the channel", InputType.TYPE_TEXT_VARIATION_URI);

        head("2  Make an account for the watch");
        text("The watch needs its own, or it could sign you out. Sign out of Zello, sign up again with a new username, join your channel, then sign back in as you.", 14, g[6], false, 6);
        user = field("Watch username", Store.sp(this).getString("zUser", ""), "Not your own", InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        pass = field("Watch password", "", have ? "Saved. Type to change it" : "", InputType.TYPE_TEXT_VARIATION_PASSWORD);

        head("3  Get a free key");
        text("Sign in to the Zello developer site, open Keys, and add a key. Copy the Issuer and Private Key. Never send them to anyone.", 14, g[6], false, 6);
        button("Open developers.zello.com", false, v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://developers.zello.com"))); }
            catch (android.content.ActivityNotFoundException e) { say("No browser on this phone"); }
        });
        issuer = field("Issuer", Store.sp(this).getString("zIssuer", ""), "", InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        pem = field("Private key", "", have ? "Saved. Paste to change it" : "Paste it here, or choose the file", 0);
        pem.setSingleLine(false);
        pem.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        pem.setMinLines(3);
        pem.setMaxLines(5);
        pem.setTextSize(12);
        button("Choose key file", false, v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK));

        head("4  Check it");
        save = button("Check and send to watch", true, v -> save());
        result = text("", 16, g[5], false, 14);
        text("Calls that go through Zello leave the protection of a private code. Private calls between Galaxy watches never go to Zello. "
                + "The key stays encrypted on this phone. The watch gets a pass that lasts 30 days and renews by itself.", 13, g[7], false, 14);
        if (have) button("Remove iPhone friends", false, v -> { ZelloSetup.forget(this); finish(); });
    }

    private void head(String s) { text(s.toUpperCase(Locale.ROOT), 20, g[5], true, 30); }

    private boolean checking;

    private void save() {
        String c = channel.getText().toString().trim(), u = user.getText().toString().trim(), p = pass.getText().toString(),
                i = issuer.getText().toString().trim(), k = pem.getText().toString();
        boolean have = ZelloSetup.ready(this);
        if (i.toLowerCase(Locale.ROOT).startsWith("issuer:")) i = i.substring(7).trim();
        if (c.isEmpty() || u.isEmpty() || i.isEmpty() || (!have && (p.isEmpty() || k.trim().isEmpty()))) { say("Fill in every box first"); return; }
        if (checking) return;
        final String fi = i, key = k.trim().isEmpty() ? null : k;
        final String[] login;
        try { login = ZelloSetup.trial(this, p, fi, key); }
        catch (GeneralSecurityException | RuntimeException e) {
            say(key == null ? "Couldn't read the saved login. Enter the password and key again" : "That private key doesn't look right. Copy all of it, BEGIN and END lines too");
            return;
        }
        checking = true;
        save.setText("CHECKING");
        result.setText("");
        new Thread(() -> {
            ZelloCheck.Result r = ZelloCheck.run(ZelloCheck.URL, c, u, login[0], login[1]);
            runOnUiThread(() -> {
                checking = false;
                if (isFinishing() || isDestroyed()) return;
                save.setText("CHECK AND SEND TO WATCH");
                String more = "";
                if (r.ok || r.offline) {                      // a wrong login is never sent; an unchecked one is, in case you're offline
                    try {
                        Store.sp(this).edit().putString("zLink", link.getText().toString().trim()).apply();
                        ZelloSetup.save(this, c, u, p, fi, key);
                        if (r.ok) more = ". Sent to your watch: turn on Menu, iPhone friends";
                    } catch (GeneralSecurityException | RuntimeException e) { more = ". Couldn't save it on this phone"; }
                }
                result.setText(r.say + more + ".");
                result.announceForAccessibility(result.getText());
            });
        }).start();
    }

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK || res != RESULT_OK || data == null || data.getData() == null) return;
        try (InputStream in = getContentResolver().openInputStream(data.getData())) {
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            int n;
            while (in != null && (n = in.read(b)) > 0 && o.size() < 60_000) o.write(b, 0, n);
            String s = o.toString("UTF-8");
            int a = s.indexOf("-----BEGIN PRIVATE KEY-----"), z = s.indexOf("-----END PRIVATE KEY-----");
            if (a < 0 || z < a) { say("No private key in that file"); return; }
            pem.setText(s.substring(a, z + 25));
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)issuer:?\\s+(\\S{20,})").matcher(s);
            if (m.find()) issuer.setText(m.group(1));
            say("Key loaded");
        } catch (Exception e) { say("Couldn't read that file"); }
    }

    private void say(String s) { Toast.makeText(this, s, Toast.LENGTH_LONG).show(); }

    private int dp(float v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    private TextView text(String s, float sp, int col, boolean bold, int top) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(col);
        t.setTypeface(bold ? KEY : Typeface.create("sans-serif", Typeface.NORMAL));
        if (!bold) t.setLineSpacing(0, 1.25f);
        t.setPadding(0, dp(top), 0, 0);
        root.addView(t);
        return t;
    }

    private EditText field(String label, String value, String hint, int kind) {
        text(label, 14, g[6], false, 18);
        EditText e = new EditText(this);
        e.setSingleLine();
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | kind);
        e.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        e.setText(value);
        e.setHint(hint);
        e.setContentDescription(label);
        e.setTextColor(g[5]);
        e.setHintTextColor(g[7]);
        e.setTextSize(16);
        e.setPadding(dp(12), dp(12), dp(12), dp(14));
        e.setBackground(new Key(g[1], g[4], dp(1), dp(4)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(6);
        root.addView(e, lp);
        return e;
    }

    private TextView button(String s, boolean primary, View.OnClickListener l) {
        TextView t = new TextView(this);
        t.setText(s.toUpperCase(Locale.ROOT));
        t.setTextSize(18);
        t.setTypeface(KEY);
        t.setGravity(Gravity.CENTER);
        t.setTextColor(primary ? Look.on(accent) : g[5]);
        t.setPadding(dp(16), dp(12), dp(16), dp(15));
        t.setMinHeight(dp(54));
        t.setBackground(new Key(primary ? accent : g[2], dp(9)));
        t.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.topMargin = dp(14);
        root.addView(t, lp);
        return t;
    }
}
