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
    /** Resultado de cada app: [paquete, estado, detalle] */
    private static final java.util.List<String[]> results = new java.util.ArrayList<>();
    /** Se pone en true al terminar, para que el inicio muestre el informe. */
    static volatile boolean pendingReport;

    static final String OK = "ok", ALREADY = "dormida", FAIL = "error";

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
        results.clear();
        active = true;
        Ui.toast(app, "Invernando " + queue.size() + " app(s)… no toques el control");
        next();
        return true;
    }

    /** ¿Android la tiene detenida (dormida)? */
    static boolean isStopped(Context c, String pkg) {
        try {
            android.content.pm.ApplicationInfo ai = c.getPackageManager().getApplicationInfo(pkg, 0);
            return (ai.flags & android.content.pm.ApplicationInfo.FLAG_STOPPED) != 0;
        } catch (Exception e) {
            return false;
        }
    }

    private static void next() {
        current = queue.poll();
        while (current != null && isStopped(app, current)) {
            // Ya está dormida: no hace falta abrir su información
            already++;
            results.add(new String[]{current, ALREADY, "ya estaba dormida"});
            current = queue.poll();
        }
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
            results.add(new String[]{current, FAIL, "no se pudo abrir su información"});
            handler.postDelayed(Hibernator::next, 300);
        }
    }

    private static void finish() {
        active = false;
        saveReport();
        pendingReport = true;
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
            if (isStopped(app, current)) {
                done++;
                results.add(new String[]{current, OK, "invernada"});
            } else {
                failed++;
                results.add(new String[]{current, FAIL, step == 0
                        ? "no apareció el botón «Forzar detención»" : "no apareció el botón para confirmar"});
            }
            advance(s);
            return;
        }
        // Después de tocar «Forzar detención»: si Android ya la detuvo, se da por invernada
        if (step == 1 && now - stepStart > 1200 && isStopped(app, current)) {
            done++;
            results.add(new String[]{current, OK, "invernada"});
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
                if (now - stepStart > 2500 || isStopped(app, current)) {
                    already++;
                    results.add(new String[]{current, ALREADY, "ya estaba detenida"});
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
                results.add(new String[]{current, OK, "invernada"});
                advance(s);
            }
        }
    }

    private static void saveReport() {
        try {
            org.json.JSONArray a = new org.json.JSONArray();
            for (String[] r : results) {
                a.put(new org.json.JSONObject().put("pkg", r[0]).put("st", r[1]).put("msg", r[2]));
            }
            org.json.JSONObject o = new org.json.JSONObject();
            o.put("time", System.currentTimeMillis());
            o.put("items", a);
            app.getSharedPreferences("flow_launcher", Context.MODE_PRIVATE).edit()
                    .putString("hib_report", o.toString()).apply();
        } catch (Exception ignored) {
        }
    }

    /** Muestra el informe del último invernado, con el nombre de cada app. */
    static void showReport(android.app.Activity a) {
        String js = a.getSharedPreferences("flow_launcher", Context.MODE_PRIVATE).getString("hib_report", null);
        if (js == null) {
            Ui.toast(a, "Todavía no invernaste ninguna app");
            return;
        }
        try {
            org.json.JSONObject o = new org.json.JSONObject(js);
            org.json.JSONArray items = o.getJSONArray("items");
            android.content.pm.PackageManager pm = a.getPackageManager();
            StringBuilder sb = new StringBuilder();
            final java.util.List<String> failedPkgs = new java.util.ArrayList<>();
            for (int i = 0; i < items.length(); i++) {
                org.json.JSONObject it = items.getJSONObject(i);
                String pkg = it.getString("pkg"), st = it.getString("st");
                String label = pkg;
                try {
                    label = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
                } catch (Exception ignored) {
                }
                String mark = OK.equals(st) ? "✅" : ALREADY.equals(st) ? "💤" : "❌";
                sb.append(mark).append("  ").append(label).append(" — ").append(it.getString("msg")).append("\n");
                if (FAIL.equals(st)) failedPkgs.add(pkg);
            }
            String when = new java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault())
                    .format(new java.util.Date(o.getLong("time")));
            android.app.AlertDialog.Builder b = new android.app.AlertDialog.Builder(a)
                    .setTitle("Resultado de invernar (" + when + ")")
                    .setMessage(sb.toString().trim())
                    .setPositiveButton("Cerrar", null);
            if (!failedPkgs.isEmpty()) {
                b.setNeutralButton("Reintentar las que fallaron", (d, w) -> {
                    if (!start(a, failedPkgs)) Ui.toast(a, "Activá el guardián en Accesibilidad");
                });
                b.setNegativeButton("Ver su información", (d, w) ->
                        AppRepository.openAppInfo(a, failedPkgs.get(0)));
            }
            b.show();
        } catch (Exception e) {
            Ui.toast(a, "No se pudo leer el resultado");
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
