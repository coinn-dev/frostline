package com.frostline.radio;

import com.google.android.gms.wearable.DataEvent;
import com.google.android.gms.wearable.DataEventBuffer;
import com.google.android.gms.wearable.DataMap;
import com.google.android.gms.wearable.DataMapItem;
import com.google.android.gms.wearable.WearableListenerService;

/** Receives profile edits, colours and resort maps from the Frostline phone app. */
public class PhoneListener extends WearableListenerService {
    @Override public void onDataChanged(DataEventBuffer events) {
        for (DataEvent e : events) {
            if (e.getType() != DataEvent.TYPE_CHANGED) continue;
            String path = e.getDataItem().getUri().getPath();
            if (path == null) continue;
            DataMap m = DataMapItem.fromDataItem(e.getDataItem()).getDataMap();
            if ("/profile".equals(path)) PhoneLink.applyProfile(this, m);
            else if ("/look".equals(path)) PhoneLink.applyLook(this, m);
            else if ("/zello".equals(path)) PhoneLink.saveZello(this, m);
            else if ("/goto".equals(path)) Trail.fromPhone(this, m);
            else if ("/close".equals(path)) Trail.applyClose(this, m);
            else if ("/code".equals(path)) PhoneLink.saveCode(this, m);
            else if ("/blocked".equals(path)) { RadioService s = RadioService.get(); if (Blocked.take(Prefs.sp(this), m.getString("text", ""), m.getLong("ts")) && s != null) s.blockedChanged(); }
            else if ("/update".equals(path)) Updater.receive(this, m);
            else if (path.startsWith("/mappack/")) PhoneLink.savePack(this, m);
        }
    }
}
