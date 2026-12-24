package com.wajeeh.filemanager;

import android.app.PendingIntent;
import android.appwidget.*;
import android.content.*;
import android.widget.RemoteViews;
import java.io.File;
import java.util.*;

/** Home screen: one favourite photo, changed now and then; a tap opens it. */
public class FavWidget extends AppWidgetProvider {
    @Override public void onUpdate(Context c, AppWidgetManager manager, int[] ids) {
        List<File> list = PhotoMarks.favourites(c);
        for (int id : ids) {
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.fav_widget);
            Intent open = new Intent(c, MainActivity.class);
            if (!list.isEmpty()) {
                File f = list.get(new Random().nextInt(list.size()));
                try {
                    v.setImageViewBitmap(R.id.fav_image, PhotoExtras.upright(f, 512));
                    open = new Intent(c, PictureViewerActivity.class).putExtra("path", f.getAbsolutePath());
                } catch (Exception e) {
                    Logger.log("widget photo", e);
                }
            } else {
                v.setImageViewResource(R.id.fav_image, R.drawable.ic_launcher);
            }
            v.setOnClickPendingIntent(R.id.fav_image, PendingIntent.getActivity(c, id, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE));
            manager.updateAppWidget(id, v);
        }
    }
}
