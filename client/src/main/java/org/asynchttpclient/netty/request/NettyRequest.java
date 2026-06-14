/*
 *    Copyright (c) 2014-2024 AsyncHttpClient Project. All rights reserved.
 *
 *    Licensed under the Apache License, Version 2.0 (the "License");
 *    you may not use this file except in compliance with the License.
 *    You may obtain a copy of the License at
 *
 *        http://www.apache.org/licenses/LICENSE-2.0
 *
 *    Unless required by applicable law or agreed to in writing, software
 *    distributed under the License is distributed on an "AS IS" BASIS,
 *    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *    See the License for the specific language governing permissions and
 *    limitations under the License.
 */
package org.asynchttpclient.netty.request;

import io.netty.handler.codec.http.HttpRequest;
import io.netty.util.ReferenceCountUtil;
import org.asynchttpclient.netty.request.body.NettyBody;

import java.util.concurrent.atomic.AtomicIntegerFieldUpdater;

public final class NettyRequest {

    @SuppressWarnings("rawtypes")
    private static final AtomicIntegerFieldUpdater<NettyRequest> RELEASED_UPDATER =
            AtomicIntegerFieldUpdater.newUpdater(NettyRequest.class, "released");

    private final HttpRequest httpRequest;
    private final NettyBody body;
    @SuppressWarnings("unused")
    private volatile int released;
    // Set once httpRequest has been handed to a channel write (HTTP/1.1): from then on Netty's encoder owns
    // and releases it, so AsyncHttpClient must NOT also release it. Until then — and always in the HTTP/2
    // path, where httpRequest is never written to a channel but re-encoded as frames — AHC owns the release.
    private volatile boolean handedToChannel;

    NettyRequest(HttpRequest httpRequest, NettyBody body) {
        this.httpRequest = httpRequest;
        this.body = body;
    }

    public HttpRequest getHttpRequest() {
        return httpRequest;
    }

    public NettyBody getBody() {
        return body;
    }

    /**
     * Releases the underlying HTTP/1.1 {@link HttpRequest} (and the request-body {@link io.netty.buffer.ByteBuf}
     * it holds) exactly once. In the HTTP/2 path the {@code httpRequest} object itself is never written to a
     * channel — its content is re-encoded as HTTP/2 frames — so AsyncHttpClient owns its release.
     * {@code NettyRequestSender.sendHttp2Frames} releases it on the normal send path; this lets the
     * early-abort paths (a draining/closed/queued-then-dropped connection, or a crashing {@code onRequestSend})
     * release it too, so the request body buffer never leaks. Idempotent and thread-safe — extra calls are no-ops.
     */
    public void release() {
        if (RELEASED_UPDATER.compareAndSet(this, 0, 1)) {
            ReferenceCountUtil.release(httpRequest);
        }
    }

    /**
     * Marks that {@link #getHttpRequest()} has been handed to a channel write (the HTTP/1.1 path), after which
     * Netty's encoder owns its release. This lets the abort/terminate paths release the request body only when
     * it was never written — preventing a double-free with the encoder while still freeing it on an
     * abort-before-write (e.g. a {@code setBody(ByteBuf)} request whose connection fails before the request is
     * sent). Idempotent.
     */
    public void markHandedToChannel() {
        handedToChannel = true;
    }

    public boolean isHandedToChannel() {
        return handedToChannel;
    }
}
