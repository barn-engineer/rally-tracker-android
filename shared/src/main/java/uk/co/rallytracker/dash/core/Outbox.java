package uk.co.rallytracker.dash.core;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * Messages waiting for AWS, oldest first, kept in a file so nothing is lost when the signal drops, the app is
 * stopped or the tablet restarts. queue.log holds one message per line, appended as they are made and written to
 * storage every few seconds; queue.head holds the byte offset of the first message not yet acknowledged. When
 * everything has been sent, both are emptied. Beyond max messages, the oldest are dropped.
 */
public final class Outbox {
    private final File log, head;
    private BufferedOutputStream out;
    private long headPos, endPos;           // endPos = bytes in the file plus those still buffered
    private int count;
    private int maxMessages;
    private double lastFlush;
    private long dropped;

    public Outbox(File dir, int maxMessages) throws IOException {
        if (!dir.isDirectory() && !dir.mkdirs()) throw new IOException("cannot make " + dir);
        this.log = new File(dir, "queue.log");
        this.head = new File(dir, "queue.head");
        this.maxMessages = maxMessages;
        load();
    }

    private void load() throws IOException {
        headPos = 0;
        if (head.isFile()) {
            try { headPos = Long.parseLong(Files.read(head).trim()); } catch (NumberFormatException | IOException e) { headPos = 0; }
        }
        long len = log.isFile() ? log.length() : 0;
        if (headPos > len || headPos < 0) headPos = 0;
        // count whole lines after the head; a line cut short by a power cut is cut off
        long goodEnd = headPos;
        count = 0;
        if (len > headPos) {
            try (RandomAccessFile r = new RandomAccessFile(log, "r")) {
                r.seek(headPos);
                byte[] buf = new byte[65536];
                long pos = headPos;
                int n;
                while ((n = r.read(buf)) > 0) {
                    for (int i = 0; i < n; i++) {
                        if (buf[i] == '\n') {
                            count++;
                            goodEnd = pos + i + 1;
                        }
                    }
                    pos += n;
                }
            }
            if (goodEnd < len) {
                try (RandomAccessFile r = new RandomAccessFile(log, "rw")) { r.setLength(goodEnd); }
            }
        }
        endPos = goodEnd;
        out = new BufferedOutputStream(new FileOutputStream(log, true), 64 * 1024);
        if (count > 0) Log.i("queue: " + count + " messages waiting from before");
        trim();
    }

    public synchronized void setMax(int m) {
        maxMessages = m;
    }

    public synchronized void put(String msg) {
        byte[] b = (msg.replace('\n', ' ') + "\n").getBytes(StandardCharsets.UTF_8);
        try {
            out.write(b);
            endPos += b.length;
            count++;
        } catch (IOException e) {
            Log.w("queue: cannot write: " + e.getMessage());
        }
        if (count > maxMessages) trim();
        notifyAll();
    }

    /** Writes buffered messages to storage (every few seconds, and before sending). */
    public synchronized void flush() {
        try {
            out.flush();
        } catch (IOException e) {
            Log.w("queue: cannot write: " + e.getMessage());
        }
        lastFlush = Mono.now();
    }

    public synchronized void flushEvery(double s) {
        if (Mono.now() - lastFlush >= s) flush();
    }

    public synchronized int size() { return count; }
    public synchronized long dropped() { return dropped; }

    /** Up to n oldest messages, with the end offset of each (for ack). */
    public synchronized List<Object[]> peek(int n) {
        List<Object[]> outList = new ArrayList<>();
        if (count == 0) return outList;
        flush();
        try (RandomAccessFile r = new RandomAccessFile(log, "r")) {
            r.seek(headPos);
            long pos = headPos;
            byte[] buf = new byte[16384];
            java.io.ByteArrayOutputStream cur = new java.io.ByteArrayOutputStream(512);
            int got;
            outer:
            while ((got = r.read(buf)) > 0) {
                for (int i = 0; i < got; i++) {
                    if (buf[i] == '\n') {
                        outList.add(new Object[]{new String(cur.toByteArray(), StandardCharsets.UTF_8), pos + i + 1});
                        cur.reset();
                        if (outList.size() >= n) break outer;
                    } else {
                        cur.write(buf[i]);
                    }
                }
                pos += got;
            }
        } catch (IOException e) {
            Log.w("queue: cannot read: " + e.getMessage());
        }
        return outList;
    }

    /** The broker acknowledged everything up to this offset (from peek): they are gone. */
    public synchronized void ack(long upTo, int messages) {
        headPos = upTo;
        count = Math.max(0, count - messages);
        saveHead();
    }

    public synchronized void waitFor(long ms) {
        if (count > 0) return;
        try { wait(ms); } catch (InterruptedException ignored) {}
    }

    private void saveHead() {
        try {
            if (count == 0) {
                // all sent: start the file again
                out.flush();
                out.close();
                try (RandomAccessFile r = new RandomAccessFile(log, "rw")) { r.setLength(0); }
                out = new BufferedOutputStream(new FileOutputStream(log, true), 64 * 1024);
                headPos = endPos = 0;
            }
            Files.writeAtomic(head, String.valueOf(headPos));
        } catch (IOException e) {
            Log.w("queue: cannot save its place: " + e.getMessage());
        }
    }

    /** Drops the oldest beyond maxMessages. */
    private void trim() {
        if (count <= maxMessages) return;
        int extra = count - maxMessages;
        List<Object[]> old = peek(extra);
        if (old.isEmpty()) return;
        long upTo = (Long) old.get(old.size() - 1)[1];
        dropped += old.size();
        Log.w("queue full (" + maxMessages + "): dropped the oldest " + old.size());
        headPos = upTo;
        count -= old.size();
        saveHead();
    }

    public synchronized void close() {
        try {
            out.flush();
            out.close();
        } catch (IOException ignored) {}
    }
}
