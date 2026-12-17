package com.example.a2awecom.reply;

/**
 * Where a reply goes, independent of the channel. WeCom uses {@code StreamReplyPublisher};
 * the local test mode uses {@link CollectingReplySink}.
 *
 * <p>Contract: {@link #update(String)} gets the FULL text so far (a snapshot, not a delta), zero or
 * more times; then {@link #complete(String)} is called exactly once with the final text.
 * Implementations must be thread-safe.
 */
public interface ReplySink {

    void update(String snapshot);

    void complete(String finalText);
}
