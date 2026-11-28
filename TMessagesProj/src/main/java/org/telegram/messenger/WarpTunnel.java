package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.os.Handler;
import android.os.Looper;

import org.json.JSONObject;
import org.telegram.utils.proxy.ProxySettings;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Runs Cloudflare WARP (the "usque" program, shipped as libusque.so) as a local SOCKS5 server
 * on 127.0.0.1:10808 and, if wanted, adds and switches on the matching Telegram proxy.
 * Same approach as Gecko Browser's Warp.kt.
 */
public class WarpTunnel {

    /** Fixed on purpose: the Telegram proxy entry points at it once and for all. */
    public static final int PORT = 10808;

    private static final class Way {
        final boolean udp;
        final String label;
        final String[] args;
        final String endpoint;
        final String h2;

        Way(boolean udp, String label, String endpoint, String h2, String... args) {
            this.udp = udp;
            this.label = label;
            this.endpoint = endpoint;
            this.h2 = h2;
            this.args = args;
        }
    }

    // Ways of reaching Cloudflare, tried one after another (UDP first, TCP as the fallback).
    private static final Way[] WAYS = new Way[]{
            new Way(true, "UDP, normal", "162.159.198.1", null),
            new Way(true, "UDP, second address", "162.159.198.2", null),
            new Way(true, "UDP, as cloudflare.com", "162.159.198.1", null, "-s", "www.cloudflare.com"),
            new Way(true, "UDP, third address", "162.159.197.1", null),
            new Way(true, "UDP, port 500", "162.159.198.1", null, "-P", "500"),
            new Way(true, "UDP, port 4500", "162.159.198.1", null, "-P", "4500"),
            new Way(true, "UDP, small packets", "162.159.198.1", null, "-i", "1252"),
            new Way(false, "TCP, normal", null, null, "--http2"),
            new Way(false, "TCP, as zt-masque", null, null, "--http2", "-s", "zt-masque.cloudflareclient.com"),
            new Way(false, "TCP, as cloudflare.com", null, null, "--http2", "-s", "www.cloudflare.com"),
            new Way(false, "TCP, second address", null, "162.159.198.1", "--http2"),
            new Way(false, "TCP, second address, as cloudflare.com", null, "162.159.198.1", "--http2", "-s", "www.cloudflare.com"),
    };

    public static int wayCount() {
        return WAYS.length;
    }

    public static String wayLabel(int i) {
        return WAYS[i].label;
    }

    public static boolean wayIsUdp(int i) {
        return WAYS[i].udp;
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static Context appContext;
    private static Process proc;
    private static volatile boolean running;
    private static volatile boolean starting;
    private static volatile String via = "";
    private static int gen;
    private static boolean watching;
    private static final Runnable APPLY = () -> {
        if (appContext != null) {
            apply(appContext);
        }
    };

    // ---------------------------------------------------------------- settings

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences("warp", Context.MODE_PRIVATE);
    }

    /** WARP on or off. */
    public static boolean isEnabled(Context ctx) {
        return prefs(ctx).getBoolean("enabled", true);
    }

    public static void setEnabled(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("enabled", v).apply();
        apply(ctx);
    }

    /** 0 = automatic, 1 = UDP only, 2 = TCP only. */
    public static int getMode(Context ctx) {
        return prefs(ctx).getInt("mode", 0);
    }

    public static void setMode(Context ctx, int mode) {
        prefs(ctx).edit().putInt("mode", mode).putInt("mask", 0).apply();
        restart(ctx);
    }

    /** Ways ticked by hand (bit per way). 0 means nothing is ticked. */
    public static int getMask(Context ctx) {
        return prefs(ctx).getInt("mask", 0);
    }

    public static void toggleWay(Context ctx, int way) {
        int mask = getMask(ctx) ^ (1 << way);
        prefs(ctx).edit().putInt("mask", mask).apply();
        restart(ctx);
    }

    public static boolean isAutoProxy(Context ctx) {
        return prefs(ctx).getBoolean("autoProxy", true);
    }

