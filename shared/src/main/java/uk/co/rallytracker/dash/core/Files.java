package uk.co.rallytracker.dash.core;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/** Reading and writing small files. Writes go to a temporary file first, so a power cut leaves the old or the new. */
public final class Files {
    private Files() {}

    public static String read(File f) throws IOException {
        try (InputStream in = new FileInputStream(f)) {
            return new String(readAll(in), StandardCharsets.UTF_8);
        }
    }

    public static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        return out.toByteArray();
    }

    public static void writeAtomic(File f, String text) throws IOException {
        writeAtomic(f, text.getBytes(StandardCharsets.UTF_8));
    }

    public static void writeAtomic(File f, byte[] data) throws IOException {
        File dir = f.getAbsoluteFile().getParentFile();
        if (dir != null && !dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot make " + dir);
        File tmp = new File(f.getPath() + ".tmp");
        try (FileOutputStream out = new FileOutputStream(tmp)) {
            out.write(data);
            out.flush();
            out.getFD().sync();
        }
        if (!tmp.renameTo(f)) {
            if (!f.delete() || !tmp.renameTo(f)) throw new IOException("cannot replace " + f);
        }
    }

    public static long freeMb(File dir) {
        try {
            return dir.getUsableSpace() / 1048576L;
        } catch (SecurityException e) {
            return Long.MAX_VALUE;
        }
    }
}
