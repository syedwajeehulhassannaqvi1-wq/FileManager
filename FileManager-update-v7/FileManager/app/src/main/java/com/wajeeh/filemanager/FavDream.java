package com.wajeeh.filemanager;

import android.os.Handler;
import android.service.dreams.DreamService;
import android.widget.ImageView;
import java.io.File;
import java.util.List;

/** Screen saver that shows the favourite photos one after another. */
public class FavDream extends DreamService {
    private final Handler handler = new Handler();
    private int next;

    @Override public void onDreamingStarted() {
        final ImageView view = new ImageView(this);
        view.setBackgroundColor(0xff000000);
        setFullscreen(true);
        setContentView(view);
        final List<File> list = PhotoMarks.favourites(this);
        if (list.isEmpty()) return;
        handler.post(new Runnable() {
            @Override public void run() {
                try {
                    File photo = list.get(next++ % list.size());
                    view.setImageBitmap(PhotoExtras.upright(photo, 1600));
                    view.setContentDescription("Favourite photo: " + photo.getName());
                } catch (Exception e) {
                    Logger.log("screen saver photo", e);
                }
                handler.postDelayed(this, 8000);
            }
        });
    }

    @Override public void onDreamingStopped() {
        handler.removeCallbacksAndMessages(null);
    }
}
