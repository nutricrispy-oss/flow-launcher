package py.crz.flowlauncher;

import android.app.ActivityManager;
import android.app.AlarmManager;
import android.app.AlertDialog;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.os.StatFs;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.KeyEvent;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Centro de mantenimiento: estado del equipo y herramientas de limpieza. */
public class MaintenanceActivity extends BaseActivity {

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private TextView ramValue, ramDetail, stoValue, stoDetail, devDetail;
    private ProgressBar ramBar, stoBar;

    private final Runnable refresher = new Runnable() {
        @Override
        public void run() {
            refreshStats();
            handler.postDelayed(this, 3000);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        render(focusedRow());
        handler.removeCallbacks(refresher);
        handler.post(refresher);
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(refresher);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        executor.shutdownNow();
        super.onDestroy();
    }

    private void render(int focus) {
        clear();
        header("Centro de mantenimiento", "Estado del equipo y herramientas de limpieza");

        // Tarjetas de estado (RAM · Almacenamiento · Equipo)
        LinearLayout cards = new LinearLayout(this);
        cards.setOrientation(LinearLayout.HORIZONTAL);
        cards.setPadding(0, Ui.dp(this, 14), 0, Ui.dp(this, 6));
        LinearLayout ram = card("MEMORIA RAM");
        ramValue = Ui.text(this, "", 24, t.text, true);
        ramBar = bar();
        ramDetail = Ui.text(this, "", 13, t.subtext, false);
        ram.addView(ramValue);
        ram.addView(ramBar);
        ram.addView(ramDetail);
        LinearLayout sto = card("ALMACENAMIENTO INTERNO");
        stoValue = Ui.text(this, "", 24, t.text, true);
        stoBar = bar();
        stoDetail = Ui.text(this, "", 13, t.subtext, false);
        sto.addView(stoValue);
        sto.addView(stoBar);
        sto.addView(stoDetail);
        LinearLayout dev = card("EQUIPO");
        devDetail = Ui.text(this, "", 13, t.subtext, false);
        devDetail.setLineSpacing(0, 1.2f);
        dev.addView(devDetail);
        cards.addView(ram, weight(true));
        cards.addView(sto, weight(true));
        cards.addView(dev, weight(false));
        body.addView(cards);

        section("Limpieza y rendimiento");
        row("Liberar memoria RAM", "Cierra las apps que quedaron abiertas en segundo plano", this::freeRam);
        row("Limpiar caché del launcher", "Borra archivos temporales de Flow Launcher", this::clearOwnCache);
        row("Recargar lista de aplicaciones", "Útil si una app nueva no aparece", () -> {
            HomeActivity.needsReload = true;
            Ui.toast(this, "La lista se recargará al volver al inicio");
        });
        row("Reiniciar Flow Launcher", "Cierra y vuelve a abrir el launcher", this::restartLauncher);

        section("Invernar apps");
        int nHib = prefs.hibernateList().size();
        row("Apps para invernar (" + nHib + ")", nHib == 0 ? "Elegí qué apps querés dormir (por ejemplo, Flow)"
                : "Tocá para cambiar la lista", this::chooseHibernate);
        row("Invernar ahora", "Fuerza la detención de las apps elegidas. Quedan dormidas hasta que las abras",
                this::hibernateNow);
        row("Ver el último resultado", "Qué apps se invernaron y cuáles no (con el nombre)",
                () -> Hibernator.showReport(this));
        row("Invernar al encender", prefs.hibernateOnBoot()
                ? "Sí: 25 segundos después de prender la Flow Box" : "No", () -> {
            prefs.setHibernateOnBoot(!prefs.hibernateOnBoot());
            render(focusedRow());
        });

        section("Diagnóstico");
        row("Probar botones del control", "Muestra el código de cada botón que presiones",
                this::keyTester);

        section("Aplicaciones y sistema");
        row("Administrador de aplicaciones", "Abrir, ver información o desinstalar apps",
                () -> startActivity(new Intent(this, AppManagerActivity.class)));
        row("Apps de Android (borrar caché / forzar detención)", "Pantalla de aplicaciones del sistema",
                () -> AppRepository.openSystemScreen(this, Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS,
                        Settings.ACTION_APPLICATION_SETTINGS));
        row("Almacenamiento del sistema", "Ver qué ocupa espacio",
                () -> AppRepository.openSystemScreen(this, Settings.ACTION_INTERNAL_STORAGE_SETTINGS,
                        Settings.ACTION_SETTINGS));
        row("Configuración de red", "Wi-Fi o cable de red",
                () -> AppRepository.openSystemScreen(this, Settings.ACTION_WIFI_SETTINGS,
                        Settings.ACTION_WIRELESS_SETTINGS, Settings.ACTION_SETTINGS));
        row("Fecha y hora", "Corregir la hora si el reloj aparece mal",
                () -> AppRepository.openSystemScreen(this, Settings.ACTION_DATE_SETTINGS,
                        Settings.ACTION_SETTINGS));

        refreshStats();
        focusRow(focus);
    }

    private LinearLayout card(String title) {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        int p = Ui.dp(this, 16);
        c.setPadding(p, p, p, p);
        c.setBackground(Ui.rounded(t.card, Ui.dp(this, 14), 0, 0));
        TextView tt = Ui.text(this, title, 12, t.accent, true);
        tt.setLetterSpacing(0.08f);
        c.addView(tt);
        return c;
    }

    private LinearLayout.LayoutParams weight(boolean gapRight) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -1, 1f);
        if (gapRight) lp.rightMargin = Ui.dp(this, 14);
        return lp;
    }

    private ProgressBar bar() {
        ProgressBar b = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        b.setMax(100);
        b.setProgressTintList(ColorStateList.valueOf(t.accent));
        b.setProgressBackgroundTintList(ColorStateList.valueOf(t.subtext));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, Ui.dp(this, 10));
        lp.topMargin = Ui.dp(this, 6);
        lp.bottomMargin = Ui.dp(this, 6);
        b.setLayoutParams(lp);
        return b;
    }

    private long[] ram() {
        ActivityManager am = (ActivityManager) getSystemService(Context.ACTIVITY_SERVICE);
        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
        am.getMemoryInfo(mi);
        return new long[]{mi.totalMem, mi.availMem};
    }

    private void refreshStats() {
        if (ramValue == null) return;
        try {
            long[] r = ram();
            long used = r[0] - r[1];
            int pct = r[0] > 0 ? (int) (used * 100 / r[0]) : 0;
            ramValue.setText(pct + "% en uso");
            ramBar.setProgress(pct);
            ramDetail.setText(Ui.formatBytes(used) + " usados de " + Ui.formatBytes(r[0])
                    + "  ·  libres " + Ui.formatBytes(r[1]));
        } catch (Exception ignored) {
        }
        try {
            StatFs fs = new StatFs(Environment.getDataDirectory().getPath());
            long total = fs.getTotalBytes(), free = fs.getAvailableBytes();
            long used = total - free;
            int pct = total > 0 ? (int) (used * 100 / total) : 0;
            stoValue.setText(pct + "% ocupado");
            stoBar.setProgress(pct);
            stoDetail.setText(Ui.formatBytes(free) + " libres de " + Ui.formatBytes(total));
        } catch (Exception ignored) {
        }
        DisplayMetrics dm = new DisplayMetrics();
        getWindowManager().getDefaultDisplay().getRealMetrics(dm);
        long up = SystemClock.elapsedRealtime() / 1000;
        String ip = HomeActivity.localIp();
        devDetail.setText(Build.MANUFACTURER + " " + Build.MODEL
                + "\nAndroid " + Build.VERSION.RELEASE + " (API " + Build.VERSION.SDK_INT + ")"
                + "\nPantalla " + dm.widthPixels + " × " + dm.heightPixels
                + "\nIP " + (ip == null ? "sin conexión" : ip)
                + "\nEncendido hace " + (up / 3600) + " h " + ((up % 3600) / 60) + " min");
    }

    // ------------------------------------------------------------------ Acciones

    private void freeRam() {
        Ui.toast(this, "Liberando memoria…");
        executor.execute(() -> {
            final Context c = getApplicationContext();
            long before = ram()[1];
            ActivityManager am = (ActivityManager) c.getSystemService(Context.ACTIVITY_SERVICE);
            int count = 0;
            try {
                List<ApplicationInfo> list = c.getPackageManager().getInstalledApplications(0);
                for (ApplicationInfo ai : list) {
                    if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) continue;
                    if (ai.packageName.equals(c.getPackageName())) continue;
                    try {
                        am.killBackgroundProcesses(ai.packageName);
                        count++;
                    } catch (Exception ignored) {
                    }
                }
            } catch (Exception ignored) {
            }
            SystemClock.sleep(1500);
            long freed = Math.max(0, ram()[1] - before);
            final String msg = "Se revisaron " + count + " apps.\nMemoria liberada: " + Ui.formatBytes(freed)
                    + "\nMemoria libre ahora: " + Ui.formatBytes(ram()[1]);
            runOnUiThread(() -> {
                if (isFinishing()) return;
                refreshStats();
                new AlertDialog.Builder(this)
                        .setTitle("Memoria liberada")
                        .setMessage(msg)
                        .setPositiveButton("Listo", null)
                        .show();
            });
        });
    }

    // ------------------------------------------------------------------ Invernar

    /** Apps que nunca se ofrecen (dormirlas puede dejar el equipo sin funcionar bien). */
    private static boolean essential(String pkg) {
        return pkg.equals("android") || pkg.startsWith("com.android.systemui")
                || pkg.contains("inputmethod") || pkg.contains("tvsettings") || pkg.equals("com.android.settings")
                || pkg.equals("com.android.tv.settings") || pkg.contains("packageinstaller")
                || pkg.contains("permissioncontroller") || pkg.contains(".gms") || pkg.equals("com.android.vending");
    }

    private void chooseHibernate() {
        executor.execute(() -> {
            final List<AppItem> list = new java.util.ArrayList<>();
            for (AppItem a : AppRepository.load(getApplicationContext(), false)) {
                if (!essential(a.pkg)) list.add(a);
            }
            runOnUiThread(() -> {
                if (isFinishing()) return;
                final java.util.Set<String> current = prefs.hibernateList();
                final String[] labels = new String[list.size()];
                final boolean[] checked = new boolean[list.size()];
                for (int i = 0; i < list.size(); i++) {
                    labels[i] = list.get(i).label + (list.get(i).system ? "  (sistema)" : "")
                            + (Hibernator.isStopped(this, list.get(i).pkg) ? "  💤" : "");
                    checked[i] = current.contains(list.get(i).pkg);
                }
                new AlertDialog.Builder(this)
                        .setTitle("Apps para invernar")
                        .setMultiChoiceItems(labels, checked, (d, w, c) -> checked[w] = c)
                        .setPositiveButton("Guardar", (d, w) -> {
                            java.util.Set<String> out = new java.util.HashSet<>();
                            for (int i = 0; i < list.size(); i++) if (checked[i]) out.add(list.get(i).pkg);
                            prefs.setHibernateList(out);
                            render(focusedRow());
                        })
                        .setNegativeButton("Cancelar", null)
                        .show();
            });
        });
    }

    private void hibernateNow() {
        java.util.Set<String> list = prefs.hibernateList();
        if (list.isEmpty()) {
            Ui.toast(this, "Primero elegí las apps en «Apps para invernar»");
            return;
        }
        if (!HomeGuardService.isEnabled(this)) {
            new AlertDialog.Builder(this)
                    .setTitle("Falta activar el guardián")
                    .setMessage("Para invernar apps hay que activar «Flow Launcher - Volver al inicio» "
                            + "en Accesibilidad.")
                    .setPositiveButton("Abrir Accesibilidad",
                            (d, w) -> HomeGuardService.openAccessibilitySettings(this))
                    .setNegativeButton("Cancelar", null)
                    .show();
            return;
        }
        Hibernator.start(this, list);
    }

    /** Muestra qué envía cada botón del control (para diagnosticar el botón Salir, etc.). */
    private void keyTester() {
        final TextView log = Ui.text(this, "Presioná cualquier botón del control…\n"
                + "(se cierra solo 8 segundos después del último botón)", 18, 0xFFFFFFFF, false);
        int p = Ui.dp(this, 24);
        log.setPadding(p, p, p, p);
        log.setMinWidth(Ui.dp(this, 460));
        final AlertDialog d = new AlertDialog.Builder(this).setTitle("Probar botones").setView(log).create();
        final StringBuilder sb = new StringBuilder();
        final Runnable close = d::dismiss;
        d.setOnKeyListener((di, code, ev) -> {
            if (ev.getAction() == KeyEvent.ACTION_DOWN && ev.getRepeatCount() == 0) {
                String line = KeyEvent.keyCodeToString(code).replace("KEYCODE_", "") + "  (" + code + ")";
                sb.insert(0, line + "\n");
                if (sb.length() > 400) sb.setLength(400);
                log.setText(sb.toString());
                handler.removeCallbacks(close);
                handler.postDelayed(close, 8000);
            }
            return true;
        });
        d.show();
        handler.postDelayed(close, 15000);
    }

    private void clearOwnCache() {
        long size = delete(getCacheDir()) + delete(getExternalCacheDir());
        Ui.toast(this, "Caché limpiada (" + Ui.formatBytes(size) + ")");
    }

    /** Borra el contenido de una carpeta y devuelve cuántos bytes liberó. */
    private static long delete(File dir) {
        if (dir == null || !dir.exists()) return 0;
        long total = 0;
        File[] files = dir.listFiles();
        if (files == null) return 0;
        for (File f : files) {
            if (f.isDirectory()) {
                total += delete(f);
                f.delete();
            } else {
                total += f.length();
                f.delete();
            }
        }
        return total;
    }

    private void restartLauncher() {
        Intent i = new Intent(this, HomeActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        int flags = PendingIntent.FLAG_CANCEL_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= 0x04000000; // FLAG_IMMUTABLE
        PendingIntent pi = PendingIntent.getActivity(this, 77, i, flags);
        AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.set(AlarmManager.RTC, System.currentTimeMillis() + 600, pi);
        finishAffinity();
        handler.postDelayed(() -> android.os.Process.killProcess(android.os.Process.myPid()), 200);
    }
}
