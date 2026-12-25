package uk.co.rallytracker.dash.net;

import android.os.ParcelFileDescriptor;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.Socket;

import uk.co.rallytracker.dash.core.Http;

/**
 * Looks at the first byte a client sent without taking it off the socket (MSG_PEEK), so Http can tell a TLS
 * handshake from plain http on the same port. Android has no SSLSocketFactory.createSocket(Socket, InputStream,
 * boolean), so the byte must stay on the socket for the TLS layer to read. Http finds this class by name.
 */
public final class SocketPeek implements Http.Peeker {
    @Override
    public int peek(Socket s, int timeoutMs) throws IOException {
        ParcelFileDescriptor pfd = ParcelFileDescriptor.fromSocket(s);   // a dup of the socket's descriptor
        try {
            StructPollfd p = new StructPollfd();
            p.fd = pfd.getFileDescriptor();
            p.events = (short) OsConstants.POLLIN;
            if (Os.poll(new StructPollfd[]{p}, timeoutMs) == 0) throw new InterruptedIOException("no request");
            byte[] b = new byte[1];
            int n = Os.recvfrom(p.fd, b, 0, 1, OsConstants.MSG_PEEK, null);
            return n <= 0 ? -1 : b[0] & 0xff;
        } catch (ErrnoException e) {
            throw new IOException(e.getMessage());
        } finally {
            pfd.close();
        }
    }
}
