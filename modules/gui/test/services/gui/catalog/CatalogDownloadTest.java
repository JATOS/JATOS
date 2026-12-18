package services.gui.catalog;

import org.junit.Test;
import play.shaded.ahc.io.netty.handler.codec.http.DefaultHttpHeaders;
import play.shaded.ahc.org.asynchttpclient.AsyncHandler.State;
import play.shaded.ahc.org.asynchttpclient.HttpResponseBodyPart;
import play.shaded.ahc.org.asynchttpclient.HttpResponseStatus;
import services.gui.catalog.CatalogDownload.DownloadHandler;

import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static org.junit.Assert.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class CatalogDownloadTest {

    private final ByteArrayOutputStream output = new ByteArrayOutputStream();
    private final DownloadHandler handler = new DownloadHandler(output, 4);

    @Test
    public void stopAtRedirectHeaders() throws IOException {
        var status = mock(HttpResponseStatus.class);
        when(status.getStatusCode()).thenReturn(302);
        handler.onStatusReceived(status);
        assertThrows(IOException.class, () -> handler.onHeadersReceived(new DefaultHttpHeaders()));
        var headers = new DefaultHttpHeaders().set("Location", "/next");
        assertEquals(State.ABORT, handler.onHeadersReceived(headers));
        assertEquals("/next", handler.onCompleted());
    }

    @Test
    public void rejectErrorsOversizedAndEncodedResponses() {
        var status = mock(HttpResponseStatus.class);
        when(status.getStatusCode()).thenReturn(404);
        assertThrows(IOException.class, () -> handler.onStatusReceived(status));
        assertThrows(CatalogException.class, () -> handler.onHeadersReceived(new DefaultHttpHeaders().set("Content-Length", "5")));
        assertThrows(IOException.class, () -> handler.onHeadersReceived(new DefaultHttpHeaders().set("Content-Encoding", "gzip")));
    }

    @Test
    public void enforceCumulativeLimitWithoutContentLength() throws IOException {
        assertEquals(State.CONTINUE, handler.onHeadersReceived(new DefaultHttpHeaders()));
        var chunk = mock(HttpResponseBodyPart.class);
        when(chunk.length()).thenReturn(2);
        when(chunk.getBodyPartBytes()).thenReturn(new byte[]{1, 2});
        handler.onBodyPartReceived(chunk);
        handler.onBodyPartReceived(chunk);
        assertThrows(CatalogException.class, () -> handler.onBodyPartReceived(chunk));
        assertArrayEquals(new byte[]{1, 2, 1, 2}, output.toByteArray());
    }
}
