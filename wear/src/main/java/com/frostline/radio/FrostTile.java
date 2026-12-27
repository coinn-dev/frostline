package com.frostline.radio;

import android.graphics.Bitmap;

import androidx.concurrent.futures.CallbackToFutureAdapter;
import androidx.wear.protolayout.ActionBuilders;
import androidx.wear.protolayout.DimensionBuilders;
import androidx.wear.protolayout.LayoutElementBuilders;
import androidx.wear.protolayout.ModifiersBuilders;
import androidx.wear.protolayout.ResourceBuilders;
import androidx.wear.protolayout.TimelineBuilders;
import androidx.wear.tiles.EventBuilders;
import androidx.wear.tiles.RequestBuilders;
import androidx.wear.tiles.TileBuilders;
import androidx.wear.tiles.TileService;

import com.google.common.util.concurrent.ListenableFuture;

import java.io.ByteArrayOutputStream;

/** The tile beside the watch face: is the radio on, who is in range. A tap anywhere opens Frostline. */
public class FrostTile extends TileService {
    private static final String PICTURE = "p";

    @Override protected ListenableFuture<TileBuilders.Tile> onTileRequest(RequestBuilders.TileRequest r) { return done(tile()); }

    @Override protected ListenableFuture<ResourceBuilders.Resources> onTileResourcesRequest(RequestBuilders.ResourcesRequest r) {
        int w = getResources().getDisplayMetrics().widthPixels;
        return done(resources(Math.max(200, Math.min(520, w)), r.getVersion()));
    }

    /** Looking at it is the moment it has to be right. */
    @Override protected void onTileEnterEvent(EventBuilders.TileEnterEvent e) { Faces.refresh(this); }

    TileBuilders.Tile tile() {
        Faces.Now n = Faces.Now.of(this);
        ActionBuilders.LaunchAction open = new ActionBuilders.LaunchAction.Builder().setAndroidActivity(
                new ActionBuilders.AndroidActivity.Builder().setPackageName(getPackageName()).setClassName(MainActivity.class.getName()).build()).build();
        String says = "Frostline, " + n.title() + (n.missed > 0 ? ", missed calls: " + n.missed : "") + ". Tap to open";
        LayoutElementBuilders.LayoutElement all = new LayoutElementBuilders.Image.Builder().setResourceId(PICTURE).setWidth(DimensionBuilders.expand()).setHeight(DimensionBuilders.expand())
                .setContentScaleMode(LayoutElementBuilders.CONTENT_SCALE_MODE_FIT)
                .setModifiers(new ModifiersBuilders.Modifiers.Builder()
                        .setClickable(new ModifiersBuilders.Clickable.Builder().setId("open").setOnClick(open).build())
                        .setSemantics(new ModifiersBuilders.Semantics.Builder().setContentDescription(says).build()).build()).build();
        return new TileBuilders.Tile.Builder().setResourcesVersion(version(n)).setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(all)).build();
    }
    private static String version(Faces.Now n) { return Integer.toHexString(n.tile().hashCode()); }

    ResourceBuilders.Resources resources(int w, String version) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        Faces.picture(w, Faces.Now.of(this)).compress(Bitmap.CompressFormat.PNG, 100, o);
        return new ResourceBuilders.Resources.Builder().setVersion(version).addIdToImageMapping(PICTURE, new ResourceBuilders.ImageResource.Builder()
                .setInlineResource(new ResourceBuilders.InlineImageResource.Builder().setData(o.toByteArray()).setWidthPx(w).setHeightPx(w).build()).build()).build();
    }

    private static <T> ListenableFuture<T> done(T v) { return CallbackToFutureAdapter.getFuture(c -> { c.set(v); return "tile"; }); }
}
