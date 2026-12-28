package com.frostline.radio;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.view.MotionEvent;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Toast;

/** One tap sends a short message to everyone, or drops a meeting point. They get through when the wind drowns out voices. */
public class MessagesActivity extends Activity {
    private static final int[] ORDER = {0, 1, 5, 3, 2, 4, 6, 7};
    private ScrollView sv;
    private LinearLayout list;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        sv = WearList.scroller(this);
        sv.setBackground(Ui.backdropDrawable());
        list = WearList.column(this);
        sv.addView(list);
        setContentView(sv);
    }

    @Override protected void onResume() {
        super.onResume();
        sv.requestFocus();
        RadioService s = RadioService.get();
        if (s != null) s.live(35_000);                       // so "meet at my spot" has a position ready
        build();
    }

    @Override public boolean onGenericMotionEvent(MotionEvent ev) { return WearList.rotary(sv, ev) || super.onGenericMotionEvent(ev); }

    private void build() {
        list.removeAllViews();
        list.addView(WearList.title(this, "Messages"));
        RadioService s = RadioService.get();
        if (s == null) { list.addView(WearList.note(this, "Open the radio first")); return; }
        java.util.List<Group.Line> lines = s.group.lines();
        for (Group.Line l : lines.subList(0, Math.min(2, lines.size())))
            list.addView(WearList.panel(this, l.text, (l.who.isEmpty() ? "" : l.who + ", ") + android.text.format.DateFormat.getTimeFormat(this).format(new java.util.Date(l.at))));
        CatchUp.Missed miss = s.group.catchUp.next(android.os.SystemClock.elapsedRealtime());
        if (miss != null) list.addView(WearList.button(this, miss.played ? "Play missed call again" : s.group.catchUp.unheard() > 1 ? "Play missed calls, " + s.group.catchUp.unheard() : "Play missed call", !miss.played, () -> {
            if (!s.playMissed()) Toast.makeText(this, "Somebody is talking", Toast.LENGTH_SHORT).show();
            else list.postDelayed(this::build, miss.seconds * 1000L + 1_500);
        }));
        if (s.replay.any()) list.addView(WearList.row(this, "Play last call", s.replay::what, () -> {
            if (!s.playAgain()) Toast.makeText(this, "Somebody is talking", Toast.LENGTH_SHORT).show();
        }, 0));
        String w = s.group.waiting();
        if (!w.isEmpty()) list.addView(WearList.note(this, w + ". It sends when they are back in range"));
        if (s.group.meet.active(android.os.SystemClock.elapsedRealtime()) != null)
            list.addView(WearList.button(this, "Clear meeting point", true, () -> { s.group.endMeet(); build(); }));
        else list.addView(WearList.button(this, "Meet at my spot", true, () -> {
            Context app = getApplicationContext();
            s.group.meetHere(t -> Toast.makeText(app, t, Toast.LENGTH_LONG).show());
            if (s.group.pinning()) Toast.makeText(app, "Finding where you are", Toast.LENGTH_SHORT).show();
            finish();
        }));
        for (int i : ORDER) list.addView(WearList.button(this, Note.QUICK_TEXT[i], false, () -> {
            boolean kept = s.group.quick(i);
            Toast.makeText(this, s.linkedAny() ? "Sent" : kept ? "Saved. It sends when they are back in range" : "Nobody in range", Toast.LENGTH_SHORT).show();
            finish();
        }));
        list.addView(WearList.note(this, "Friends need Frostline 4.4 to see messages"));
    }
}
