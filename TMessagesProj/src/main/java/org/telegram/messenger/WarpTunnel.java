package org.telegram.messenger;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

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
 * on 127.0.0.1:10808, so Telegram can use it as a proxy. Same approach as Gecko Browser's Warp.kt.
 */
public class WarpTunnel {

    /** Fixed on purpose: the Telegram proxy entry can point at it once and for all. */
    public static final int PORT = 10808;

    private static final class Way {
        final boolean udp;
        final String[] args;
        final String endpoint;
        final String h2;

        Way(boolean udp, String endpoint, String h2, String... args) {
            this.udp = udp;
            this.endpoint = endpoint;
            this.h2 = h2;
            this.args = args;
        }
    }

    // Ways of reaching Cloudflare, tried one after another (UDP first, TCP as the fallback).
    private static final Way[] WAYS = new Way[]{
            new Way(true, "162.159.198.1", null),
            new Way(true, "162.159.198.2", null),
            new Way(true, "162.159.198.1", null, "-s", "www.cloudflare.com"),
            new Way(true, "162.159.197.1", null),
            new Way(true, "162.159.198.1", null, "-P", "500"),
            new Way(true, "162.159.198.1", null, "-P", "4500"),
            new Way(true, "162.159.198.1", null, "-i", "1252"),
            new Way(false, null, null, "--http2"),
            new Way(false, null, null, "--http2", "-s", "zt-masque.cloudflareclient.com"),
            new Way(false, null, null, "--http2", "-s", "www.cloudflare.com"),
            new Way(false, null, "162.159.198.1", "--http2"),
            new Way(false, null, "162.159.198.1", "--http2", "-s", "www.cloudflare.com"),
    };

    private static Process proc;
    private static volatile boolean running;
    private static volatile boolean starting;
    private static int gen;

    public static boolean isRunning() {
        return running;
    }

    public static boolean isStarting() {
        return starting;
    }

    public static synchronized void start(final Context ctx) {
        if (running || starting) {
            return;
        }
        starting = true;
        final int my = ++gen;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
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

    public static synchronized void stop() {
        gen++;
        starting = false;
        running = false;
        Process p = proc;
        proc = null;
        if (p != null) {
            try {
                p.destroy();
            } catch (Exception ignored) {
            }
        }
    }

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
        if (tunnelWorks()) {
            running = true;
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

        SharedPreferences prefs = ctx.getSharedPreferences("warp", Context.MODE_PRIVATE);
        int saved = prefs.getInt("way", -1);
        List<Integer> order = new ArrayList<>();
        if (saved >= 0 && saved < WAYS.length) {
            order.add(saved);
        }
        for (int i = 0; i < WAYS.length; i++) {
            if (i != saved) {
                order.add(i);
            }
        }

        for (int w : order) {
            if (gen != my) {
                return;
            }
            if (tryWay(bin, dir, conf, WAYS[w], my)) {
                prefs.edit().putInt("way", w).apply();
                running = true;
                return;
            }
        }
        FileLog.e("WARP: Cloudflare did not answer any way");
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

    private static boolean tryWay(String bin, File dir, File conf, Way way, int my) throws Exception {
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
            new Thread(() -> {
                try {
                    pr.waitFor();
                } catch (Exception ignored) {
                }
                synchronized (WarpTunnel.class) {
                    if (proc == pr) {
                        running = false;
                        proc = null;
                    }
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
