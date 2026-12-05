package com.terminal.terminal;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Process;
import android.os.SystemClock;
import android.system.ErrnoException;
import android.system.Os;
import android.util.Base64;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Implements the built-in command set in pure Java. Every command operates
 * inside the app's private storage, so the whole terminal works without root.
 * Commands that are not implemented here fall back to /system/bin/sh.
 */
public final class Builtins {

    /** Mutable state shared by every command execution. */
    public static final class Session {
        public File cwd;
        public final StringBuilder out = new StringBuilder();
        public final StringBuilder err = new StringBuilder();
        public final Context ctx;
        public final Activity activity;
        public final Map<String, String> env = new LinkedHashMap<>();
        public final Map<String, String> aliases = new LinkedHashMap<>();
        public final List<String> history = new ArrayList<>();
        public boolean exitRequested = false;

        public Session(Context ctx, Activity activity, File home) {
            this.ctx = ctx;
            this.activity = activity;
            this.cwd = home;
            env.put("HOME", home.getAbsolutePath());
            env.put("USER", userName());
            env.put("SHELL", "/system/bin/sh");
            env.put("TERM", "xterm-256color");
            env.put("LANG", "en_US.UTF-8");
        }

        public void print(String s) {
            out.append(s);
        }

        public void println(String s) {
            out.append(s).append('\n');
        }

        public void errPrintln(String s) {
            err.append(s).append('\n');
        }

        public String userName() {
            int uid = Process.myUid();
            return "u" + (uid / 100000) + "_a" + (uid % 100000 - 10000);
        }

        public int uid() {
            return Process.myUid();
        }
    }

    private interface Command {
        int run(List<String> args, Session s) throws Exception;
    }

    private static final Map<String, Command> COMMANDS = new LinkedHashMap<>();
    private static final Map<String, String> MAN = new LinkedHashMap<>();

    private static void reg(String name, String summary, String man, Command c) {
        COMMANDS.put(name, c);
        MAN.put(name, summary + "\n\n" + man);
    }

