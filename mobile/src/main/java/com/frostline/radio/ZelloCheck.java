package com.frostline.radio;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;

/** Tries a Zello login from the phone and says in plain words what is wrong, before the watch ever needs it. */
final class ZelloCheck {
    static final String URL = "wss://zello.io/ws";

    static final class Result {
        final boolean ok, offline;
        final String say;
        Result(boolean ok, boolean offline, String say) { this.ok = ok; this.offline = offline; this.say = say; }
    }

    private ZelloCheck() { }

    /** Network: call off the main thread. Takes at most about 20 seconds. */
    static Result run(String url, String channel, String user, String pass, String token) {
        final Result[] r = {null};
        WebSock ws = null;
        try {
            ws = new WebSock(url);
            final WebSock w = ws;
            Thread limit = new Thread(() -> { try { Thread.sleep(20_000); } catch (InterruptedException e) { return; } w.close(); });
            limit.setDaemon(true);
            limit.start();
            try {
                ws.text(new JSONObject().put("command", "logon").put("seq", 1).put("auth_token", token).put("username", user).put("password", pass)
                        .put("channels", new JSONArray().put(channel)).put("platform_name", "Frostline").toString());
                ws.run(new WebSock.Sink() {
                    @Override public void text(String s) {
                        if (r[0] != null) return;                 // messages already on their way after the answer
                        r[0] = read(s);
                        if (r[0] != null) w.close();              // ends run()
                    }
                    @Override public void binary(byte[] b) { }
                });
            } finally { limit.interrupt(); }
        } catch (IOException | JSONException | RuntimeException e) {
            if (r[0] == null) r[0] = ws == null ? new Result(false, true, "No internet, or Zello can't be reached. Saved, but not checked")
                    : new Result(false, true, "Zello didn't answer. Saved, but not checked");
        } finally { if (ws != null) ws.close(); }
        return r[0];
    }

    /** null = nothing decided yet. */
    static Result read(String s) {
        try {
            JSONObject o = new JSONObject(s);
            String cmd = o.optString("command"), err = o.optString("error");
            if (cmd.isEmpty()) {
                if (o.optInt("seq") != 1 || err.isEmpty()) return null;
                String e = err.toLowerCase(java.util.Locale.ROOT);
                if (e.contains("password") || e.contains("username") || e.contains("credentials")) return new Result(false, false, "Zello says the bridge username or password is wrong");
                if (e.contains("token") || e.contains("not authorized") || e.contains("issuer"))
                    return new Result(false, false, "Zello refused the login. Check the username, password, Issuer and key all belong together");
                return new Result(false, false, "Zello says: " + err);
            }
            if (!"on_channel_status".equals(cmd)) return null;
            if ("online".equals(o.optString("status"))) return new Result(true, false, "It works. The bridge joined " + o.optString("channel"));
            if (err.isEmpty()) return null;
            return new Result(false, false, "The login works, but the channel doesn't: " + err);
        } catch (JSONException e) { return null; }
    }

    /** What to send an iPhone friend. Zello has no browsing for channels: they need the link or the exact name. */
    static String invite(String channel, String link) {
        return "Talk with us on the mountain from your iPhone:\n\n1. Get the free app \"Zello Walkie Talkie\": https://apps.apple.com/app/id508231856\n"
                + "2. Make an account and allow the microphone and notifications.\n"
                + (link.isEmpty() ? "3. In Zello, open Channels, add a channel, and type this name exactly: " + channel
                : "3. Open this link to join our channel: " + link + "\n   If it doesn't open, add the channel by its exact name: " + channel)
                + "\n4. Hold the big button in Zello to talk. We hear you on our watches.\n\nIt uses mobile data, so it only works where your phone has signal.";
    }
}
