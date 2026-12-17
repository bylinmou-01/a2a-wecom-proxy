package com.example.a2awecom.reply;

import java.util.ArrayList;
import java.util.List;

/** Keeps every snapshot in memory; used by the local test mode and tests. */
public class CollectingReplySink implements ReplySink {

    private final List<String> updates = new ArrayList<>();
    private String finalText;

    @Override
    public synchronized void update(String snapshot) {
        updates.add(snapshot);
    }

    @Override
    public synchronized void complete(String text) {
        this.finalText = text;
    }

    public synchronized List<String> updates() {
        return List.copyOf(updates);
    }

    public synchronized String finalText() {
        return finalText;
    }
}
