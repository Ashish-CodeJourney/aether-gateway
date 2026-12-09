package com.aether.gateway.proxy.web;

import com.fasterxml.jackson.annotation.JsonRawValue;

/** Issue #108: a non-streamed body's {@code aether} object, carrying the signed receipt JSON as-is when {@code aether.receipts.in-body} is on. */
public record AetherReceiptDto(@JsonRawValue String receipt) {
}
