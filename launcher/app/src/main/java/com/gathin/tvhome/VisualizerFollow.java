package com.gathin.tvhome;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;

import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Supplier;

/**
 * Keeps a running visualizer on the saved choices while it is up, so a change from the phone remote shows at once.
 * Where a VisualizerPanel is open it takes the change, so its rows show it too.
 */
final class VisualizerFollow implements SharedPreferences.OnSharedPreferenceChangeListener {
    private static final Set<VisualizerFollow> LIVE = new CopyOnWriteArraySet<>();

    private final Context context;
    private final VisualizerPanel.Host host;
    private final Supplier<VisualizerPanel> panel;
    private final SharedPreferences chosen;
    private VisualizerOptions applied;

    VisualizerFollow(Context context, VisualizerPanel.Host host, Supplier<VisualizerPanel> panel) {
        this.context = context;
        this.host = host;
        this.panel = panel;
        chosen = context.getSharedPreferences(Config.VISUALIZER_NAME, Context.MODE_PRIVATE);
        applied = Config.visualizerOptions(context);
        chosen.registerOnSharedPreferenceChangeListener(this);
        LIVE.add(this);
    }

    void stop() {
        chosen.unregisterOnSharedPreferenceChangeListener(this);
        LIVE.remove(this);
    }

    @Override
    public void onSharedPreferenceChanged(SharedPreferences prefs, String key) {
        VisualizerOptions now = Config.visualizerOptions(context);
        VisualizerPanel open = panel.get();
        if (open != null && open.isShown()) {
            open.reload();
        } else {
            MusicVisual visual = host.visual();
            boolean on = now.is(VisualizerOptions.ENABLED);
            if (on != (visual != null) || on && applied.needsRestart(now)) host.restartVisual(now);
            else if (on) visual.options(now);
        }
        applied = now;
    }

    static void skipAll() {
        new Handler(Looper.getMainLooper()).post(() -> {
            for (VisualizerFollow f : LIVE) {
                MusicVisual visual = f.host.visual();
                if (visual != null) visual.skip();
            }
        });
    }
}
