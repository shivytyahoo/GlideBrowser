package androidx.localbroadcastmanager.content;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal API-compatible local broadcast bus. The bundled OpenVPN
 * core broadcasts its connection state through this class; GlideBrowser
 * ships this small hand-written implementation instead of the whole
 * AndroidX library, since only in-process delivery is needed.
 */
public final class LocalBroadcastManager {
    private static LocalBroadcastManager instance;

    private static final class Entry {
        final BroadcastReceiver receiver;
        final IntentFilter filter;

        Entry(BroadcastReceiver receiver, IntentFilter filter) {
            this.receiver = receiver;
            this.filter = filter;
        }
    }

    private final Context context;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final List<Entry> entries = new ArrayList<Entry>();

    private LocalBroadcastManager(Context context) {
        this.context = context.getApplicationContext();
    }

    public static synchronized LocalBroadcastManager getInstance(Context context) {
        if (instance == null) instance = new LocalBroadcastManager(context);
        return instance;
    }

    public void registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
        if (receiver == null || filter == null) return;
        synchronized (entries) {
            entries.add(new Entry(receiver, filter));
        }
    }

    public void unregisterReceiver(BroadcastReceiver receiver) {
        synchronized (entries) {
            for (int i = entries.size() - 1; i >= 0; i--) {
                if (entries.get(i).receiver == receiver) entries.remove(i);
            }
        }
    }

    public boolean sendBroadcast(final Intent intent) {
        final List<BroadcastReceiver> targets = matching(intent);
        if (targets.isEmpty()) return false;
        handler.post(new Runnable() {
            @Override public void run() {
                for (BroadcastReceiver receiver : targets) {
                    try {
                        receiver.onReceive(context, intent);
                    } catch (Exception ignored) { }
                }
            }
        });
        return true;
    }

    public void sendBroadcastSync(Intent intent) {
        for (BroadcastReceiver receiver : matching(intent)) {
            try {
                receiver.onReceive(context, intent);
            } catch (Exception ignored) { }
        }
    }

    private List<BroadcastReceiver> matching(Intent intent) {
        List<BroadcastReceiver> out = new ArrayList<BroadcastReceiver>();
        if (intent == null || intent.getAction() == null) return out;
        synchronized (entries) {
            for (Entry entry : entries) {
                if (entry.filter.hasAction(intent.getAction())) {
                    out.add(entry.receiver);
                }
            }
        }
        return out;
    }
}
