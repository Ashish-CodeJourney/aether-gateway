package com.aether.gateway.starter;

import com.aether.gateway.starter.EndingStandIns.Ending;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import okio.Buffer;
import okio.ByteString;

import java.util.concurrent.TimeUnit;

/**
 * The provider APIs of {@link EndingStandIns}, each streaming a whole
 * answer, with its closing event, and then not ending the response as it
 * should. The response promises more bytes than ever come.
 */
final class WholeAnswerThenMore extends Dispatcher {

    enum Afterwards {
        THE_CONNECTION_STAYS_OPEN,
        THE_CONNECTION_IS_LOST,
        /** The text of the answer is sent again and again, a piece at a time. */
        MORE_KEEPS_COMING
    }

    private static final int BYTES_THAT_NEVER_COME = 1_000;
    private static final int TIMES_MORE = 500;

    private final Dispatcher whole = new EndingStandIns(Ending.TOKEN_LIMIT);
    private final Dispatcher textOnly = new EndingStandIns(Ending.CUT_SHORT);
    private final Afterwards afterwards;

    WholeAnswerThenMore(Afterwards afterwards) {
        this.afterwards = afterwards;
    }

    @Override
    public MockResponse dispatch(RecordedRequest request) throws InterruptedException {
        MockResponse response = whole.dispatch(request);
        if (request.getRequestUrl().encodedPath().endsWith("/token")) {
            return response;
        }
        Buffer body = response.getBody();
        long answer = body.size();
        if (afterwards == Afterwards.MORE_KEEPS_COMING) {
            ByteString more = textOnly.dispatch(request).getBody().snapshot();
            for (int time = 0; time < TIMES_MORE; time++) {
                body.write(more);
            }
            response.throttleBody(answer, 200, TimeUnit.MILLISECONDS);
        }
        return response.setBody(body)
                .setHeader("Content-Length", body.size() + BYTES_THAT_NEVER_COME)
                .setSocketPolicy(afterwards == Afterwards.THE_CONNECTION_IS_LOST ? SocketPolicy.DISCONNECT_AT_END : SocketPolicy.KEEP_OPEN);
    }
}
