package com.wajeeh.filemanager;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Other apps can share files (or text) to File Manager with "Share": the person chooses where to save them. */
public class ReceiveActivity extends Activity {

    private final List<Uri> uris = new ArrayList<Uri>();
    private String sharedText;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        Intent in = getIntent();
        Logger.log("Receive: " + in.getAction() + " type " + in.getType());

        try {
            try {
                Uri one = in.getParcelableExtra(Intent.EXTRA_STREAM);
                if (one != null) uris.add(one);
            } catch (Throwable t) {
                Logger.log("Receive: single stream not readable", t);   // SEND_MULTIPLE keeps a list here
            }
            try {
                ArrayList<Uri> many = in.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
                if (many != null) {
                    for (Uri u : many) if (u != null && !uris.contains(u)) uris.add(u);
                }
            } catch (Throwable t) {
                Logger.log("Receive: stream list not readable", t);
            }
            ClipData cd = in.getClipData();
            if (cd != null) {
                for (int i = 0; i < cd.getItemCount(); i++) {
                    Uri u = cd.getItemAt(i).getUri();
                    if (u != null && !uris.contains(u)) uris.add(u);
                }
            }
            if (uris.isEmpty()) {
                CharSequence t = in.getCharSequenceExtra(Intent.EXTRA_TEXT);
                if (t != null && t.length() > 0) sharedText = t.toString();
            }
        } catch (Throwable t) {
            Logger.log("Receive read error", t);
        }

        if (uris.isEmpty() && sharedText == null) {
            DetailLog.toast(DetailLog.FILES, this, "Nothing to save", Toast.LENGTH_LONG).show();
            finish();
            return;
        }

        Intent save = new Intent(this, SaveActivity.class);
        if (sharedText != null) {
            save.putExtra(SaveActivity.EXTRA_SHARED_TEXT, sharedText);
        } else {
            save.putParcelableArrayListExtra(SaveActivity.EXTRA_URIS, new ArrayList<Uri>(uris));
            ClipData grant = ClipData.newRawUri("", uris.get(0));   // passes the read permission on
            for (int i = 1; i < uris.size(); i++) grant.addItem(new ClipData.Item(uris.get(i)));
            save.setClipData(grant);
            save.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        }
        try {
            startActivity(save);
        } catch (Throwable t) {
            Logger.log("Receive: cannot open the save screen", t);
            DetailLog.toast(DetailLog.FILES, this, "Could not read the shared file", Toast.LENGTH_LONG).show();
        }
        finish();
    }
}