    static {
        // ---- shell / session -------------------------------------------------
        reg("help", "list all built-in commands",
                "usage: help [command]\nLists every built-in command, or shows the summary for one command.",
                new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        if (!args.isEmpty()) {
                            String n = args.get(0);
                            String m = MAN.get(n);
                            if (m == null) {
                                s.errPrintln("help: no help topics match '" + n + "'");
                                return 1;
                            }
                            s.println(n + " - " + m);
                            return 0;
                        }
                        s.println("Terminal 1.0 - every command below runs WITHOUT root.");
                        s.println("Anything not listed here is passed to the system shell.");
                        s.println("");
                        s.println("Shell & session:");
                        s.println("  help man history alias unalias clear exit true false");
                        s.println("Files & directories:");
                        s.println("  cd pwd ls stat du tree find realpath readlink ln");
                        s.println("  touch mkdir rmdir rm cp mv cat head tail wc chmod");
                        s.println("Text & data:");
                        s.println("  echo printf seq grep sort uniq cut tr rev diff cmp");
                        s.println("  base64 md5sum sha1sum sha256sum");
                        s.println("System & environment:");
                        s.println("  whoami id groups uname hostname date uptime cal free");
                        s.println("  env export unset printenv which type");
                        s.println("Network:");
                        s.println("  wget curl");
                        s.println("Termux-style extras:");
                        s.println("  pkg apt termux-info termux-setup-storage termux-open");
                        s.println("  termux-battery-status open su");
                        return 0;
                    }
                });

        reg("man", "show the manual page for a built-in command",
                "usage: man <command>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        if (args.isEmpty()) {
                            s.errPrintln("What manual page do you want?");
                            return 1;
                        }
                        String m = MAN.get(args.get(0));
                        if (m == null) {
                            s.errPrintln("No manual entry for " + args.get(0)
                                    + " (system tools: try running them directly)");
                            return 1;
                        }
                        s.println(args.get(0).toUpperCase() + "(1)\n\n" + m);
                        return 0;
                    }
                });

        reg("history", "show previously entered commands",
                "usage: history", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        for (int i = 0; i < s.history.size(); i++) {
                            s.println(String.format("%5d  %s", i + 1, s.history.get(i)));
                        }
                        return 0;
                    }
                });

        reg("alias", "define or list command aliases",
                "usage: alias [name='command']", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        if (args.isEmpty()) {
                            for (Map.Entry<String, String> e : s.aliases.entrySet()) {
                                s.println("alias " + e.getKey() + "='" + e.getValue() + "'");
                            }
                            return 0;
                        }
                        for (String a : args) {
                            int eq = a.indexOf('=');
                            if (eq > 0) {
                                s.aliases.put(a.substring(0, eq), unquote(a.substring(eq + 1)));
                            } else {
                                String v = s.aliases.get(a);
                                if (v == null) {
                                    s.errPrintln("alias: " + a + ": not found");
                                    return 1;
                                }
                                s.println("alias " + a + "='" + v + "'");
                            }
                        }
                        return 0;
                    }
                });

        reg("unalias", "remove an alias",
                "usage: unalias <name>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        if (args.isEmpty()) {
                            s.errPrintln("unalias: usage: unalias name");
                            return 2;
                        }
                        for (String a : args) {
                            if (s.aliases.remove(a) == null) {
                                s.errPrintln("unalias: " + a + ": not found");
                                return 1;
                            }
                        }
                        return 0;
                    }
                });

        reg("clear", "clear the terminal screen", "usage: clear",
                new Command() {
                    public int run(List<String> args, Session s) {
                        return 0;
                    }
                });

        reg("exit", "close the terminal", "usage: exit",
                new Command() {
                    public int run(List<String> args, Session s) {
                        s.exitRequested = true;
                        return 0;
                    }
                });

        reg("true", "do nothing, successfully", "usage: true",
                new Command() {
                    public int run(List<String> args, Session s) {
                        return 0;
                    }
                });

        reg("false", "do nothing, unsuccessfully", "usage: false",
                new Command() {
                    public int run(List<String> args, Session s) {
                        return 1;
                    }
                });

        // ---- navigation ------------------------------------------------------
        reg("pwd", "print the current working directory", "usage: pwd",
                new Command() {
                    public int run(List<String> args, Session s) {
                        s.println(s.cwd.getAbsolutePath());
                        return 0;
                    }
                });

        reg("cd", "change the current directory",
                "usage: cd [dir]\nWith no argument, goes to $HOME. Use 'termux-setup-storage'\nto create ~/storage and reach shared storage.",
                new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        File target;
                        if (args.isEmpty()) {
                            target = new File(s.env.get("HOME"));
                        } else if (args.get(0).equals("-")) {
                            target = new File(s.env.containsKey("OLDPWD") ? s.env.get("OLDPWD") : s.env.get("HOME"));
                        } else {
                            target = resolve(s.cwd, args.get(0));
                        }
                        if (!target.exists()) {
                            s.errPrintln("cd: " + args.get(0) + ": No such file or directory");
                            return 1;
                        }
                        if (!target.isDirectory()) {
                            s.errPrintln("cd: " + args.get(0) + ": Not a directory");
                            return 1;
                        }
                        s.env.put("OLDPWD", s.cwd.getAbsolutePath());
                        s.cwd = target.getCanonicalFile();
                        return 0;
                    }
                });

        reg("ls", "list directory contents",
                "usage: ls [-l] [-a] [-h] [-1] [path...]\n  -l  long format\n  -a  include hidden files\n  -h  human readable sizes (with -l)\n  -1  one file per line",
                new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        boolean l = false, a = false, h = false, one = false;
                        List<String> paths = new ArrayList<>();
                        for (String arg : args) {
                            if (arg.startsWith("-") && arg.length() > 1) {
                                for (char c : arg.substring(1).toCharArray()) {
                                    if (c == 'l') l = true;
                                    else if (c == 'a') a = true;
                                    else if (c == 'h') h = true;
                                    else if (c == '1') one = true;
                                    else {
                                        s.errPrintln("ls: invalid option -- '" + c + "'");
                                        return 2;
                                    }
                                }
                            } else {
                                paths.add(arg);
                            }
                        }
                        if (paths.isEmpty()) paths.add(".");
                        int rc = 0;
                        for (int pi = 0; pi < paths.size(); pi++) {
                            File f = resolve(s.cwd, paths.get(pi));
                            if (!f.exists()) {
                                s.errPrintln("ls: cannot access '" + paths.get(pi) + "': No such file or directory");
                                rc = 2;
                                continue;
                            }
                            if (paths.size() > 1) {
                                if (pi > 0) s.println("");
                                s.println(paths.get(pi) + ":");
                            }
                            if (f.isFile()) {
                                if (l) s.println(longList(f, h));
                                else s.println(f.getName() + (f.isDirectory() ? "/" : ""));
                                continue;
                            }
                            File[] kids = f.listFiles();
                            if (kids == null) {
                                s.errPrintln("ls: cannot open directory '" + paths.get(pi) + "'");
                                rc = 2;
                                continue;
                            }
                            List<File> list = new ArrayList<>();
                            Collections.addAll(list, kids);
                            Collections.sort(list, new Comparator<File>() {
                                public int compare(File x, File y) {
                                    return x.getName().compareToIgnoreCase(y.getName());
                                }
                            });
                            for (File k : list) {
                                if (!a && k.getName().startsWith(".")) continue;
                                if (l) {
                                    s.println(longList(k, h));
                                } else if (one) {
                                    s.println(k.getName() + (k.isDirectory() ? "/" : ""));
                                } else {
                                    s.print(k.getName() + (k.isDirectory() ? "/" : "") + "  ");
                                }
                            }
                            if (!l && !one) s.println("");
                        }
                        return rc;
                    }
                });

        reg("stat", "display file status",
                "usage: stat <file...>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        if (args.isEmpty()) {
                            s.errPrintln("stat: missing operand");
                            return 2;
                        }
                        for (String a : args) {
                            File f = resolve(s.cwd, a);
                            if (!f.exists()) {
                                s.errPrintln("stat: cannot stat '" + a + "': No such file or directory");
                                return 1;
                            }
                            SimpleDateFormat df = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS Z");
                            s.println("  File: " + f.getCanonicalPath());
                            s.println("  Size: " + f.length() + "\tType: " + (f.isDirectory() ? "directory" : "regular file"));
                            s.println("Access: (" + permString(f) + ")  Uid: (" + s.uid() + "/" + s.userName() + ")");
                            s.println("Modify: " + df.format(new Date(f.lastModified())));
                        }
                        return 0;
                    }
                });

        reg("du", "estimate file space usage",
                "usage: du [-s] [-h] [path...]\n  -s  summary only\n  -h  human readable",
                new Command() {
                    public int run(List<String> args, Session s) {
                        boolean human = false;
                        List<String> paths = new ArrayList<>();
                        for (String arg : args) {
                            if (arg.startsWith("-") && arg.length() > 1) {
                                for (char c : arg.substring(1).toCharArray()) {
                                    if (c == 'h') human = true;
                                }
                            } else paths.add(arg);
                        }
                        if (paths.isEmpty()) paths.add(".");
                        for (String p : paths) {
                            File f = resolve(s.cwd, p);
                            if (!f.exists()) {
                                s.errPrintln("du: cannot access '" + p + "'");
                                continue;
                            }
                            long total = sizeOf(f);
                            s.println(humanString(total, human) + "\t" + p);
                        }
                        return 0;
                    }
                });

        reg("tree", "list contents of directories in a tree-like format",
                "usage: tree [path]", new Command() {
                    public int run(List<String> args, Session s) {
                        File root = resolve(s.cwd, args.isEmpty() ? "." : args.get(0));
                        if (!root.isDirectory()) {
                            s.errPrintln("tree: " + root.getName() + ": Not a directory");
                            return 1;
                        }
                        s.println(root.getName());
                        int[] counts = new int[2];
                        tree(root, "", s, counts);
                        s.println("");
                        s.println(counts[0] + " directories, " + counts[1] + " files");
                        return 0;
                    }
                });

        reg("find", "search for files in a directory hierarchy",
                "usage: find [path] [-name pattern] [-type f|d]",
                new Command() {
                    public int run(List<String> args, Session s) {
                        String path = ".";
                        String name = null;
                        String type = null;
                        for (int i = 0; i < args.size(); i++) {
                            String a = args.get(i);
                            if (a.equals("-name") && i + 1 < args.size()) name = args.get(++i);
                            else if (a.equals("-type") && i + 1 < args.size()) type = args.get(++i);
                            else if (!a.startsWith("-")) path = a;
                        }
                        Pattern p = name == null ? null : globToRegex(name);
                        File root = resolve(s.cwd, path);
                        if (!root.exists()) {
                            s.errPrintln("find: '" + path + "': No such file or directory");
                            return 1;
                        }
                        findWalk(root, s, p, type);
                        return 0;
                    }
                });

        reg("realpath", "print the resolved absolute path",
                "usage: realpath <path...>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        for (String a : args) s.println(resolve(s.cwd, a).getCanonicalPath());
                        return 0;
                    }
                });

        reg("readlink", "print resolved symbolic links",
                "usage: readlink <file...>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        int rc = 0;
                        for (String a : args) {
                            try {
                                String t = Os.readlink(resolve(s.cwd, a).getAbsolutePath());
                                if (t.isEmpty()) {
                                    s.errPrintln("readlink: " + a + ": Not a symlink");
                                    rc = 1;
                                } else {
                                    s.println(t);
                                }
                            } catch (ErrnoException e) {
                                s.errPrintln("readlink: " + a + ": " + e.getMessage());
                                rc = 1;
                            }
                        }
                        return rc;
                    }
                });

        reg("ln", "create links between files",
                "usage: ln [-s] <target> <linkname>", new Command() {
                    public int run(List<String> args, Session s) {
                        boolean sym = false;
                        List<String> rest = new ArrayList<>();
                        for (String a : args) {
                            if (a.equals("-s")) sym = true;
                            else rest.add(a);
                        }
                        if (rest.size() != 2) {
                            s.errPrintln("ln: usage: ln [-s] target linkname");
                            return 2;
                        }
                        File target = resolve(s.cwd, rest.get(0));
                        File link = resolve(s.cwd, rest.get(1));
                        try {
                            if (sym) {
                                Os.symlink(target.getAbsolutePath(), link.getAbsolutePath());
                            } else {
                                Os.link(target.getAbsolutePath(), link.getAbsolutePath());
                            }
                            return 0;
                        } catch (ErrnoException e) {
                            s.errPrintln("ln: " + e.getMessage());
                            return 1;
                        }
                    }
                });

        reg("touch", "create empty files or update timestamps",
                "usage: touch <file...>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        if (args.isEmpty()) {
                            s.errPrintln("touch: missing file operand");
                            return 2;
                        }
                        int rc = 0;
                        for (String a : args) {
                            File f = resolve(s.cwd, a);
                            try {
                                if (!f.exists() && !f.createNewFile()) {
                                    s.errPrintln("touch: cannot touch '" + a + "'");
                                    rc = 1;
                                } else {
                                    f.setLastModified(System.currentTimeMillis());
                                }
                            } catch (IOException e) {
                                s.errPrintln("touch: cannot touch '" + a + "': " + e.getMessage());
                                rc = 1;
                            }
                        }
                        return rc;
                    }
                });

        reg("mkdir", "create directories",
                "usage: mkdir [-p] <dir...>", new Command() {
                    public int run(List<String> args, Session s) {
                        boolean p = false;
                        List<String> rest = new ArrayList<>();
                        for (String a : args) {
                            if (a.equals("-p")) p = true;
                            else rest.add(a);
                        }
                        if (rest.isEmpty()) {
                            s.errPrintln("mkdir: missing operand");
                            return 2;
                        }
                        int rc = 0;
                        for (String a : rest) {
                            File f = resolve(s.cwd, a);
                            boolean ok = p ? f.mkdirs() : f.mkdir();
                            if (!ok && !f.isDirectory()) {
                                s.errPrintln("mkdir: cannot create directory '" + a + "'");
                                rc = 1;
                            }
                        }
                        return rc;
                    }
                });

        reg("rmdir", "remove empty directories",
                "usage: rmdir <dir...>", new Command() {
                    public int run(List<String> args, Session s) {
                        int rc = 0;
                        for (String a : args) {
                            File f = resolve(s.cwd, a);
                            if (!f.isDirectory() || !f.delete()) {
                                s.errPrintln("rmdir: failed to remove '" + a + "'");
                                rc = 1;
                            }
                        }
                        return rc;
                    }
                });

        reg("rm", "remove files or directories",
                "usage: rm [-r] [-f] <file...>\n  -r  recursive\n  -f  ignore missing files",
                new Command() {
                    public int run(List<String> args, Session s) {
                        boolean rec = false, force = false;
                        List<String> rest = new ArrayList<>();
                        for (String a : args) {
                            if (a.startsWith("-") && a.length() > 1) {
                                for (char c : a.substring(1).toCharArray()) {
                                    if (c == 'r' || c == 'R') rec = true;
                                    else if (c == 'f') force = true;
                                }
                            } else rest.add(a);
                        }
                        if (rest.isEmpty()) {
                            if (!force) s.errPrintln("rm: missing operand");
                            return force ? 0 : 2;
                        }
                        int rc = 0;
                        for (String a : rest) {
                            File f = resolve(s.cwd, a);
                            if (!f.exists()) {
                                if (!force) {
                                    s.errPrintln("rm: cannot remove '" + a + "': No such file or directory");
                                    rc = 1;
                                }
                                continue;
                            }
                            if (f.isDirectory() && !rec) {
                                s.errPrintln("rm: cannot remove '" + a + "': Is a directory");
                                rc = 1;
                                continue;
                            }
                            if (!deleteRecursively(f)) {
                                s.errPrintln("rm: cannot remove '" + a + "'");
                                rc = 1;
                            }
                        }
                        return rc;
                    }
                });

        reg("cp", "copy files and directories",
                "usage: cp [-r] <src...> <dest>", new Command() {
                    public int run(List<String> args, Session s) {
                        boolean rec = false;
                        List<String> rest = new ArrayList<>();
                        for (String a : args) {
                            if (a.startsWith("-") && a.length() > 1) {
                                for (char c : a.substring(1).toCharArray()) {
                                    if (c == 'r' || c == 'R') rec = true;
                                }
                            } else rest.add(a);
                        }
                        if (rest.size() < 2) {
                            s.errPrintln("cp: missing destination file operand");
                            return 2;
                        }
                        File dest = resolve(s.cwd, rest.get(rest.size() - 1));
                        int rc = 0;
                        for (int i = 0; i < rest.size() - 1; i++) {
                            File src = resolve(s.cwd, rest.get(i));
                            if (!src.exists()) {
                                s.errPrintln("cp: cannot stat '" + rest.get(i) + "': No such file or directory");
                                rc = 1;
                                continue;
                            }
                            if (src.isDirectory() && !rec) {
                                s.errPrintln("cp: -r not specified; omitting directory '" + rest.get(i) + "'");
                                rc = 1;
                                continue;
                            }
                            File target = dest.isDirectory() ? new File(dest, src.getName()) : dest;
                            if (!copyRecursively(src, target)) {
                                s.errPrintln("cp: cannot copy '" + rest.get(i) + "'");
                                rc = 1;
                            }
                        }
                        return rc;
                    }
                });

        reg("mv", "move or rename files",
                "usage: mv <src...> <dest>", new Command() {
                    public int run(List<String> args, Session s) {
                        List<String> rest = new ArrayList<>();
                        for (String a : args) if (!a.startsWith("-")) rest.add(a);
                        if (rest.size() < 2) {
                            s.errPrintln("mv: missing destination file operand");
                            return 2;
                        }
                        File dest = resolve(s.cwd, rest.get(rest.size() - 1));
                        int rc = 0;
                        for (int i = 0; i < rest.size() - 1; i++) {
                            File src = resolve(s.cwd, rest.get(i));
                            if (!src.exists()) {
                                s.errPrintln("mv: cannot stat '" + rest.get(i) + "': No such file or directory");
                                rc = 1;
                                continue;
                            }
                            File target = dest.isDirectory() ? new File(dest, src.getName()) : dest;
                            if (target.exists() && target.isDirectory() && !src.isDirectory()) {
                                s.errPrintln("mv: cannot overwrite directory '" + target.getName() + "'");
                                rc = 1;
                                continue;
                            }
                            if (!src.renameTo(target) && !(copyRecursively(src, target) && deleteRecursively(src))) {
                                s.errPrintln("mv: cannot move '" + rest.get(i) + "'");
                                rc = 1;
                            }
                        }
                        return rc;
                    }
                });

        reg("cat", "concatenate files and print them",
                "usage: cat <file...>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        if (args.isEmpty()) {
                            s.errPrintln("cat: no input file given (stdin is not supported)");
                            return 2;
                        }
                        int rc = 0;
                        for (String a : args) {
                            File f = resolve(s.cwd, a);
                            if (!f.exists()) {
                                s.errPrintln("cat: " + a + ": No such file or directory");
                                rc = 1;
                                continue;
                            }
                            if (f.isDirectory()) {
                                s.errPrintln("cat: " + a + ": Is a directory");
                                rc = 1;
                                continue;
                            }
                            s.print(readFile(f));
                        }
                        return rc;
                    }
                });

        reg("head", "print the first lines of a file",
                "usage: head [-n N] <file>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        int n = 10;
                        List<String> files = new ArrayList<>();
                        for (int i = 0; i < args.size(); i++) {
                            String a = args.get(i);
                            if (a.equals("-n") && i + 1 < args.size()) n = Integer.parseInt(args.get(++i));
                            else if (a.startsWith("-") && a.length() > 1 && Character.isDigit(a.charAt(1))) {
                                n = Integer.parseInt(a.substring(1));
                            } else files.add(a);
                        }
                        for (String f : files) headTail(f, n, false, s);
                        return 0;
                    }
                });

        reg("tail", "print the last lines of a file",
                "usage: tail [-n N] <file>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        int n = 10;
                        List<String> files = new ArrayList<>();
                        for (int i = 0; i < args.size(); i++) {
                            String a = args.get(i);
                            if (a.equals("-n") && i + 1 < args.size()) n = Integer.parseInt(args.get(++i));
                            else if (a.startsWith("-") && a.length() > 1 && Character.isDigit(a.charAt(1))) {
                                n = Integer.parseInt(a.substring(1));
                            } else files.add(a);
                        }
                        for (String f : files) headTail(f, n, true, s);
                        return 0;
                    }
                });

        reg("wc", "count lines, words and bytes",
                "usage: wc [-l|-w|-c] <file...>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        boolean l = false, w = false, c = false;
                        List<String> files = new ArrayList<>();
                        for (String a : args) {
                            if (a.startsWith("-") && a.length() > 1) {
                                for (char ch : a.substring(1).toCharArray()) {
                                    if (ch == 'l') l = true;
                                    else if (ch == 'w') w = true;
                                    else if (ch == 'c') c = true;
                                }
                            } else files.add(a);
                        }
                        if (files.isEmpty()) {
                            s.errPrintln("wc: no input file given (stdin is not supported)");
                            return 2;
                        }
                        for (String name : files) {
                            File f = resolve(s.cwd, name);
                            if (!f.exists()) {
                                s.errPrintln("wc: " + name + ": No such file or directory");
                                continue;
                            }
                            String text = readFile(f);
                            int lines = countLines(text);
                            int words = text.trim().isEmpty() ? 0 : text.trim().split("\\s+").length;
                            int bytes = text.getBytes("UTF-8").length;
                            if (l) s.println(String.valueOf(lines));
                            else if (w) s.println(String.valueOf(words));
                            else if (c) s.println(String.valueOf(bytes));
                            else s.println(String.format("%7d %7d %7d %s", lines, words, bytes, name));
                        }
                        return 0;
                    }
                });

        reg("chmod", "change file permissions (octal, owner bits)",
                "usage: chmod <octal-mode> <file...>\nExample: chmod 755 script.sh", new Command() {
                    public int run(List<String> args, Session s) {
                        if (args.size() < 2) {
                            s.errPrintln("chmod: usage: chmod mode file");
                            return 2;
                        }
                        String mode = args.get(0);
                        if (mode.length() != 3) {
                            s.errPrintln("chmod: only 3-digit octal modes are supported");
                            return 2;
                        }
                        int o;
                        try {
                            o = Integer.parseInt(mode, 8);
                        } catch (NumberFormatException e) {
                            s.errPrintln("chmod: invalid mode '" + mode + "'");
                            return 2;
                        }
                        int rc = 0;
                        for (int i = 1; i < args.size(); i++) {
                            File f = resolve(s.cwd, args.get(i));
                            if (!f.exists()) {
                                s.errPrintln("chmod: cannot access '" + args.get(i) + "'");
                                rc = 1;
                                continue;
                            }
                            f.setReadable((o & 00400) != 0, true);
                            f.setReadable((o & 00040) != 0, false);
                            f.setWritable((o & 00200) != 0, true);
                            f.setWritable((o & 00020) != 0, false);
                            f.setExecutable((o & 00100) != 0, true);
                            f.setExecutable((o & 00001) != 0, false);
                        }
                        return rc;
                    }
                });

        // ---- text ------------------------------------------------------------
        reg("echo", "display a line of text",
                "usage: echo [-n] <text...>", new Command() {
                    public int run(List<String> args, Session s) {
                        boolean n = !args.isEmpty() && args.get(0).equals("-n");
                        StringBuilder sb = new StringBuilder();
                        for (int i = n ? 1 : 0; i < args.size(); i++) {
                            if (i > (n ? 1 : 0)) sb.append(' ');
                            sb.append(args.get(i));
                        }
                        if (n) s.print(sb.toString());
                        else s.println(sb.toString());
                        return 0;
                    }
                });

        reg("printf", "format and print data",
                "usage: printf <format> [args...]\nSupports %s, %d, %% and \\n \\t \\\\",
                new Command() {
                    public int run(List<String> args, Session s) {
                        if (args.isEmpty()) {
                            s.errPrintln("printf: usage: printf format [args]");
                            return 2;
                        }
                        String fmt = unescape(args.get(0));
                        List<String> rest = args.subList(1, args.size());
                        int ai = 0;
                        int i = 0;
                        StringBuilder sb = new StringBuilder();
                        while (i < fmt.length()) {
                            char ch = fmt.charAt(i);
                            if (ch == '%' && i + 1 < fmt.length()) {
                                char c = fmt.charAt(++i);
                                if (c == 's' || c == 'd') {
                                    sb.append(ai < rest.size() ? rest.get(ai++) : "");
                                } else if (c == '%') {
                                    sb.append('%');
                                } else {
                                    sb.append('%').append(c);
                                }
                            } else {
                                sb.append(ch);
                            }
                            i++;
                        }
                        s.print(sb.toString());
                        return 0;
                    }
                });

        reg("seq", "print a sequence of numbers",
                "usage: seq [first [step]] last", new Command() {
                    public int run(List<String> args, Session s) {
                        double first = 1, step = 1, last;
                        try {
                            if (args.size() == 1) last = Double.parseDouble(args.get(0));
                            else if (args.size() == 2) {
                                first = Double.parseDouble(args.get(0));
                                last = Double.parseDouble(args.get(1));
                            } else if (args.size() == 3) {
                                first = Double.parseDouble(args.get(0));
                                step = Double.parseDouble(args.get(1));
                                last = Double.parseDouble(args.get(2));
                            } else {
                                s.errPrintln("seq: usage: seq [first [step]] last");
                                return 2;
                            }
                        } catch (NumberFormatException e) {
                            s.errPrintln("seq: invalid number");
                            return 1;
                        }
                        if (step == 0) return 1;
                        for (double v = first; step > 0 ? v <= last : v >= last; v += step) {
                            s.println(formatNumber(v));
                        }
                        return 0;
                    }
                });

        reg("grep", "print lines matching a pattern",
                "usage: grep [-i] [-n] [-v] [-c] <pattern> <file...>\n  -i  ignore case\n  -n  line numbers\n  -v  invert match\n  -c  count only",
                new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        boolean ic = false, num = false, inv = false, cnt = false;
                        List<String> rest = new ArrayList<>();
                        for (String a : args) {
                            if (a.startsWith("-") && a.length() > 1) {
                                for (char ch : a.substring(1).toCharArray()) {
                                    if (ch == 'i') ic = true;
                                    else if (ch == 'n') num = true;
                                    else if (ch == 'v') inv = true;
                                    else if (ch == 'c') cnt = true;
                                }
                            } else rest.add(a);
                        }
                        if (rest.size() < 2) {
                            s.errPrintln("grep: usage: grep [-inv] pattern file");
                            return 2;
                        }
                        Pattern p = Pattern.compile(rest.get(0), ic ? Pattern.CASE_INSENSITIVE : 0);
                        int rc = 1;
                        for (int fi = 1; fi < rest.size(); fi++) {
                            String name = rest.get(fi);
                            File f = resolve(s.cwd, name);
                            if (!f.exists()) {
                                s.errPrintln("grep: " + name + ": No such file or directory");
                                return 2;
                            }
                            String[] lines = readFile(f).split("\n", -1);
                            int matches = 0;
                            for (int li = 0; li < lines.length; li++) {
                                boolean hit = p.matcher(lines[li]).find();
                                if (hit == inv) continue;
                                matches++;
                                rc = 0;
                                if (!cnt) {
                                    String prefix = rest.size() > 2 ? name + ":" : "";
                                    if (num) s.println(prefix + (li + 1) + ":" + lines[li]);
                                    else s.println(prefix + lines[li]);
                                }
                            }
                            if (cnt && matches > 0) {
                                String prefix = rest.size() > 2 ? name + ":" : "";
                                s.println(prefix + matches);
                            }
                        }
                        return rc;
                    }
                });

        reg("sort", "sort lines of text",
                "usage: sort [-n] [-r] [-u] <file>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        boolean n = false, r = false, u = false;
                        String file = null;
                        for (String a : args) {
                            if (a.startsWith("-") && a.length() > 1) {
                                for (char ch : a.substring(1).toCharArray()) {
                                    if (ch == 'n') n = true;
                                    else if (ch == 'r') r = true;
                                    else if (ch == 'u') u = true;
                                }
                            } else file = a;
                        }
                        if (file == null) {
                            s.errPrintln("sort: no input file given (stdin is not supported)");
                            return 2;
                        }
                        File f = resolve(s.cwd, file);
                        if (!f.exists()) {
                            s.errPrintln("sort: " + file + ": No such file or directory");
                            return 2;
                        }
                        List<String> lines = new ArrayList<>();
                        Collections.addAll(lines, readFile(f).split("\n"));
                        if (lines.size() > 0 && lines.get(lines.size() - 1).isEmpty()) {
                            lines.remove(lines.size() - 1);
                        }
                        Collections.sort(lines);
                        if (n) {
                            Collections.sort(lines, new Comparator<String>() {
                                public int compare(String x, String y) {
                                    Double a = tryParse(x), b = tryParse(y);
                                    if (a == null || b == null) return x.compareTo(y);
                                    return a.compareTo(b);
                                }
                            });
                        }
                        if (r) Collections.reverse(lines);
                        if (u) {
                            List<String> uniq = new ArrayList<>();
                            for (String l : lines) {
                                if (uniq.isEmpty() || !uniq.get(uniq.size() - 1).equals(l)) uniq.add(l);
                            }
                            lines = uniq;
                        }
                        for (String l : lines) s.println(l);
                        return 0;
                    }
                });

        reg("uniq", "omit or count repeated lines",
                "usage: uniq [-c] <file>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        boolean c = false;
                        String file = null;
                        for (String a : args) {
                            if (a.equals("-c")) c = true;
                            else if (!a.startsWith("-")) file = a;
                        }
                        if (file == null) {
                            s.errPrintln("uniq: no input file given (stdin is not supported)");
                            return 2;
                        }
                        File f = resolve(s.cwd, file);
                        if (!f.exists()) {
                            s.errPrintln("uniq: " + file + ": No such file or directory");
                            return 2;
                        }
                        List<String> lines = new ArrayList<>();
                        Collections.addAll(lines, readFile(f).split("\n"));
                        int i = 0;
                        while (i < lines.size()) {
                            String cur = lines.get(i);
                            int j = i;
                            while (j < lines.size() && lines.get(j).equals(cur)) j++;
                            int n = j - i;
                            if (!(cur.isEmpty() && i == lines.size() - 1)) {
                                if (c) s.println(String.format("%7d %s", n, cur));
                                else s.println(cur);
                            }
                            i = j;
                        }
                        return 0;
                    }
                });

        reg("cut", "remove sections from each line",
                "usage: cut -d <delim> -f <fields> <file>\nExample: cut -d , -f 2 data.csv", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        String delim = "\t";
                        String fields = null;
                        String file = null;
                        for (int i = 0; i < args.size(); i++) {
                            String a = args.get(i);
                            if (a.equals("-d") && i + 1 < args.size()) delim = args.get(++i);
                            else if (a.equals("-f") && i + 1 < args.size()) fields = args.get(++i);
                            else if (!a.startsWith("-")) file = a;
                        }
                        if (file == null || fields == null) {
                            s.errPrintln("cut: usage: cut -d delim -f fields file");
                            return 2;
                        }
                        File f = resolve(s.cwd, file);
                        if (!f.exists()) {
                            s.errPrintln("cut: " + file + ": No such file or directory");
                            return 2;
                        }
                        int[] idx = parseRanges(fields);
                        String[] lines = readFile(f).split("\n");
                        for (String line : lines) {
                            if (line.isEmpty()) continue;
                            String[] parts = line.split(Pattern.quote(delim));
                            StringBuilder sb = new StringBuilder();
                            for (int k = 0; k < idx.length; k++) {
                                int one = idx[k];
                                if (k > 0) sb.append(delim);
                                if (one - 1 < parts.length) sb.append(parts[one - 1]);
                            }
                            s.println(sb.toString());
                        }
                        return 0;
                    }
                });

        reg("tr", "translate characters",
                "usage: tr <set1> <set2> <file>\nSupports ranges like a-z. Example: tr a-z A-Z in.txt",
                new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        if (args.size() < 3) {
                            s.errPrintln("tr: usage: tr set1 set2 file");
                            return 2;
                        }
                        char[] from = expandSet(args.get(0));
                        char[] to = expandSet(args.get(1));
                        File f = resolve(s.cwd, args.get(2));
                        if (!f.exists()) {
                            s.errPrintln("tr: " + args.get(2) + ": No such file or directory");
                            return 2;
                        }
                        String text = readFile(f);
                        StringBuilder sb = new StringBuilder();
                        for (char ch : text.toCharArray()) {
                            boolean replaced = false;
                            for (int i = 0; i < from.length; i++) {
                                if (from[i] == ch) {
                                    sb.append(i < to.length ? to[i] : (to.length > 0 ? to[to.length - 1] : ch));
                                    replaced = true;
                                    break;
                                }
                            }
                            if (!replaced) sb.append(ch);
                        }
                        s.print(sb.toString());
                        return 0;
                    }
                });

        reg("rev", "reverse each line of a file",
                "usage: rev <file>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        if (args.isEmpty()) {
                            s.errPrintln("rev: no input file given");
                            return 2;
                        }
                        File f = resolve(s.cwd, args.get(0));
                        if (!f.exists()) {
                            s.errPrintln("rev: " + args.get(0) + ": No such file or directory");
                            return 2;
                        }
                        String[] lines = readFile(f).split("\n");
                        for (String line : lines) {
                            if (line.isEmpty()) continue;
                            s.println(new StringBuilder(line).reverse().toString());
                        }
                        return 0;
                    }
                });

        reg("diff", "compare two files line by line",
                "usage: diff <file1> <file2>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        if (args.size() != 2) {
                            s.errPrintln("diff: usage: diff file1 file2");
                            return 2;
                        }
                        File f1 = resolve(s.cwd, args.get(0));
                        File f2 = resolve(s.cwd, args.get(1));
                        if (!f1.exists() || !f2.exists()) {
                            s.errPrintln("diff: file not found");
                            return 2;
                        }
                        String[] a = readFile(f1).split("\n", -1);
                        String[] b = readFile(f2).split("\n", -1);
                        int i = 0, j = 0;
                        int rc = 0;
                        while (i < a.length || j < b.length) {
                            String la = i < a.length ? a[i] : null;
                            String lb = j < b.length ? b[j] : null;
                            if (la != null && la.equals(lb)) {
                                i++;
                                j++;
                            } else if (la != null && lb != null && containsLine(b, j + 1, la)) {
                                s.println(String.format("%da%d", i + 1, j + 1));
                                s.println("> " + lb);
                                j++;
                                rc = 1;
                            } else if (lb != null && containsLine(a, i + 1, lb)) {
                                s.println(String.format("%dd%d", i + 1, j));
                                s.println("< " + la);
                                i++;
                                rc = 1;
                            } else {
                                s.println(String.format("%dc%d", i + 1, j + 1));
                                if (la != null) s.println("< " + la);
                                s.println("---");
                                if (lb != null) s.println("> " + lb);
                                i++;
                                j++;
                                rc = 1;
                            }
                        }
                        return rc;
                    }
                });

        reg("cmp", "compare two files byte by byte",
                "usage: cmp <file1> <file2>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        if (args.size() != 2) {
                            s.errPrintln("cmp: usage: cmp file1 file2");
                            return 2;
                        }
                        File f1 = resolve(s.cwd, args.get(0));
                        File f2 = resolve(s.cwd, args.get(1));
                        if (!f1.exists() || !f2.exists()) {
                            s.errPrintln("cmp: file not found");
                            return 2;
                        }
                        byte[] a = readBytes(f1);
                        byte[] b = readBytes(f2);
                        int n = Math.min(a.length, b.length);
                        for (int i = 0; i < n; i++) {
                            if (a[i] != b[i]) {
                                s.println(args.get(0) + " " + args.get(1) + " differ: byte " + (i + 1));
                                return 1;
                            }
                        }
                        if (a.length != b.length) {
                            s.println("cmp: EOF on " + (a.length < b.length ? args.get(0) : args.get(1)));
                            return 1;
                        }
                        return 0;
                    }
                });

        reg("base64", "base64 encode or decode",
                "usage: base64 [-d] <file>", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        boolean d = false;
                        String file = null;
                        for (String a : args) {
                            if (a.equals("-d")) d = true;
                            else if (!a.startsWith("-")) file = a;
                        }
                        if (file == null) {
                            s.errPrintln("base64: no input file given");
                            return 2;
                        }
                        File f = resolve(s.cwd, file);
                        if (!f.exists()) {
                            s.errPrintln("base64: " + file + ": No such file or directory");
                            return 2;
                        }
                        byte[] data = readBytes(f);
                        if (d) {
                            s.print(new String(Base64.decode(data, Base64.DEFAULT), "UTF-8"));
                        } else {
                            String enc = Base64.encodeToString(data, Base64.NO_WRAP);
                            for (int i = 0; i < enc.length(); i += 76) {
                                s.println(enc.substring(i, Math.min(enc.length(), i + 76)));
                            }
                        }
                        return 0;
                    }
                });

        reg("md5sum", "compute MD5 checksums",
                "usage: md5sum <file...>", checksum("MD5"));
        reg("sha1sum", "compute SHA-1 checksums",
                "usage: sha1sum <file...>", checksum("SHA-1"));
        reg("sha256sum", "compute SHA-256 checksums",
                "usage: sha256sum <file...>", checksum("SHA-256"));

        // ---- system / environment -------------------------------------------
        reg("whoami", "print the current user", "usage: whoami",
                new Command() {
                    public int run(List<String> args, Session s) {
                        s.println(s.userName());
                        return 0;
                    }
                });

        reg("id", "print user identity", "usage: id",
                new Command() {
                    public int run(List<String> args, Session s) {
                        int uid = s.uid();
                        s.println("uid=" + uid + "(" + s.userName() + ") gid=" + uid
                                + "(" + s.userName() + ") groups=" + uid);
                        return 0;
                    }
                });

        reg("groups", "print the groups of the current user", "usage: groups",
                new Command() {
                    public int run(List<String> args, Session s) {
                        s.println(s.userName());
                        return 0;
                    }
                });

        reg("uname", "print system information",
                "usage: uname [-a]", new Command() {
                    public int run(List<String> args, Session s) {
                        boolean a = !args.isEmpty() && args.get(0).contains("a");
                        String kernel = System.getProperty("os.version", "unknown");
                        if (a) {
                            s.println("Linux localhost " + kernel + " " + Build.VERSION.INCREMENTAL
                                    + " " + Build.SUPPORTED_ABIS[0] + " Android");
                        } else {
                            s.println("Linux");
                        }
                        return 0;
                    }
                });

        reg("hostname", "print the device hostname", "usage: hostname",
                new Command() {
                    public int run(List<String> args, Session s) {
                        s.println(Build.HOST == null || Build.HOST.isEmpty() ? "localhost" : Build.HOST);
                        return 0;
                    }
                });

        reg("date", "print or format the current date and time",
                "usage: date [+format]\nExample: date +%Y-%m-%d", new Command() {
                    public int run(List<String> args, Session s) {
                        Date now = new Date();
                        if (!args.isEmpty() && args.get(0).startsWith("+")) {
                            String fmt = args.get(0).substring(1);
                            s.println(new SimpleDateFormat(fmt).format(now));
                        } else {
                            s.println(new SimpleDateFormat("EEE MMM d HH:mm:ss zzz yyyy").format(now));
                        }
                        return 0;
                    }
                });

        reg("uptime", "show how long the device has been awake", "usage: uptime",
                new Command() {
                    public int run(List<String> args, Session s) {
                        long sec = SystemClock.elapsedRealtime() / 1000;
                        s.println("up " + (sec / 86400) + " days, "
                                + String.format("%02d:%02d:%02d", (sec / 3600) % 24, (sec / 60) % 60, sec % 60));
                        return 0;
                    }
                });

        reg("cal", "display a calendar",
                "usage: cal [[month] year]", new Command() {
                    public int run(List<String> args, Session s) {
                        Calendar cal = Calendar.getInstance();
                        int month = cal.get(Calendar.MONTH);
                        int year = cal.get(Calendar.YEAR);
                        try {
                            if (args.size() == 1) year = Integer.parseInt(args.get(0));
                            else if (args.size() == 2) {
                                month = Integer.parseInt(args.get(0)) - 1;
                                year = Integer.parseInt(args.get(1));
                            }
                        } catch (NumberFormatException e) {
                            s.errPrintln("cal: invalid argument");
                            return 1;
                        }
                        Calendar c = Calendar.getInstance();
                        c.set(year, month, 1);
                        String[] names = {"January", "February", "March", "April", "May", "June",
                                "July", "August", "September", "October", "November", "December"};
                        if (month < 0 || month > 11) {
                            s.errPrintln("cal: invalid month");
                            return 1;
                        }
                        s.println(String.format("%21s %d", names[month], year));
                        s.println("Su Mo Tu We Th Fr Sa");
                        int lead = c.get(Calendar.DAY_OF_WEEK) - 1;
                        StringBuilder sb = new StringBuilder();
                        for (int i = 0; i < lead; i++) sb.append("   ");
                        int days = c.getActualMaximum(Calendar.DAY_OF_MONTH);
                        for (int d = 1; d <= days; d++) {
                            sb.append(String.format("%2d ", d));
                            if ((lead + d) % 7 == 0) {
                                s.println(sb.toString());
                                sb.setLength(0);
                            }
                        }
                        if (sb.length() > 0) s.println(sb.toString());
                        return 0;
                    }
                });

        reg("free", "show memory usage", "usage: free",
                new Command() {
                    public int run(List<String> args, Session s) {
                        ActivityManager am = (ActivityManager) s.ctx.getSystemService(Context.ACTIVITY_SERVICE);
                        ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
                        am.getMemoryInfo(mi);
                        long total = mi.totalMem / 1024;
                        long avail = mi.availMem / 1024;
                        s.println("              total        used        free");
                        s.println(String.format("Mem:     %10d %11d %11d", total, total - avail, avail));
                        return 0;
                    }
                });

        reg("env", "print environment variables", "usage: env",
                new Command() {
                    public int run(List<String> args, Session s) {
                        for (Map.Entry<String, String> e : s.env.entrySet()) {
                            s.println(e.getKey() + "=" + e.getValue());
                        }
                        return 0;
                    }
                });

        reg("export", "set an environment variable",
                "usage: export KEY=value", new Command() {
                    public int run(List<String> args, Session s) {
                        for (String a : args) {
                            int eq = a.indexOf('=');
                            if (eq > 0) s.env.put(a.substring(0, eq), unquote(a.substring(eq + 1)));
                        }
                        return 0;
                    }
                });

        reg("unset", "remove an environment variable",
                "usage: unset KEY", new Command() {
                    public int run(List<String> args, Session s) {
                        for (String a : args) s.env.remove(a);
                        return 0;
                    }
                });

        reg("printenv", "print environment variables", "usage: printenv [KEY]",
                new Command() {
                    public int run(List<String> args, Session s) {
                        if (args.isEmpty()) {
                            for (Map.Entry<String, String> e : s.env.entrySet()) {
                                s.println(e.getKey() + "=" + e.getValue());
                            }
                        } else {
                            String v = s.env.get(args.get(0));
                            if (v != null) s.println(v);
                        }
                        return 0;
                    }
                });

        reg("which", "locate a command",
                "usage: which <command...>", new Command() {
                    public int run(List<String> args, Session s) {
                        int rc = 0;
                        for (String a : args) {
                            if (COMMANDS.containsKey(a)) {
                                s.println(a + ": built-in command");
                            } else {
                                String p = systemPath(a);
                                if (p == null) {
                                    s.errPrintln("which: no " + a + " in (/system/bin, /system/xbin, built-ins)");
                                    rc = 1;
                                } else {
                                    s.println(p);
                                }
                            }
                        }
                        return rc;
                    }
                });

        reg("type", "describe a command",
                "usage: type <command...>", new Command() {
                    public int run(List<String> args, Session s) {
                        int rc = 0;
                        for (String a : args) {
                            if (COMMANDS.containsKey(a)) {
                                s.println(a + " is a shell built-in");
                            } else if (s.aliases.containsKey(a)) {
                                s.println(a + " is aliased to `" + s.aliases.get(a) + "'");
                            } else {
                                String p = systemPath(a);
                                if (p != null) s.println(a + " is " + p);
                                else {
                                    s.errPrintln("type: " + a + ": not found");
                                    rc = 1;
                                }
                            }
                        }
                        return rc;
                    }
                });

        // ---- network ---------------------------------------------------------
        reg("wget", "download a file over HTTP(S)",
                "usage: wget <url> [-O output]", new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        return download(args, s, false);
                    }
                });

        reg("curl", "transfer data from a URL",
                "usage: curl <url> [-o output]\nPrints the response body unless -o is given.",
                new Command() {
                    public int run(List<String> args, Session s) throws Exception {
                        return download(args, s, true);
                    }
                });

        // ---- termux-style extras --------------------------------------------
        reg("pkg", "package manager placeholder",
                "usage: pkg <install|list|...>\nThis build ships built-in commands and the Android system tools\ninstead of a Termux package repository.",
                new Command() {
                    public int run(List<String> args, Session s) {
                        s.println("pkg: no package repository in this build.");
                        s.println("Everything essential is built in - type 'help' to see it.");
                        return 1;
                    }
                });

        reg("apt", "package manager placeholder", "usage: apt <...>",
                new Command() {
                    public int run(List<String> args, Session s) {
                        s.println("apt: no package repository in this build.");
                        s.println("Everything essential is built in - type 'help' to see it.");
                        return 1;
                    }
                });

        reg("termux-info", "show terminal and device info", "usage: termux-info",
                new Command() {
                    public int run(List<String> args, Session s) {
                        s.println("Terminal app: Terminal 1.0 (no root)");
                        s.println("Android version: " + Build.VERSION.RELEASE + " (SDK " + Build.VERSION.SDK_INT + ")");
                        s.println("Device: " + Build.MANUFACTURER + " " + Build.MODEL);
                        s.println("ABI: " + Build.SUPPORTED_ABIS[0]);
                        s.println("Home directory: " + s.env.get("HOME"));
                        s.println("Kernel: " + System.getProperty("os.version", "unknown"));
                        return 0;
                    }
                });

        reg("termux-setup-storage", "create ~/storage shortcut to shared storage",
                "usage: termux-setup-storage\nCreates ~/storage/shared linked to this app's shared folder\n(no permission prompt needed for app-specific storage).",
                new Command() {
                    public int run(List<String> args, Session s) {
                        File home = new File(s.env.get("HOME"));
                        File storageDir = new File(home, "storage");
                        File shared = s.ctx.getExternalFilesDir(null);
                        if (shared == null) {
                            s.errPrintln("termux-setup-storage: shared storage is not available");
                            return 1;
                        }
                        if (!storageDir.exists() && !storageDir.mkdirs()) {
                            s.errPrintln("termux-setup-storage: cannot create ~/storage");
                            return 1;
                        }
                        try {
                            Os.symlink(shared.getAbsolutePath(), new File(storageDir, "shared").getAbsolutePath());
                            s.println("Created ~/storage/shared -> " + shared.getAbsolutePath());
                        } catch (ErrnoException e) {
                            if (e.errno == 17) {
                                s.println("Storage is already set up: ~/storage/shared");
                            } else {
                                s.errPrintln("termux-setup-storage: " + e.getMessage());
                                return 1;
                            }
                        }
                        return 0;
                    }
                });

        reg("termux-open", "open a URL in the default app",
                "usage: termux-open <https://...>", new Command() {
                    public int run(List<String> args, Session s) {
                        return openUrl(args, s);
                    }
                });

        reg("open", "open a URL in the default app", "usage: open <https://...>",
                new Command() {
                    public int run(List<String> args, Session s) {
                        return openUrl(args, s);
                    }
                });

        reg("termux-battery-status", "print battery status as JSON", "usage: termux-battery-status",
                new Command() {
                    public int run(List<String> args, Session s) {
                        IntentFilter f = new IntentFilter(Intent.ACTION_BATTERY_CHANGED);
                        Intent b = s.ctx.registerReceiver(null, f);
                        if (b == null) {
                            s.errPrintln("termux-battery-status: battery info unavailable");
                            return 1;
                        }
                        int level = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                        int scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                        int status = b.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                        double temp = b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) / 10.0;
                        int pct = scale > 0 ? level * 100 / scale : 0;
                        s.println("{");
                        s.println("  \"percentage\": " + pct + ",");
                        s.println("  \"status\": \"" + (status == BatteryManager.BATTERY_STATUS_CHARGING
                                ? "CHARGING" : "NOT_CHARGING") + "\",");
                        s.println("  \"temperature\": " + temp);
                        s.println("}");
                        return 0;
                    }
                });

        reg("su", "switch to the superuser (NOT available)",
                "usage: su\nThis terminal is designed to run entirely without root.",
                new Command() {
                    public int run(List<String> args, Session s) {
                        s.errPrintln("su: root is not available - and never needed here.");
                        s.println("Every command in this terminal runs inside the app sandbox without root.");
                        return 1;
                    }
                });
    }

    // =====================================================================
    // dispatch
    // =====================================================================

    public static boolean isBuiltin(String name) {
        return COMMANDS.containsKey(name);
    }

    public static List<String> builtinNames() {
        return new ArrayList<>(COMMANDS.keySet());
    }

    public static int exec(String name, List<String> args, Session s) {
        Command c = COMMANDS.get(name);
        if (c == null) return 127;
        try {
            return c.run(args, s);
        } catch (Exception e) {
            s.errPrintln(name + ": " + e.getMessage());
            return 1;
        }
    }

    public static String expandAlias(String first, Session s) {
        return s.aliases.get(first);
    }

    // =====================================================================
    // helpers
    // =====================================================================

    private static Command checksum(final String algo) {
        return new Command() {
            public int run(List<String> args, Session s) throws Exception {
                if (args.isEmpty()) {
                    s.errPrintln(algo + "sum: no input file given");
                    return 2;
                }
                MessageDigest md = MessageDigest.getInstance(algo);
                int rc = 0;
                for (String a : args) {
                    File f = resolve(s.cwd, a);
                    if (!f.exists()) {
                        s.errPrintln(algo + "sum: " + a + ": No such file or directory");
                        rc = 1;
                        continue;
                    }
                    md.reset();
                    FileInputStream in = new FileInputStream(f);
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
                    in.close();
                    StringBuilder hex = new StringBuilder();
                    for (byte b : md.digest()) hex.append(String.format("%02x", b));
                    s.println(hex + "  " + a);
                }
                return rc;
            }
        };
    }

    private static final class ByteCollector extends java.io.OutputStream {
        private final java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();

        void writeBytes(byte[] b, int off, int len) {
            bos.write(b, off, len);
        }

        byte[] toByteArray() {
            return bos.toByteArray();
        }

        public void write(int b) {
            bos.write(b);
        }
    }

    private static int download(List<String> args, Session s, boolean isCurl) throws Exception {
        String url = null;
        String outFile = null;
        for (int i = 0; i < args.size(); i++) {
            String a = args.get(i);
            boolean outFlag = isCurl ? a.equals("-o") : a.equals("-O");
            if (outFlag && i + 1 < args.size()) {
                outFile = args.get(++i);
            } else if (!a.startsWith("-")) {
                url = a;
            }
        }
        if (url == null) {
            s.errPrintln((isCurl ? "curl" : "wget") + ": no URL given");
            return 2;
        }
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            s.errPrintln((isCurl ? "curl" : "wget") + ": only http:// and https:// URLs are supported");
            return 1;
        }
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        conn.setInstanceFollowRedirects(true);
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("User-Agent", "Terminal/1.0 (Android)");
        int code = conn.getResponseCode();
        if (code < 200 || code >= 300) {
            s.errPrintln((isCurl ? "curl" : "wget") + ": server returned HTTP " + code);
            return 1;
        }
        InputStream in = conn.getInputStream();
        ByteCollector buf = new ByteCollector();
        byte[] b = new byte[8192];
        int n;
        while ((n = in.read(b)) > 0) buf.writeBytes(b, 0, n);
        in.close();
        byte[] data = buf.toByteArray();
        if (isCurl && outFile == null) {
            s.print(new String(data, "UTF-8"));
            return 0;
        }
        if (outFile == null) {
            String path = url.substring(url.indexOf("://") + 3);
            int slash = path.lastIndexOf('/');
            String name = slash >= 0 && slash < path.length() - 1 ? path.substring(slash + 1) : "index.html";
            int q = name.indexOf('?');
            if (q > 0) name = name.substring(0, q);
            outFile = name;
        }
        File out = resolve(s.cwd, outFile);
        FileOutputStream fo = new FileOutputStream(out);
        fo.write(data);
        fo.close();
        s.println("'" + outFile + "' saved [" + data.length + "]");
        return 0;
    }

    private static int openUrl(List<String> args, Session s) {
        if (args.isEmpty()) {
            s.errPrintln("open: missing URL");
            return 2;
        }
        String u = args.get(0);
        if (!u.startsWith("http://") && !u.startsWith("https://")) {
            s.errPrintln("open: only http:// and https:// URLs are supported");
            return 1;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(u));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            s.activity.startActivity(i);
            return 0;
        } catch (Exception e) {
            s.errPrintln("open: no app can handle this URL");
            return 1;
        }
    }

    private static String systemPath(String name) {
        String[] dirs = {"/system/bin", "/system/xbin"};
        for (String d : dirs) {
            File f = new File(d, name);
            if (f.exists() && f.canExecute()) return f.getAbsolutePath();
        }
        return null;
    }

    private static void headTail(String name, int n, boolean tail, Session s) throws Exception {
        File f = resolve(s.cwd, name);
        if (!f.exists()) {
            s.errPrintln("tail: " + name + ": No such file or directory");
            return;
        }
        String[] lines = readFile(f).split("\n", -1);
        int len = lines.length;
        if (len > 0 && lines[len - 1].isEmpty()) len--;
        if (tail) {
            int start = Math.max(0, len - n);
            for (int i = start; i < len; i++) s.println(lines[i]);
        } else {
            for (int i = 0; i < Math.min(n, len); i++) s.println(lines[i]);
        }
    }

    private static void tree(File dir, String indent, Session s, int[] counts) {
        File[] kids = dir.listFiles();
        if (kids == null) return;
        List<File> list = new ArrayList<>();
        Collections.addAll(list, kids);
        Collections.sort(list, new Comparator<File>() {
            public int compare(File x, File y) {
                return x.getName().compareToIgnoreCase(y.getName());
            }
        });
        for (int i = 0; i < list.size(); i++) {
            File k = list.get(i);
            boolean last = i == list.size() - 1;
            s.println(indent + (last ? "└── " : "├── ") + k.getName() + (k.isDirectory() ? "/" : ""));
            if (k.isDirectory()) {
                counts[0]++;
                tree(k, indent + (last ? "    " : "│   "), s, counts);
            } else {
                counts[1]++;
            }
        }
    }

    private static void findWalk(File dir, Session s, Pattern name, String type) {
        boolean typeOk = type == null
                || (type.equals("f") && dir.isFile())
                || (type.equals("d") && dir.isDirectory());
        boolean nameOk = name == null || name.matcher(dir.getName()).matches();
        if (typeOk && nameOk) s.println(dir.getAbsolutePath());
        File[] kids = dir.listFiles();
        if (kids != null) {
            for (File k : kids) findWalk(k, s, name, type);
        }
    }

    private static String longList(File f, boolean human) {
        StringBuilder sb = new StringBuilder();
        sb.append(f.isDirectory() ? "d" : "-");
        sb.append(f.canRead() ? "r" : "-").append(f.canWrite() ? "w" : "-").append(f.canExecute() ? "x" : "-");
        sb.append("  ");
        String size = human ? humanString(f.length(), true) : String.valueOf(f.length());
        sb.append(String.format("%8s", size));
        sb.append(' ').append(new SimpleDateFormat("MMM dd HH:mm").format(new Date(f.lastModified())));
        sb.append(' ').append(f.getName());
        return sb.toString();
    }

    private static String permString(File f) {
        return (f.isDirectory() ? "d" : "-")
                + (f.canRead() ? "r" : "-") + (f.canWrite() ? "w" : "-") + (f.canExecute() ? "x" : "-")
                + "------";
    }

    private static String humanString(long bytes, boolean human) {
        if (!human) return String.valueOf(bytes);
        if (bytes < 1024) return bytes + "B";
        if (bytes < 1024 * 1024) return String.format("%.1fK", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024) return String.format("%.1fM", bytes / 1024.0 / 1024);
        return String.format("%.1fG", bytes / 1024.0 / 1024 / 1024);
    }

    private static long sizeOf(File f) {
        if (f.isFile()) return f.length();
        long total = 0;
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) total += sizeOf(k);
        return total;
    }

    private static boolean deleteRecursively(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) if (!deleteRecursively(k)) return false;
        }
        return f.delete();
    }

    private static boolean copyRecursively(File src, File dest) {
        try {
            if (src.isDirectory()) {
                if (!dest.exists() && !dest.mkdirs()) return false;
                File[] kids = src.listFiles();
                if (kids != null) {
                    for (File k : kids) {
                        if (!copyRecursively(k, new File(dest, k.getName()))) return false;
                    }
                }
                return true;
            }
            File parent = dest.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            FileInputStream in = new FileInputStream(src);
            FileOutputStream out = new FileOutputStream(dest);
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
            in.close();
            out.close();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static int countLines(String text) {
        if (text.isEmpty()) return 0;
        int c = 1;
        for (int i = 0; i < text.length(); i++) if (text.charAt(i) == '\n') c++;
        return text.endsWith("\n") ? c - 1 : c;
    }

    private static String readFile(File f) throws IOException {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new FileReader(f));
        char[] buf = new char[8192];
        int n;
        while ((n = r.read(buf)) > 0) sb.append(buf, 0, n);
        r.close();
        return sb.toString();
    }

    private static byte[] readBytes(File f) throws IOException {
        FileInputStream in = new FileInputStream(f);
        java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
        in.close();
        return bos.toByteArray();
    }

    private static File resolve(File cwd, String path) {
        File f = new File(path);
        if (f.isAbsolute()) return f;
        return new File(cwd, path);
    }

    private static String unquote(String v) {
        if (v.length() >= 2
                && ((v.startsWith("'") && v.endsWith("'")) || (v.startsWith("\"") && v.endsWith("\"")))) {
            return v.substring(1, v.length() - 1);
        }
        return v;
    }

    private static String unescape(String v) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '\\' && i + 1 < v.length()) {
                char n = v.charAt(++i);
                if (n == 'n') sb.append('\n');
                else if (n == 't') sb.append('\t');
                else if (n == '\\') sb.append('\\');
                else sb.append(n);
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static Double tryParse(String s) {
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String formatNumber(double v) {
        if (v == Math.floor(v)) return String.valueOf((long) v);
        return String.valueOf(v);
    }

    private static Pattern globToRegex(String glob) {
        StringBuilder sb = new StringBuilder();
        for (char c : glob.toCharArray()) {
            if (c == '*') sb.append(".*");
            else if (c == '?') sb.append('.');
            else sb.append(Pattern.quote(String.valueOf(c)));
        }
        return Pattern.compile(sb.toString());
    }

    private static int[] parseRanges(String spec) {
        List<Integer> out = new ArrayList<>();
        for (String part : spec.split(",")) {
            int dash = part.indexOf('-');
            if (dash > 0) {
                int a = Integer.parseInt(part.substring(0, dash));
                int b = Integer.parseInt(part.substring(dash + 1));
                for (int i = a; i <= b; i++) out.add(i);
            } else {
                out.add(Integer.parseInt(part));
            }
        }
        int[] r = new int[out.size()];
        for (int i = 0; i < out.size(); i++) r[i] = out.get(i);
        return r;
    }

    private static char[] expandSet(String set) {
        List<Character> out = new ArrayList<>();
        for (int i = 0; i < set.length(); i++) {
            char c = set.charAt(i);
            if (c == '-' && i > 0 && i < set.length() - 1) {
                char a = set.charAt(i - 1);
                char b = set.charAt(i + 1);
                out.remove(out.size() - 1);
                for (char x = a; x <= b; x++) out.add(x);
                i++;
            } else {
                out.add(c);
            }
        }
        char[] r = new char[out.size()];
        for (int i = 0; i < out.size(); i++) r[i] = out.get(i);
        return r;
    }

    private static boolean containsLine(String[] lines, int from, String needle) {
        for (int i = from; i < lines.length; i++) {
            if (lines[i].equals(needle)) return true;
        }
        return false;
    }
}