    public static void setAutoProxy(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("autoProxy", v).apply();
        if (v) {
            apply(ctx);
        } else {
            setProxy(false);
        }
    }

    public static boolean isPauseOnVpn(Context ctx) {
        return prefs(ctx).getBoolean("pauseVpn", true);
    }

    public static void setPauseOnVpn(Context ctx, boolean v) {
        prefs(ctx).edit().putBoolean("pauseVpn", v).apply();
        apply(ctx);
    }

    // ------------------------------------------------------------------ status

    public static boolean isRunning() {
        return running;
    }

    public static boolean isStarting() {
        return starting;
    }

    /** Short text for the settings screen. */
    public static String statusText(Context ctx) {
        if (!isEnabled(ctx)) {
            return "Off";
        }
        if (isPauseOnVpn(ctx) && vpnActive(ctx)) {
            return "Paused, a VPN is on";
        }
        if (running) {
            return via.isEmpty() ? "Connected" : "Connected (" + via + ")";
        }
        if (starting) {
            return "Connecting...";
        }
        return "Not connected";
    }

    // ----------------------------------------------------------------- control

    /** Called once when the app starts. */
    public static synchronized void start(Context ctx) {
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        appContext = app;
        watchNetworks(app);
        apply(app);
    }

    /** Makes the real state match the settings. Safe to call at any time. */
    public static synchronized void apply(Context ctx) {
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        appContext = app;
        boolean wanted = isEnabled(app) && !(isPauseOnVpn(app) && vpnActive(app));
        if (wanted) {
            if (running) {
                if (isAutoProxy(app)) {
                    setProxy(true);
                }
            } else if (!starting) {
                startTunnel(app);
            }
        } else {
            stopTunnel();
            setProxy(false);
        }
    }

    /** Stops and starts again, so changed settings take effect. */
    public static synchronized void restart(Context ctx) {
        stopTunnel();
        apply(ctx);
    }

    /** Forgets the free account; a new one is made on the next start. */
    public static synchronized void resetAccount(Context ctx) {
        stopTunnel();
        File dir = new File(ctx.getFilesDir(), "warp");
        File conf = new File(dir, "config.json");
        if (conf.exists()) {
            conf.delete();
        }
        prefs(ctx).edit().remove("way").apply();
        apply(ctx);
    }

    private static void startTunnel(final Context app) {
        starting = true;
        final int my = ++gen;
        new Thread(() -> {
            try {
                launch(app, my);
            } catch (Throwable e) {
                FileLog.e(e);
            } finally {
                if (gen == my) {
                    starting = false;
                }
            }
        }, "warp-start").start();
    }

