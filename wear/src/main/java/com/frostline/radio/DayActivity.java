package com.frostline.radio;

import android.app.Activity;
import android.os.Bundle;
import android.view.MotionEvent;
import android.widget.LinearLayout;
import android.widget.ScrollView;

import java.util.List;

/** Everybody's day, side by side. */
public class DayActivity extends Activity {
    private ScrollView sv;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        Ui.load(this);
        sv = WearList.scroller(this);
        sv.setBackground(Ui.backdropDrawable());
        LinearLayout list = WearList.column(this);
        sv.addView(list);
        setContentView(sv);
        list.addView(WearList.title(this, "Group today"));
        RadioService s = RadioService.get();
        if (s != null) s.group.shareDay(true);
        boolean mi = Prefs.imperial(this);
        List<DayBoard.Day> l = DayBoard.list(Prefs.sp(this));
        if (l.isEmpty()) list.addView(WearList.note(this, "Nobody has recorded a run yet today. Press REC on the map to start yours"));
        if (l.size() > 1) for (String[] x : DayBoard.best(l, mi)) list.addView(WearList.panel(this, x[0], x[1] + ", " + x[2]));
        if (l.size() > 1) list.addView(WearList.header(this, "Everyone"));
        for (DayBoard.Day d : l) list.addView(WearList.panel(this, d.name, DayBoard.speed(d.kmh, mi) + " top speed\n" + d.runs + (d.runs == 1 ? " run, " : " runs, ") + DayBoard.down(d.down, mi) + " down"));
        if (!l.isEmpty()) list.addView(WearList.note(this, "Only days recorded on a watch are here"));
    }

    @Override protected void onResume() { super.onResume(); sv.requestFocus(); }
    @Override public boolean onGenericMotionEvent(MotionEvent ev) { return WearList.rotary(sv, ev) || super.onGenericMotionEvent(ev); }
}
