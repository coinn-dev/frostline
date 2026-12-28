package com.frostline.radio;

import android.app.Activity;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.ArrayList;
import java.util.List;

/** Who the talk button reaches: everyone on the channel, or one friend (relayed through the group). */
public class TalkToActivity extends Activity {

    static final String EXTRA_FIND = "find", EXTRA_BLOCK = "block";
    private ScrollView sv;
    private boolean find, block;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        find = getIntent().getBooleanExtra(EXTRA_FIND, false);
        block = getIntent().getBooleanExtra(EXTRA_BLOCK, false);
        sv = WearList.scroller(this);
        sv.setBackgroundColor(Ui.BG);
        LinearLayout list = WearList.column(this);
        sv.addView(list);
        setContentView(sv);

        list.addView(WearList.title(this, block ? "Block" : find ? "Find" : "Talk to"));
        RadioService s = RadioService.get();
        int current = s == null ? 0 : s.getTarget();
                if (!find && !block) list.addView(option("ALL", "Your whole group", 0, current == 0, 0, "Everyone"));

        List<RadioService.Friend> fs = new ArrayList<>();
        if (s != null) fs.addAll(s.friends());
        long now = System.currentTimeMillis();
        fs.removeIf(f -> now - f.time > 30 * 60_000L);
        fs.sort((a, c) -> Long.compare(c.time, a.time));
        if (!fs.isEmpty() && !find && !block) list.addView(WearList.header(this, "Just one person"));
        android.location.Location me = s == null ? null : s.myFix();
        for (RadioService.Friend f : fs) {
            long min = (now - f.time) / 60000;
            StringBuilder sub = new StringBuilder();
            if (me != null && !Double.isNaN(f.lat) && now - f.posTime < 5 * 60_000L)
                sub.append(Ui.dist(Ui.meters(me.getLatitude(), me.getLongitude(), f.lat, f.lon))).append(" away · ");
            sub.append(f.id < 0 ? "on Zello" : f.direct ? "nearby" : "through a friend");
            if (f.batt >= 0 && f.batt <= 25) sub.append(" · battery ").append(f.batt).append("%");
            if (min >= 3) sub.append(" · ").append(min).append(" min ago");
            list.addView(option(Ui.call(f.name), sub.toString(), Ui.tint(Prefs.COLORS[Math.floorMod(f.colorIdx, Prefs.COLORS.length)]),
                    !find && !block && current == f.id, f.id, f.name));
        }
        if (fs.isEmpty() && !block) list.addView(WearList.note(this, "Friends appear here once they open Frostline near you"));
        if (block) {
            java.util.Map<Integer, String> no = Blocked.all(Prefs.sp(this));
            if (!no.isEmpty()) list.addView(WearList.header(this, "Blocked, tap to unblock"));
            for (java.util.Map.Entry<Integer, String> e : no.entrySet()) list.addView(WearList.button(this, e.getValue(), false, () -> set(e.getKey(), "", false)));
            list.addView(WearList.note(this, "You won't hear or see them. They can still hear you, unless you use a private code"));
            return;
        }
        if (!fs.isEmpty() && !find) list.addView(WearList.note(this, "On the talk screen, a full dot is near you. A ring is reached through a friend"));
        list.addView(WearList.note(this, find ? "An arrow points you to them. Works best outdoors, more than 15 m apart" : "Only they hear you, even when the call travels through others"));
        if (!find) list.addView(WearList.button(this, "Block someone", false, () -> { startActivity(new android.content.Intent(this, TalkToActivity.class).putExtra(EXTRA_BLOCK, true)); finish(); }));
    }

    private void set(int id, String name, boolean on) {
        RadioService s = RadioService.get();
        if (s != null) s.block(id, name, on); else { Blocked.set(Prefs.sp(this), id, name, on); Blocked.push(this, Prefs.sp(this)); }
        android.widget.Toast.makeText(this, on ? name + " is blocked" : "Unblocked", android.widget.Toast.LENGTH_SHORT).show();
        finish();
    }

    @Override protected void onResume() {
        super.onResume();
        sv.requestFocus();
    }

    @Override public boolean onGenericMotionEvent(MotionEvent ev) {
        return WearList.rotary(sv, ev) || super.onGenericMotionEvent(ev);
    }

    private LinearLayout option(String title, String sub, int dot, boolean selected, int id, String name) {
        LinearLayout r = WearList.row(this, title, () -> sub, () -> {
            if (block) { set(id, name, true); return; }
            if (find) {
                startActivity(new android.content.Intent(this, FindActivity.class).putExtra(FindActivity.EXTRA_ID, id).putExtra(FindActivity.EXTRA_NAME, name));
                finish();
                return;
            }
            RadioService s = RadioService.get();
            if (s != null) s.setTarget(id, name);
            finish();
        }, dot);
        android.widget.TextView t = (android.widget.TextView) r.getChildAt(0), v = (android.widget.TextView) r.getChildAt(1);
        t.setTypeface(Ui.KEY);
        t.setTextSize(20);
        t.setTextColor(Ui.T1);
        v.setTypeface(Ui.REG);
        v.setTextSize(13);
        v.setTextColor(Ui.T2);
        t.setCompoundDrawablesRelative(v.getCompoundDrawablesRelative()[0], null, null, null);   // colour sits by the name
        t.setCompoundDrawablePadding(WearList.dp(this, 8));
        v.setCompoundDrawablesRelative(null, null, null, null);
        if (selected) {                                   // selection is one of the accent's few jobs
            Key bg = (Key) r.getBackground();
            bg.face = Ui.S2;
            bg.edge = Ui.ACCENT_TEXT;
            bg.edgeW = WearList.dp(this, 3);
        }
        r.setOnLongClickListener(x -> { x.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); return false; });
        return r;
    }
}
