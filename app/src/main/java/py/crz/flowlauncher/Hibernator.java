package py.crz.flowlauncher;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.List;

/**
 * Invernar apps: abre la información de cada app y toca «Forzar detención» automáticamente
 * (a través del servicio de Accesibilidad). Una app detenida así no se vuelve a abrir sola,
 * ni al encender el equipo, hasta que alguien la abra.
 */
final class Hibernator {
    private Hibernator() {}

    private static final String[] FORCE_TEXTS = {"Forzar detención", "Forzar detencion", "Forzar cierre",
            "Forzar el cierre", "Forzar parada", "Force stop", "Force Stop"};
    private static final String[] CONFIRM_TEXTS = {"Aceptar", "ACEPTAR", "OK", "Ok", "Sí", "Si", "Confirmar"};
    private static final long STEP_TIMEOUT = 9000;

    private static final ArrayDeque<String> queue = new ArrayDeque<>();
    private static final Handler handler = new Handler(Looper.getMainLooper());
    private static volatile boolean active;
    private static String current;
    private static int step; // 0 = buscando «Forzar detención», 1 = confirmando, 2 = pasando a la siguiente
    private static long stepStart;
    private static int done, already, failed;
    private static Context app;

    static boolean isActive() {
        return active;
    }

    /** Empieza a invernar. Devuelve false si el guardián de Accesibilidad no está activado. */
    static boolean start(Context c, Collection<String> pkgs) {
        if (!HomeGuardService.isEnabled(c)) return false;
        app = c.getApplicationContext();
        queue.clear();
        for (String p : pkgs) if (!p.equals(app.getPackageName())) queue.add(p);
        if (queue.isEmpty()) return true;
        done = already = failed = 0;
        active = true;
        Ui.toast(app, "Invernando " + queue.size() + " app(s)… no toques el control");
        next();
        return true;
    }

    private static void next() {
        current = queue.poll();
        if (current == null) {
            finish();
            return;
        }
        step = 0;
        stepStart = SystemClock.elapsedRealtime();
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + current));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_HISTORY
                    | Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            app.startActivity(i);
        } catch (Exception e) {
            failed++;
            handler.postDelayed(Hibernator::next, 300);
        }
    }

    private static void finish() {
        active = false;
        try {
            Intent h = new Intent(app, HomeActivity.class);
            h.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            app.startActivity(h);
        } catch (Exception ignored) {
        }
        String msg = "Invernadas: " + done;
        if (already > 0) msg += "  ·  ya estaban dormidas: " + already;
        if (failed > 0) msg += "  ·  no se pudo: " + failed;
        Ui.toast(app, msg);
    }

    /** Lo llama el servicio de Accesibilidad cada medio segundo mientras está activo. */
    static void tick(AccessibilityService s) {
        if (!active || current == null || step == 2) return;
        long now = SystemClock.elapsedRealtime();
        if (now - stepStart > STEP_TIMEOUT) {
            failed++;
            advance(s);
            return;
        }
        AccessibilityNodeInfo root;
        try {
            root = s.getRootInActiveWindow();
        } catch (Exception e) {
            root = null;
        }
        if (root == null) return;
        if (step == 0) {
            AccessibilityNodeInfo n = find(root, FORCE_TEXTS);
            if (n == null) return;
            AccessibilityNodeInfo target = clickable(n);
            if (target == null || !target.isEnabled() || !n.isEnabled()) {
                // El botón está gris: la app ya estaba detenida
                if (now - stepStart > 2500) {
                    already++;
                    advance(s);
                }
                return;
            }
            if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                step = 1;
                stepStart = now;
            }
        } else if (step == 1) {
            AccessibilityNodeInfo n = find(root, CONFIRM_TEXTS);
            if (n == null) return;
            AccessibilityNodeInfo target = clickable(n);
            if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
                done++;
                advance(s);
            }
        }
    }

    private static void advance(AccessibilityService s) {
        step = 2;
        try {
            s.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        } catch (Exception ignored) {
        }
        handler.postDelayed(Hibernator::next, 900);
    }

    private static AccessibilityNodeInfo find(AccessibilityNodeInfo root, String[] texts) {
        for (String t : texts) {
            List<AccessibilityNodeInfo> list = root.findAccessibilityNodeInfosByText(t);
            if (list == null) continue;
            for (AccessibilityNodeInfo n : list) {
                CharSequence txt = n.getText();
                if (txt == null) continue;
                String s = txt.toString().trim();
                if (s.equalsIgnoreCase(t) && n.isVisibleToUser()) return n;
            }
        }
        return null;
    }

    /** El propio nodo o el primer padre que se pueda tocar. */
    private static AccessibilityNodeInfo clickable(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        for (int i = 0; i < 6 && cur != null; i++) {
            if (cur.isClickable()) return cur;
            cur = cur.getParent();
        }
        return null;
    }
}
