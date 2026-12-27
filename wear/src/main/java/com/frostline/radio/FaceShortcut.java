package com.frostline.radio;

import android.app.PendingIntent;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.RemoteException;

import androidx.wear.watchface.complications.data.ComplicationData;
import androidx.wear.watchface.complications.data.ComplicationText;
import androidx.wear.watchface.complications.data.ComplicationType;
import androidx.wear.watchface.complications.data.MonochromaticImage;
import androidx.wear.watchface.complications.data.MonochromaticImageComplicationData;
import androidx.wear.watchface.complications.data.PlainComplicationText;
import androidx.wear.watchface.complications.data.ShortTextComplicationData;
import androidx.wear.watchface.complications.data.SmallImage;
import androidx.wear.watchface.complications.data.SmallImageComplicationData;
import androidx.wear.watchface.complications.data.SmallImageType;
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceService;
import androidx.wear.watchface.complications.datasource.ComplicationRequest;

/** Frostline on the watch face: the logo in your colours, or how many friends are in range. A tap opens the talk button. */
public class FaceShortcut extends ComplicationDataSourceService {
    @Override public void onComplicationRequest(ComplicationRequest r, ComplicationRequestListener l) {
        try { l.onComplicationData(make(r.getComplicationType(), Faces.Now.of(this))); } catch (RemoteException ignored) { }
    }

    /** What the picker shows. */
    @Override public ComplicationData getPreviewData(ComplicationType t) {
        Faces.Now n = Faces.Now.of(this);
        n.on = true;
        n.near = 3;
        return make(t, n);
    }

    ComplicationData make(ComplicationType t, Faces.Now n) {
        PendingIntent open = PendingIntent.getActivity(this, 21, new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        ComplicationText says = text("Frostline, " + n.title());
        MonochromaticImage sign = new MonochromaticImage.Builder(Icon.createWithResource(this, R.drawable.ic_stat_radio)).build();
        if (t == ComplicationType.SMALL_IMAGE)
            return new SmallImageComplicationData.Builder(new SmallImage.Builder(Icon.createWithBitmap(Logo.bitmap(144, n.app, n.dot, n.on, null)), SmallImageType.PHOTO).build(), says).setTapAction(open).build();
        if (t == ComplicationType.MONOCHROMATIC_IMAGE) return new MonochromaticImageComplicationData.Builder(sign, says).setTapAction(open).build();
        if (t == ComplicationType.SHORT_TEXT) return new ShortTextComplicationData.Builder(text(n.on ? "" + n.near : "Off"), says).setMonochromaticImage(sign).setTapAction(open).build();
        return null;
    }
    private static ComplicationText text(String s) { return new PlainComplicationText.Builder(s).build(); }
}