    private static void stopTunnel() {
        gen++;
        starting = false;
        running = false;
        via = "";
        Process p;
        synchronized (WarpTunnel.class) {
            p = proc;
            proc = null;
        }
        if (p != null) {
            try {
                p.destroy();
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------- VPN watcher

    private static boolean vpnActive(Context ctx) {
        try {
            ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return false;
            }
            for (Network n : cm.getAllNetworks()) {
                NetworkCapabilities c = cm.getNetworkCapabilities(n);
                if (c != null && c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                    return true;
                }
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static void watchNetworks(Context app) {
        if (watching) {
            return;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) app.getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return;
            }
            cm.registerNetworkCallback(new NetworkRequest.Builder().build(), new ConnectivityManager.NetworkCallback() {
                private void changed() {
                    MAIN.removeCallbacks(APPLY);
                    MAIN.postDelayed(APPLY, 1500);
                }

                @Override
                public void onAvailable(Network network) {
                    changed();
                }

                @Override
                public void onLost(Network network) {
                    changed();
                }
            });
            watching = true;
        } catch (Throwable e) {
            FileLog.e(e);
        }
    }

    // ------------------------------------------------------------ Telegram proxy

    private static boolean isOurs(SharedConfig.ProxyInfo info) {
        return info != null && info.settings != null && info.settings.getPort() == PORT
                && "127.0.0.1".equals(info.settings.getAddress());
    }

    /** Adds the WARP proxy to Telegram and switches it on (or switches it off if it is the current one). */
    private static void setProxy(final boolean on) {
        MAIN.postDelayed(() -> {
            try {
                if (ApplicationLoader.applicationContext == null) {
                    return;
                }
                SharedConfig.loadProxyList();
                if (on) {
                    SharedConfig.ProxyInfo ours = null;
                    for (SharedConfig.ProxyInfo i : SharedConfig.getProxyList()) {
                        if (isOurs(i)) {
                            ours = i;
                            break;
                        }
                    }
                    if (ours == null) {
                        ours = SharedConfig.addProxy(new SharedConfig.ProxyInfo(ProxySettings.builder()
                                .setAddress("127.0.0.1")
                                .setPort(PORT)
                                .setUser("")
                                .setPassword("")
                                .setSecret("")
                                .setType(ProxySettings.Type.SOCKS5)
                                .build()));
                    }
                    if (SharedConfig.currentProxy != ours || !SharedConfig.isProxyEnabled()) {
                        SharedPreferences.Editor editor = MessagesController.getGlobalMainSettings().edit();
                        ours.settings.toSharedPreferences(editor);
                        editor.commit();
                        SharedConfig.setCurrentProxy(ours);
                    }
                } else if (isOurs(SharedConfig.currentProxy) && SharedConfig.isProxyEnabled()) {
                    SharedConfig.setProxyEnable(false);
                }
            } catch (Throwable e) {
                FileLog.e(e);
            }
        }, 1000);
    }

    // ------------------------------------------------------------ the tunnel

    private static void launch(Context ctx, int my) throws Exception {
        String bin = ctx.getApplicationInfo().nativeLibraryDir + "/libusque.so";
        if (!new File(bin).exists()) {
            FileLog.e("WARP: libusque.so is not part of this build");
            return;
        }
        File dir = new File(ctx.getFilesDir(), "warp");
        dir.mkdirs();
        File conf = new File(dir, "config.json");

        // The program may still be running from last time.
        if (gen == my && tunnelWorks()) {
            onUp(ctx, my, "");
            return;
        }

        if (!conf.exists()) {
            try {
                // Makes a free WARP account once; answers "yes" to Cloudflare's terms.
                ProcessBuilder rb = new ProcessBuilder(bin, "register", "-a", "-n", "telegram", "-c", conf.getPath())
                        .directory(dir).redirectErrorStream(true)
                        .redirectOutput(new File(dir, "register.log"));
                Process r = rb.start();
                try {
                    OutputStream in = r.getOutputStream();
                    in.write("y\ny\n".getBytes(StandardCharsets.UTF_8));
                    in.flush();
                    in.close();
                } catch (Exception ignored) {
                }
                r.waitFor();
            } finally {
                // Never keep a half-made account, so the next start tries again from scratch.
                if (conf.exists() && conf.length() < 20) {
                    conf.delete();
                }
            }
            if (!conf.exists()) {
                FileLog.e("WARP: could not create the account");
                return;
            }
        }

        SharedPreferences prefs = prefs(ctx);
        int mode = prefs.getInt("mode", 0);
        int mask = prefs.getInt("mask", 0);
        int saved = prefs.getInt("way", -1);
        List<Integer> allowed = new ArrayList<>();
        for (int i = 0; i < WAYS.length; i++) {
            boolean ok = mask != 0 ? ((mask >> i) & 1) == 1 : (mode == 0 || (mode == 1) == WAYS[i].udp);
            if (ok) {
                allowed.add(i);
            }
        }
        List<Integer> order = new ArrayList<>();
        if (allowed.contains(saved)) {
            order.add(saved);
        }
        for (int i : allowed) {
            if (i != saved) {
                order.add(i);
            }
        }

        for (int w : order) {
            if (gen != my) {
                return;
            }
            if (tryWay(ctx, dir, conf, bin, w, my)) {
                prefs.edit().putInt("way", w).apply();
                return;
            }
        }
        FileLog.e("WARP: Cloudflare did not answer any way");
    }

    private static void onUp(Context ctx, int my, String how) {
        if (gen != my) {
            return;
        }
        via = how;
        running = true;
        starting = false;
        if (isAutoProxy(ctx)) {
            setProxy(true);
        }
    }

    private static void setEndpoints(File conf, String v4, String h2) {
        try {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            try (FileInputStream fin = new FileInputStream(conf)) {
                byte[] b = new byte[4096];
                int n;
                while ((n = fin.read(b)) > 0) {
                    buf.write(b, 0, n);
                }
            }
            JSONObject j = new JSONObject(new String(buf.toByteArray(), StandardCharsets.UTF_8));
            j.put("endpoint_v4", v4);
            j.put("endpoint_h2_v4", h2);
            try (FileOutputStream fout = new FileOutputStream(conf)) {
                fout.write(j.toString(2).getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    private static boolean tryWay(final Context ctx, File dir, File conf, String bin, int w, final int my) throws Exception {
        Way way = WAYS[w];
        setEndpoints(conf, way.endpoint != null ? way.endpoint : "162.159.198.1",
                way.h2 != null ? way.h2 : "162.159.198.2");
        List<String> cmd = new ArrayList<>(Arrays.asList(
                bin, "socks", "-b", "127.0.0.1", "-p", String.valueOf(PORT), "-c", conf.getPath(),
                "-d", "1.1.1.1", "-d", "1.0.0.1", "--always-reconnect", "-k", "15s"));
        cmd.addAll(Arrays.asList(way.args));
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(dir).redirectErrorStream(true)
                .redirectOutput(new File(dir, "usque.log"));
        pb.environment().put("GODEBUG", "netdns=cgo");
        Process p = pb.start();
        synchronized (WarpTunnel.class) {
            if (gen != my) {
                p.destroy();
                return false;
            }
            proc = p;
        }
        long until = System.currentTimeMillis() + (way.udp ? 7000 : 15000);
        boolean up = false;
        while (System.currentTimeMillis() < until && gen == my) {
            if (!isAlive(p)) {
                break;
            }
            if (tunnelWorks()) {
                up = true;
                break;
            }
            Thread.sleep(500);
        }
        if (up && gen == my) {
            final Process pr = p;
            onUp(ctx, my, way.udp ? "UDP" : "TCP");
            new Thread(() -> {
                try {
                    pr.waitFor();
                } catch (Exception ignored) {
                }
                boolean wasOurs;
                synchronized (WarpTunnel.class) {
                    wasOurs = proc == pr;
                    if (wasOurs) {
                        running = false;
                        via = "";
                        proc = null;
                    }
                }
                // The program ended on its own: start it again after a short pause.
                if (wasOurs && gen == my) {
                    MAIN.postDelayed(APPLY, 3000);
                }
            }, "warp-wait").start();
            return true;
        }
        try {
            p.destroy();
        } catch (Exception ignored) {
        }
        synchronized (WarpTunnel.class) {
            if (proc == p) {
                proc = null;
            }
        }
        return false;
    }

    private static boolean isAlive(Process p) {
        try {
            p.exitValue();
            return false;
        } catch (IllegalThreadStateException e) {
            return true;
        }
    }

    /** True when a SOCKS5 connection through the local server really reaches the internet. */
    private static boolean tunnelWorks() {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress("127.0.0.1", PORT), 800);
            s.setSoTimeout(4000);
            OutputStream o = s.getOutputStream();
            InputStream in = s.getInputStream();
            o.write(new byte[]{5, 1, 0});
            o.flush();
            byte[] g = new byte[2];
            if (in.read(g) != 2 || g[1] != 0) {
                return false;
            }
            // CONNECT 1.1.1.1:443, the same test Gecko Browser uses
            o.write(new byte[]{5, 1, 0, 1, 1, 1, 1, 1, 0x01, (byte) 0xBB});
            o.flush();
            byte[] r = new byte[10];
            int n = in.read(r);
            return n >= 2 && r[1] == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
