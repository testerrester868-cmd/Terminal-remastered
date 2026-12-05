package com.terminal.terminal;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.concurrent.TimeUnit;

/**
 * Runs a command through the system shell (/system/bin/sh) as a fallback for
 * commands that are not implemented as built-ins. Everything runs inside the
 * app sandbox: no root is required or used.
 */
public final class Shell {

    public static final class Result {
        public final int exitCode;
        public final String stdout;
        public final String stderr;

        Result(int exitCode, String stdout, String stderr) {
            this.exitCode = exitCode;
            this.stdout = stdout;
            this.stderr = stderr;
        }
    }

    private static final long TIMEOUT_SECONDS = 30;

    private Shell() {
    }

    public static boolean isAvailable() {
        return new File("/system/bin/sh").exists();
    }

    public static Result run(String command, final File cwd) {
        Process process = null;
        try {
            ProcessBuilder pb = new ProcessBuilder("/system/bin/sh", "-c", command);
            pb.directory(cwd != null && cwd.isDirectory() ? cwd : new File("/"));
            pb.environment().put("HOME", cwd != null ? cwd.getAbsolutePath() : "/");
            pb.environment().put("PWD", cwd != null ? cwd.getAbsolutePath() : "/");
            pb.environment().put("SHELL", "/system/bin/sh");
            pb.environment().put("TERM", "xterm-256color");
            pb.environment().put("TMPDIR", cwd != null ? cwd.getAbsolutePath() : "/data/local/tmp");
            process = pb.start();

            final Process p = process;
            final StringBuilder out = new StringBuilder();
            final StringBuilder err = new StringBuilder();

            Thread outT = new Thread(new Runnable() {
                @Override
                public void run() {
                    readInto(p, out, p.getInputStream());
                }
            });
            Thread errT = new Thread(new Runnable() {
                @Override
                public void run() {
                    readInto(p, err, p.getErrorStream());
                }
            });
            outT.start();
            errT.start();

            boolean finished = p.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                p.destroy();
                return new Result(124, out.toString(),
                        "timeout: command ran longer than " + TIMEOUT_SECONDS + "s and was stopped\n");
            }
            outT.join(2000);
            errT.join(2000);
            return new Result(p.exitValue(), out.toString(), err.toString());
        } catch (Exception e) {
            if (process != null) {
                process.destroy();
            }
            return new Result(127, "", e.getClass().getSimpleName() + ": " + e.getMessage() + "\n");
        }
    }

    private static void readInto(Process p, StringBuilder sb, java.io.InputStream is) {
        try {
            BufferedReader r = new BufferedReader(new InputStreamReader(is, "UTF-8"));
            String line;
            while ((line = r.readLine()) != null) {
                synchronized (sb) {
                    sb.append(line).append('\n');
                }
            }
        } catch (Exception ignored) {
        }
    }
}
