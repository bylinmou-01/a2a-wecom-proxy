package com.example.a2awecom.session;

import java.util.List;
import java.util.Optional;

/**
 * Chat user (session key) -> A2A contextId / taskId.
 *
 * <p>Why: the agent keeps per-user state (a HiAgent chatflow keeps user variables such as the
 * half-filled form). The proxy must send the same contextId for the same user every turn and a
 * different one for every other user, or two people's requests could mix.
 */
public interface SessionStore {

    Optional<Session> get(String key);

    void save(Session session);

    boolean delete(String key);

    List<Session> all();
}
