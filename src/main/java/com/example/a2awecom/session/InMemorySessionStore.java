package com.example.a2awecom.session;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** For tests and quick local runs. Lost on restart. */
public class InMemorySessionStore implements SessionStore {

    private final Map<String, Session> data = new ConcurrentHashMap<>();
    private final double ttlHours;

    public InMemorySessionStore(double ttlHours) {
        this.ttlHours = ttlHours;
    }

    @Override
    public Optional<Session> get(String key) {
        Session s = data.get(key);
        if (s != null && s.expired(ttlHours)) {
            data.remove(key);
            return Optional.empty();
        }
        return Optional.ofNullable(s);
    }

    @Override
    public void save(Session session) {
        data.put(session.key(), session);
    }

    @Override
    public boolean delete(String key) {
        return data.remove(key) != null;
    }

    @Override
    public List<Session> all() {
        List<Session> list = new ArrayList<>(data.values());
        list.sort(Comparator.comparingLong(Session::updatedAt).reversed());
        return list;
    }
}
